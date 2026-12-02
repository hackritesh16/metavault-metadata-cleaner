package com.metavault.cleaner

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Safe core-property editing for existing unsigned OOXML documents.
 * This does not edit the document body, app.xml, custom.xml, embedded files or revision history.
 */
internal object OfficeMetadataEditor {
    val editable = listOf("Title", "Author", "Subject", "Keywords", "Description")
    private const val CORE = "docProps/core.xml"
    private const val CORE_NS = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
    private const val DC_NS = "http://purl.org/dc/elements/1.1/"
    private data class Property(val ns: String, val local: String, val prefix: String)
    private val fields = mapOf(
        "Title" to Property(DC_NS, "title", "dc"),
        "Author" to Property(DC_NS, "creator", "dc"),
        "Subject" to Property(DC_NS, "subject", "dc"),
        "Keywords" to Property(CORE_NS, "keywords", "cp"),
        "Description" to Property(DC_NS, "description", "dc")
    )
    private data class Part(val name: String, val method: Int, val bytes: ByteArray,
        val time: Long, val comment: String?, val extra: ByteArray?)

    private fun documentPart(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "docx" -> "word/document.xml"
        "xlsx" -> "xl/workbook.xml"
        "pptx" -> "ppt/presentation.xml"
        else -> error("Only DOCX, XLSX and PPTX editing is supported")
    }

    private fun readParts(bytes: ByteArray): List<Part> {
        require(bytes.size >= 4 && bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4b.toByte() && bytes[2] == 3.toByte() &&
            bytes[3] == 4.toByte()) { "This is not a valid OOXML ZIP package" }
        val out = mutableListOf<Part>()
        val names = mutableSetOf<String>()
        var expanded = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                require(out.size < 20000) { "Office archive contains too many parts" }
                require(!e.name.startsWith("/") && !e.name.contains("../") &&
                    !e.name.startsWith("_xmlsignatures/", true)) {
                    "Signed or unsafe OOXML archive cannot be edited"
                }
                require(names.add(e.name)) { "Duplicate OOXML entry" }
                val payload = MetadataEngine.readBounded(zip, minOf(64L shl 20, (128L shl 20) - expanded))
                expanded += payload.size
                out += Part(e.name, e.method, payload, e.time, e.comment, e.extra)
                e = zip.nextEntry
            }
        }
        return out
    }

    private fun coreDocument(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        require(doc.documentElement.namespaceURI == CORE_NS &&
            doc.documentElement.localName == "coreProperties") { "Invalid OOXML core properties" }
        return doc
    }

    private fun propertyNode(doc: Document, prop: Property): Element? {
        val root = doc.documentElement
        val elements = root.getElementsByTagNameNS(prop.ns, prop.local)
        return (0 until elements.length)
            .mapNotNull { elements.item(it) as? Element }
            .firstOrNull { it.parentNode == root }
    }

    private fun getValue(doc: Document, label: String): String? =
        propertyNode(doc, fields.getValue(label))?.textContent

    private fun validate(parts: List<Part>, extension: String): Part {
        val names = parts.map { it.name }.toSet()
        require("[Content_Types].xml" in names && documentPart(extension) in names) {
            "Office package does not match the selected document type"
        }
        val core = parts.firstOrNull { it.name == CORE }
            ?: error("This document has no core properties part; editing is not supported")
        coreDocument(core.bytes)
        return core
    }

    fun canEdit(bytes: ByteArray, extension: String): Boolean =
        runCatching { validate(readParts(bytes), extension); true }.getOrDefault(false)

    private fun writeCore(core: ByteArray, edits: Map<String, String>): ByteArray {
        val doc = coreDocument(core)
        edits.forEach { (label, value) ->
            val prop = fields.getValue(label)
            val existing = propertyNode(doc, prop)
            if (value.isBlank()) existing?.parentNode?.removeChild(existing)
            else {
                val node = existing ?: doc.createElementNS(prop.ns, prop.prefix + ":" + prop.local)
                    .also { doc.documentElement.appendChild(it) }
                if (existing == null) {
                    doc.documentElement.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,
                        "xmlns:" + prop.prefix, prop.ns)
                }
                node.textContent = value
            }
        }
        val out = ByteArrayOutputStream()
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        transformer.transform(DOMSource(doc), StreamResult(out))
        return out.toByteArray()
    }

    private fun pack(parts: List<Part>, coreBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            parts.forEach { part ->
                val data = if (part.name == CORE) coreBytes else part.bytes
                val entry = ZipEntry(part.name).apply {
                    method = part.method
                    if (part.time >= 0) time = part.time
                    comment = part.comment
                    extra = part.extra
                    if (method == ZipEntry.STORED) {
                        size = data.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(data) }.value
                    }
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun edit(bytes: ByteArray, extension: String, edits: Map<String, String>): CleanResult {
        require(edits.isNotEmpty() && edits.keys.all { it in editable }) {
            "Only standard Office core properties are editable"
        }
        edits.values.forEach {
            require(it.length <= 4096 && '\u0000' !in it) { "Invalid Office metadata value" }
        }
        val parts = readParts(bytes)
        val core = validate(parts, extension)
        val original = coreDocument(core.bytes)
        val changed = edits.count { (key, value) -> getValue(original, key).orEmpty() != value }
        val output = pack(parts, writeCore(core.bytes, edits))
        require(output.size <= MetadataEngine.MAX_BYTES) { "Edited Office file exceeds size limit" }
        val verifiedParts = readParts(output)
        validate(verifiedParts, extension)
        check(verifiedParts.size == parts.size) { "Office part count changed" }
        parts.zip(verifiedParts).forEach { (before, after) ->
            check(before.name == after.name && before.method == after.method) {
                "Office ZIP structure changed"
            }
            if (before.name != CORE) check(before.bytes.contentEquals(after.bytes)) {
                "Office document body or unrelated ZIP part changed"
            }
        }
        val verifiedCore = coreDocument(verifiedParts.first { it.name == CORE }.bytes)
        edits.forEach { (key, value) ->
            check(getValue(verifiedCore, key).orEmpty() == value) {
                "Office metadata edit verification failed: " + key
            }
        }
        return CleanResult(output, changed, 0,
            "Verified edited Office core properties; document content and other ZIP parts were preserved. " +
                "Custom properties, revision history and embedded content are not sanitized.")
    }

    private data class PartDigest(val name: String, val method: Int, val digest: String?)

    private fun cleanManifest(bytes: ByteArray): List<PartDigest> {
        val parts = mutableListOf<PartDigest>()
        val names = HashSet<String>()
        val buffer = ByteArray(32 * 1024)
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        var expanded = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                require(parts.size < 20_000 && names.add(name) && !name.startsWith("/") &&
                    !name.contains("../") && !name.startsWith("_xmlsignatures/", true)) { "Invalid or signed Office package" }
                val property = name == CORE || name == "docProps/app.xml"
                var length = 0L
                hash.reset()
                while (true) {
                    val n = zip.read(buffer)
                    if (n == -1) break
                    length += n
                    expanded += n
                    require(n > 0 && length <= MetadataEngine.MAX_BYTES && expanded <= (128L shl 20)) {
                        "Office archive exceeds verification limits"
                    }
                    if (!property) hash.update(buffer, 0, n)
                }
                parts += PartDigest(name, entry.method,
                    if (property) null else java.util.Base64.getEncoder().encodeToString(hash.digest()))
                entry = zip.nextEntry
            }
        }
        return parts
    }

    /** Hash non-property parts in order without retaining their expanded content. */
    fun verifyClean(original: ByteArray, cleaned: ByteArray, extension: String) {
        val before = cleanManifest(original)
        val names = before.map { it.name }.toSet()
        require("[Content_Types].xml" in names && documentPart(extension) in names) {
            "The original Office file does not match its extension"
        }
        check(before == cleanManifest(cleaned)) { "Office package content changed during metadata cleaning" }
    }
}

package com.metavault.cleaner

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import java.io.File

/**
 * PDF document-level metadata only: /Info and the catalog's /Metadata (XMP).
 * Page/object metadata, attachments, annotations, redactions and embedded histories are NOT
 * sanitized by this operation. Never advertise this as complete PDF anonymization.
 */
internal object PdfMetadata {
    private const val MAX_PAGES = 2000
    private const val XMP_PREVIEW_LIMIT = 256L * 1024

    private fun memory(context: Context): MemoryUsageSetting =
        MemoryUsageSetting.setupMixed(8L shl 20, 256L shl 20).setTempDir(context.cacheDir)

    private inline fun <T> withDocument(context: Context, bytes: ByteArray, action: (PDDocument) -> T): T {
        PDFBoxResourceLoader.init(context.applicationContext)
        val source = File.createTempFile("metavault-pdf-source-", ".pdf", context.cacheDir)
        try {
            source.writeBytes(bytes)
            return PDDocument.load(source, memory(context)).use { pdf ->
                require(pdf.numberOfPages in 1..MAX_PAGES) {
                    "PDF has no pages or exceeds the $MAX_PAGES-page safety limit."
                }
                action(pdf)
            }
        } finally {
            source.delete()
        }
    }

    internal fun inspect(context: Context, bytes: ByteArray): List<MetaField> =
        withDocument(context, bytes) { pdf ->
            val fields = mutableListOf<MetaField>()
            val information = pdf.documentInformation

            // Enumerating /Info keys also exposes custom application metadata, not just title/author.
            for (key in information.metadataKeys.sorted()) {
                val item = information.cosObject.getDictionaryObject(COSName.getPDFName(key))
                val value = when (item) {
                    is COSString -> item.string
                    is COSName -> item.name
                    else -> information.getCustomMetadataValue(key)
                }
                if (!value.isNullOrBlank()) {
                    fields += MetaField(key, value.trim().take(500))
                }
            }

            pdf.documentCatalog.metadata?.let { packet ->
                fields += MetaField("Document XMP", "Embedded XML metadata present")
                try {
                    val raw = packet.exportXMPMetadata().use {
                        MetadataEngine.readBounded(it, XMP_PREVIEW_LIMIT)
                    }
                    XmpSummary.fields(String(raw, Charsets.UTF_8), max = 35).forEach { (key, value) ->
                        fields += MetaField("XMP: $key", value.take(500))
                    }
                } catch (_: Exception) {
                    fields += MetaField("XMP details", "Present, but preview is unavailable or too large")
                }
            }
            fields
        }

    internal fun clean(context: Context, bytes: ByteArray): CleanResult =
        withDocument(context, bytes) { pdf ->
            require(!pdf.isEncrypted) {
                "Encrypted PDFs are not supported; choose an unlocked PDF instead."
            }
            require(pdf.signatureDictionaries.isEmpty()) {
                "This PDF is digitally signed. Cleaning would invalidate its signature."
            }

            val infoCount = pdf.documentInformation.metadataKeys.size
            val hadXmp = pdf.documentCatalog.metadata != null
            if (infoCount == 0 && !hadXmp) {
                return@withDocument CleanResult(
                    bytes, 0, 0, "No document-level PDF metadata found. The original bytes were kept."
                )
            }

            // Clearing the entire Info dictionary removes application-defined keys too.
            pdf.documentInformation = PDDocumentInformation()
            pdf.documentCatalog.metadata = null
            val pageCount = pdf.numberOfPages
            val output = File.createTempFile("metavault-pdf-clean-", ".pdf", context.cacheDir)
            try {
                pdf.save(output)
                check(output.length() in 1..MetadataEngine.MAX_BYTES) {
                    "Cleaned PDF exceeds the 64 MB output limit."
                }

                // Reparse the actual saved file. Do not report success if known fields remain.
                PDDocument.load(output, memory(context)).use { verified ->
                    check(verified.numberOfPages == pageCount) {
                        "PDF verification failed: page count changed."
                    }
                    check(verified.documentInformation.metadataKeys.isEmpty() &&
                        verified.documentCatalog.metadata == null) {
                        "PDF verification failed: document metadata remains."
                    }
                }
                CleanResult(
                    output.readBytes(),
                    infoCount + if (hadXmp) 1 else 0,
                    0,
                    "Removed document Info fields and catalog XMP. Page/object metadata, " +
                        "attachments, annotations and embedded data can remain. " +
                        "This does not redact document contents."
                )
            } finally {
                output.delete()
            }
        }

    internal val editable = listOf("Title", "Author", "Subject", "Keywords", "Creator", "Producer")

    private fun readValue(info: PDDocumentInformation, label: String): String? = when (label) {
        "Title" -> info.title
        "Author" -> info.author
        "Subject" -> info.subject
        "Keywords" -> info.keywords
        "Creator" -> info.creator
        "Producer" -> info.producer
        else -> null
    }

    private fun writeValue(info: PDDocumentInformation, label: String, value: String?) {
        when (label) {
            "Title" -> info.title = value
            "Author" -> info.author = value
            "Subject" -> info.subject = value
            "Keywords" -> info.keywords = value
            "Creator" -> info.creator = value
            "Producer" -> info.producer = value
            else -> error("Unsupported PDF document property")
        }
    }

    internal fun canEdit(context: Context, bytes: ByteArray): Boolean = runCatching {
        withDocument(context, bytes) { doc ->
            !doc.isEncrypted && doc.signatureDictionaries.isEmpty()
        }
    }.getOrDefault(false)

    /**
     * Change only document-level /Info properties. Existing catalog XMP is retained and may
     * contain conflicting older values; this is disclosed instead of claiming full anonymization.
     */
    internal fun edit(context: Context, bytes: ByteArray, edits: Map<String, String>): CleanResult {
        require(edits.isNotEmpty() && edits.keys.all { it in editable }) {
            "Only standard PDF document information is editable"
        }
        edits.values.forEach { require(it.length <= 4096 && '\u0000' !in it) { "Invalid PDF metadata value" } }
        return withDocument(context, bytes) { doc ->
            require(!doc.isEncrypted) { "Encrypted PDFs cannot be edited" }
            require(doc.signatureDictionaries.isEmpty()) {
                "Editing this signed PDF would invalidate its signature"
            }
            val information = doc.documentInformation
            val previous = edits.mapValues { (key, _) -> readValue(information, key) }
            edits.forEach { (key, value) -> writeValue(information, key, value.takeIf { it.isNotBlank() }) }
            val pageCount = doc.numberOfPages
            val hadXmp = doc.documentCatalog.metadata != null
            val output = File.createTempFile("metavault-pdf-edited-", ".pdf", context.cacheDir)
            try {
                doc.save(output)
                require(output.length() in 1..MetadataEngine.MAX_BYTES) {
                    "Edited PDF exceeds the output-size limit"
                }
                PDDocument.load(output, memory(context)).use { verified ->
                    check(verified.numberOfPages == pageCount) {
                        "PDF page count changed after metadata editing"
                    }
                    check((verified.documentCatalog.metadata != null) == hadXmp) {
                        "PDF XMP stream unexpectedly changed"
                    }
                    edits.forEach { (key, value) ->
                        check(readValue(verified.documentInformation, key).orEmpty() == value) {
                            "PDF edit verification failed for " + key
                        }
                    }
                }
                val changed = edits.count { (key, value) -> previous[key].orEmpty() != value }
                CleanResult(output.readBytes(), changed, 0,
                    "Verified document Info field updates and page count. Existing XMP may still " +
                        "contain older values; attachments and page metadata were not changed.")
            } finally {
                output.delete()
            }
        }
    }
}

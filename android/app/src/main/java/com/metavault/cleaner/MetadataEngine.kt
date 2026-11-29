package com.metavault.cleaner

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** [sensitive] marks details that reveal where a file came from (location, IP-like text, owner). */
data class MetaField(val key: String, val value: String, val sensitive: Boolean = false)

/** [removed] = fields actually removed, [remaining] = known fields still present after cleaning (re-checked). */
class CleanResult(val bytes: ByteArray, val removed: Int, val remaining: Int, val note: String)

/**
 * On-device metadata engine. Everything here is local; nothing is uploaded.
 * Images (no re-encoding, pixels untouched):
 *  - JPG: all EXIF (incl. GPS/thumbnail), XMP, IPTC, C2PA, comments and other app blocks.
 *  - PNG: text chunks (AI prompts/parameters), XMP, eXIf, tIME, C2PA (readable details are listed).
 *  - WEBP: EXIF, XMP and C2PA chunks (C2PA details are listed).
 * Other formats: MP3 (ID3v2/ID3v1), DOCX/XLSX/PPTX (docProps).
 * View-only: other audio/video via MediaMetadataRetriever.
 * Not implemented: video/audio cleaning other than MP3, invisible pixel watermarks (not metadata).
 */
object MetadataEngine {
    const val MAX_BYTES = 64L * 1024 * 1024
    private const val MAX_UNZIPPED = 512L * 1024 * 1024

    enum class Kind { IMAGE, MP3, OFFICE, PDF, OTHER_MEDIA, UNSUPPORTED }

    fun kindOf(name: String, mime: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            mime in setOf("image/jpeg", "image/png", "image/webp") || ext in setOf("jpg", "jpeg", "png", "webp") -> Kind.IMAGE
            mime == "audio/mpeg" || ext == "mp3" -> Kind.MP3
            ext in setOf("docx", "xlsx", "pptx") -> Kind.OFFICE
            mime == "application/pdf" || ext == "pdf" -> Kind.PDF
            mime.startsWith("audio/") || mime.startsWith("video/") -> Kind.OTHER_MEDIA
            else -> Kind.UNSUPPORTED
        }
    }

    // ---------- Image (EXIF) ----------
    private val DISPLAY_TAGS = listOf(
        "Camera make" to ExifInterface.TAG_MAKE,
        "Camera model" to ExifInterface.TAG_MODEL,
        "Software" to ExifInterface.TAG_SOFTWARE,
        "Date" to ExifInterface.TAG_DATETIME,
        "Date taken" to ExifInterface.TAG_DATETIME_ORIGINAL,
        "Date digitized" to ExifInterface.TAG_DATETIME_DIGITIZED,
        "Artist" to ExifInterface.TAG_ARTIST,
        "Copyright" to ExifInterface.TAG_COPYRIGHT,
        "Description" to ExifInterface.TAG_IMAGE_DESCRIPTION,
        "User comment" to ExifInterface.TAG_USER_COMMENT,
        "Owner name" to ExifInterface.TAG_CAMERA_OWNER_NAME,
        "Body serial" to ExifInterface.TAG_BODY_SERIAL_NUMBER,
        "Lens make" to ExifInterface.TAG_LENS_MAKE,
        "Lens model" to ExifInterface.TAG_LENS_MODEL,
        "Lens serial" to ExifInterface.TAG_LENS_SERIAL_NUMBER,
        "Image unique ID" to ExifInterface.TAG_IMAGE_UNIQUE_ID,
        "Exposure time" to ExifInterface.TAG_EXPOSURE_TIME,
        "Aperture" to ExifInterface.TAG_F_NUMBER,
        "ISO" to ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        "Focal length" to ExifInterface.TAG_FOCAL_LENGTH,
        "Flash" to ExifInterface.TAG_FLASH
    )
    private val DISPLAY_TAG_SET = DISPLAY_TAGS.map { it.second }.toSet()
    private val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_SPEED
    )
    // Used only by the fallback cleaner for files whose structure cannot be parsed. Orientation is kept on purpose.
    private val REMOVE_TAGS = DISPLAY_TAGS.map { it.second } + GPS_TAGS + ExifInterface.TAG_MAKER_NOTE

    /** Values ExifInterface derives from the image itself; they are not privacy metadata and are never counted as leftovers. */
    private val TECHNICAL_TAGS = setOf(ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_IMAGE_WIDTH, ExifInterface.TAG_IMAGE_LENGTH)

    /** Every EXIF tag ExifInterface knows (label to tag name), found from its public TAG_* constants. */
    private val ALL_EXIF: List<Pair<String, String>> by lazy {
        ExifInterface::class.java.fields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java && it.name.startsWith("TAG_") }
            .filter { it.name != "TAG_MAKER_NOTE" && it.name != "TAG_XMP" }
            .mapNotNull { f ->
                val tag = runCatching { f.get(null) as? String }.getOrNull() ?: return@mapNotNull null
                f.name.removePrefix("TAG_").lowercase(Locale.ROOT).replace('_', ' ')
                    .replaceFirstChar { it.titlecase(Locale.ROOT) } to tag
            }
            .distinctBy { it.second }
    }

    /** Fields the UI may let the user edit. Value null/blank removes the tag. */
    val EDITABLE_IMAGE_TAGS = linkedMapOf(
        "Artist" to ExifInterface.TAG_ARTIST,
        "Copyright" to ExifInterface.TAG_COPYRIGHT,
        "Description" to ExifInterface.TAG_IMAGE_DESCRIPTION,
        "Software" to ExifInterface.TAG_SOFTWARE,
        "Date taken" to ExifInterface.TAG_DATETIME_ORIGINAL
    )

    private fun readExif(bytes: ByteArray): ExifInterface? =
        try { ExifInterface(ByteArrayInputStream(bytes)) } catch (e: Exception) { null }

    private fun readable(v: String?): String? {
        val t = v?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (t.any { it.code < 32 && it != '\n' && it != '\t' }) return "(binary data)"
        return t.take(300)
    }

    /** Number of privacy-relevant EXIF values in the file (technical tags excluded). */
    private fun exifFieldCount(bytes: ByteArray): Int {
        val exif = readExif(bytes) ?: return 0
        return ALL_EXIF.count { (_, tag) -> tag !in TECHNICAL_TAGS && !exif.getAttribute(tag).isNullOrBlank() }
    }

    /** Blocks that live outside EXIF: XMP, IPTC, comments, PNG text chunks (AI prompts), C2PA, ... */
    private fun blockFields(bytes: ByteArray): List<MetaField> {
        val out = mutableListOf<MetaField>()
        fun add(label: String, value: String, details: List<Pair<String, String>>) {
            out += MetaField(label, value)
            // XMP details carry bare tag names; C2PA details already carry their own "C2PA \u00B7 ..." labels.
            val prefix = if (label == "XMP block") "XMP \u00B7 " else ""
            details.forEach { (k, v) -> out += MetaField(prefix + k, v) }
        }
        try {
            when {
                JpegSegmentStripper.looksLikeJpeg(bytes) ->
                    JpegSegmentStripper.scan(bytes).forEach { add(it.label, it.summary, it.details) }
                PngChunkStripper.looksLikePng(bytes) ->
                    PngChunkStripper.scan(bytes).forEach { add(it.label, it.value, it.details) }
                WebpChunkStripper.looksLikeWebp(bytes) ->
                    WebpChunkStripper.scan(bytes).forEach { add(it.label, it.value, it.details) }
            }
        } catch (e: IllegalArgumentException) {
            out += MetaField("Embedded blocks", "Could not be listed: the file structure is unusual")
        }
        return out
    }

    private fun inspectImage(bytes: ByteArray): List<MetaField> {
        val out = mutableListOf<MetaField>()
        val exif = readExif(bytes)
        if (exif != null) {
            DISPLAY_TAGS.forEach { (label, tag) ->
                exif.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { out += MetaField(label, it) }
            }
            exif.latLong?.let { out += MetaField("Location (GPS)", SensitiveScan.formatLocation(it[0], it[1])) }
            // Everything else ExifInterface can read, so the list matches what online EXIF viewers show.
            ALL_EXIF.forEach { (label, tag) ->
                if (tag in DISPLAY_TAG_SET) return@forEach
                readable(exif.getAttribute(tag))?.let { out += MetaField(label, it) }
            }
        }
        out += blockFields(bytes)
        return out
    }

    private fun removeKnownTags(exif: ExifInterface): Int {
        var removed = 0
        REMOVE_TAGS.forEach { tag ->
            if (exif.getAttribute(tag) != null) { exif.setAttribute(tag, null); removed++ }
        }
        return removed
    }

    private fun withExifFile(context: Context, bytes: ByteArray, block: (ExifInterface, File) -> Int): CleanResult {
        val tmp = File.createTempFile("mv_", ".img", context.cacheDir)
        try {
            tmp.writeBytes(bytes)
            val exif = ExifInterface(tmp.absolutePath)
            val changed = block(exif, tmp)
            exif.saveAttributes()
            val after = ExifInterface(tmp.absolutePath)
            val left = REMOVE_TAGS.count { after.getAttribute(it) != null }
            return CleanResult(tmp.readBytes(), changed, left, "Pixels are not re-encoded.")
        } finally {
            tmp.delete()
        }
    }

    /** Last resort for files whose container cannot be parsed: clears known EXIF tags only, and says so. */
    private fun legacyExifClean(context: Context, bytes: ByteArray, cause: IllegalArgumentException): CleanResult {
        val r = withExifFile(context, bytes) { exif, _ -> removeKnownTags(exif) }
        return CleanResult(
            r.bytes, r.removed, r.remaining,
            "Only known EXIF tags could be cleared because the file structure is unusual (${cause.message}). " +
                "XMP, text chunks and other embedded blocks may still be present."
        )
    }

    private fun imageNote(base: String, trailing: Int): String {
        var note = "Pixels are not re-encoded. $base"
        if (trailing > 0) note += " $trailing bytes stored after the image end (for example a motion-photo video) were kept."
        return note
    }

    private fun finishImage(
        before: ByteArray, after: ByteArray, exifBlocks: Int, otherBlocks: Int,
        leftOther: Int, trailing: Int, base: String
    ): CleanResult {
        val exifBefore = exifFieldCount(before)
        val removed = (if (exifBefore > 0) exifBefore else exifBlocks) + otherBlocks
        val left = exifFieldCount(after) + leftOther
        return CleanResult(after, removed, left, imageNote(base, trailing))
    }

    private fun cleanJpeg(context: Context, bytes: ByteArray): CleanResult {
        val orientation = readExif(bytes)?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) ?: 1
        val s = try {
            JpegSegmentStripper.strip(bytes, orientation)
        } catch (e: IllegalArgumentException) {
            return legacyExifClean(context, bytes, e)
        }
        return finishImage(
            bytes, s.bytes, s.removed.count { it.isExif }, s.removed.count { !it.isExif },
            JpegSegmentStripper.scan(s.bytes).count { !it.isExif }, s.trailingBytes,
            "Removed EXIF (including GPS and thumbnail), XMP, IPTC, C2PA credentials, comments and other embedded blocks. " +
                "Photo orientation was kept so the picture does not appear rotated."
        )
    }

    private fun cleanPng(context: Context, bytes: ByteArray): CleanResult {
        val s = try {
            PngChunkStripper.strip(bytes)
        } catch (e: IllegalArgumentException) {
            return legacyExifClean(context, bytes, e)
        }
        return finishImage(
            bytes, s.bytes, s.removed.count { it.isExif }, s.removed.count { !it.isExif },
            PngChunkStripper.scan(s.bytes).count { !it.isExif }, s.trailingBytes,
            "Removed text chunks (AI prompts and parameters), XMP, EXIF, C2PA credentials and timestamps. " +
                "Transparency, colour and animation data were kept."
        )
    }

    private fun cleanWebp(context: Context, bytes: ByteArray): CleanResult {
        val s = try {
            WebpChunkStripper.strip(bytes)
        } catch (e: IllegalArgumentException) {
            return legacyExifClean(context, bytes, e)
        }
        return finishImage(
            bytes, s.bytes, s.removed.count { it.isExif }, s.removed.count { !it.isExif },
            WebpChunkStripper.scan(s.bytes).count { !it.isExif }, s.trailingBytes,
            "Removed EXIF, XMP and C2PA chunks. Transparency, colour profile and animation data were kept."
        )
    }

    private fun cleanImage(context: Context, bytes: ByteArray): CleanResult = when {
        JpegSegmentStripper.looksLikeJpeg(bytes) -> cleanJpeg(context, bytes)
        PngChunkStripper.looksLikePng(bytes) -> cleanPng(context, bytes)
        WebpChunkStripper.looksLikeWebp(bytes) -> cleanWebp(context, bytes)
        else -> legacyExifClean(context, bytes, IllegalArgumentException("unrecognised image format"))
    }

    /** Edit selected tags; a null or blank value removes that tag. Keys are ExifInterface tag names. */
    fun editImage(context: Context, uri: Uri, edits: Map<String, String?>): CleanResult =
        withExifFile(context, load(context, uri)) { exif, _ ->
            edits.forEach { (tag, value) -> exif.setAttribute(tag, value?.takeIf { it.isNotBlank() }) }
            edits.size
        }

    // ---------- MP3 ----------
    internal fun cleanMp3(bytes: ByteArray): CleanResult {
        var start = 0
        var end = bytes.size
        var removed = 0
        if (end >= 10 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) {
            val size = ((bytes[6].toInt() and 0x7F) shl 21) or ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or (bytes[9].toInt() and 0x7F)
            val footer = if ((bytes[5].toInt() and 0x10) != 0) 10 else 0
            val total = 10 + size + footer
            if (total in 10..end) { start = total; removed++ }
        }
        if (end - start >= 128 && bytes[end - 128] == 'T'.code.toByte() &&
            bytes[end - 127] == 'A'.code.toByte() && bytes[end - 126] == 'G'.code.toByte()) {
            end -= 128; removed++
        }
        return CleanResult(
            bytes.copyOfRange(start, end), removed, 0,
            "Removed ID3 tags (title, artist, album, cover art). Audio frames are untouched. APE tags are not covered yet."
        )
    }

    // ---------- Office (docx/xlsx/pptx) ----------
    private val CORE_TAGS = listOf("dc:creator", "cp:lastModifiedBy", "dc:title", "dc:subject", "cp:keywords", "dc:description", "cp:category")
    private val APP_TAGS = listOf("Company", "Manager")
    private const val CORE = "docProps/core.xml"
    private const val APP = "docProps/app.xml"

    private fun tagRegex(tag: String) = Regex("<$tag(\\s[^>]*)?>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL)

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /**
     * Iterates every entry in the ZIP archive, passing the original [ZipEntry] and its raw bytes to [block].
     * The original entry is provided so that callers can preserve fields such as the compression method,
     * extra data and comment — omitting these can corrupt ZIP-based formats like DOCX.
     */
    private fun forEachZipEntry(bytes: ByteArray, block: (ZipEntry, ByteArray) -> Unit) {
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                val data = zin.readBytes()
                total += data.size
                check(total <= MAX_UNZIPPED) { "Archive is too large to process safely" }
                block(e, data)
                e = zin.nextEntry
            }
        }
    }

    private fun inspectOffice(bytes: ByteArray): List<MetaField> {
        val out = mutableListOf<MetaField>()
        forEachZipEntry(bytes) { entry, data ->
            val tags = when (entry.name) {
                CORE -> CORE_TAGS + listOf("dcterms:created", "dcterms:modified")
                APP -> APP_TAGS + listOf("Application", "AppVersion")
                else -> return@forEachZipEntry
            }
            val xml = String(data, Charsets.UTF_8)
            tags.forEach { tag ->
                tagRegex(tag).find(xml)?.groupValues?.get(2)?.takeIf { it.isNotBlank() }
                    ?.let { out += MetaField(tag.substringAfter(':'), unescape(it)) }
            }
        }
        return out
    }

    internal fun cleanOffice(bytes: ByteArray): CleanResult {
        var removed = 0
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zout ->
            forEachZipEntry(bytes) { srcEntry, data ->
                val tags = when (srcEntry.name) { CORE -> CORE_TAGS; APP -> APP_TAGS; else -> emptyList() }
                var payload = data
                if (tags.isNotEmpty()) {
                    var xml = String(data, Charsets.UTF_8)
                    tags.forEach { tag ->
                        xml = tagRegex(tag).replace(xml) { m ->
                            if (m.groupValues[2].isNotBlank()) removed++
                            "<$tag${m.groupValues[1]}></$tag>"
                        }
                    }
                    payload = xml.toByteArray(Charsets.UTF_8)
                }
                // Preserve the original entry's compression method (STORED vs DEFLATED).
                // Creating a fresh ZipEntry(name) loses this, which can corrupt ZIP-based
                // Office formats that require certain entries (e.g. [Content_Types].xml) to
                // remain uncompressed.
                val outEntry = ZipEntry(srcEntry.name).apply {
                    method = srcEntry.method
                    // For STORED entries the size and CRC must be set before writing.
                    if (srcEntry.method == ZipEntry.STORED) {
                        size = payload.size.toLong()
                        compressedSize = payload.size.toLong()
                        crc = java.util.zip.CRC32().also { it.update(payload) }.value
                    }
                }
                zout.putNextEntry(outEntry)
                zout.write(payload)
                zout.closeEntry()
            }
        }
        return CleanResult(
            out.toByteArray(), removed, 0,
            "Cleared author, last-modified-by, title, subject, keywords, company and manager. Created/modified dates and revision history inside the document are kept."
        )
    }


    // PDF: clean the document information dictionary and catalog XMP stream locally.
    private fun pdfFields(doc: com.tom_roush.pdfbox.pdmodel.PDDocument): List<MetaField> {
        val info = doc.documentInformation
        val standard = listOf(
            "Title" to info.title, "Author" to info.author, "Subject" to info.subject,
            "Keywords" to info.keywords, "Creator" to info.creator, "Producer" to info.producer,
            "Created" to info.creationDate?.time?.toString(),
            "Modified" to info.modificationDate?.time?.toString(), "Trapped" to info.trapped
        )
        return buildList {
            standard.forEach { (key, value) ->
                if (!value.isNullOrBlank()) add(MetaField(key, value))
            }
            val reserved = setOf("Title", "Author", "Subject", "Keywords", "Creator", "Producer", "CreationDate", "ModDate", "Trapped")
            info.metadataKeys.filterNot { it in reserved }.forEach { key ->
                info.getCustomMetadataValue(key)?.takeIf { it.isNotBlank() }?.let { add(MetaField(key, it)) }
            }
            if (doc.documentCatalog.metadata != null) add(MetaField("XMP metadata", "Embedded XML metadata stream present"))
        }
    }

    private fun inspectPdf(context: Context, bytes: ByteArray): List<MetaField> {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
            check(!doc.isEncrypted) { "Encrypted PDFs are not supported" }
            return pdfFields(doc)
        }
    }

    private fun cleanPdf(context: Context, bytes: ByteArray): CleanResult {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
            check(!doc.isEncrypted) { "Encrypted PDFs are not supported" }
            check(doc.signatureDictionaries.isEmpty()) { "Signed PDFs cannot be cleaned without invalidating signatures" }
            val before = pdfFields(doc).size
            doc.documentInformation = com.tom_roush.pdfbox.pdmodel.PDDocumentInformation()
            doc.documentCatalog.metadata = null
            val out = ByteArrayOutputStream()
            doc.save(out)
            val cleaned = out.toByteArray()
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(cleaned).use { verified ->
                val remaining = pdfFields(verified).size
                check(remaining == 0) { "Known PDF metadata remains; no clean copy was produced" }
            }
            return CleanResult(cleaned, before, 0,
                "Removed document information and catalog XMP. Page contents, attachments, annotations and other embedded data are not sanitized. Original is untouched.")
        }
    }

    // ---------- Other audio/video (view only) ----------
    private fun inspectMedia(context: Context, uri: Uri): List<MetaField> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            return listOf(
                "Title" to MediaMetadataRetriever.METADATA_KEY_TITLE,
                "Artist" to MediaMetadataRetriever.METADATA_KEY_ARTIST,
                "Album" to MediaMetadataRetriever.METADATA_KEY_ALBUM,
                "Album artist" to MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                "Author" to MediaMetadataRetriever.METADATA_KEY_AUTHOR,
                "Composer" to MediaMetadataRetriever.METADATA_KEY_COMPOSER,
                "Writer" to MediaMetadataRetriever.METADATA_KEY_WRITER,
                "Genre" to MediaMetadataRetriever.METADATA_KEY_GENRE,
                "Year" to MediaMetadataRetriever.METADATA_KEY_YEAR,
                "Date" to MediaMetadataRetriever.METADATA_KEY_DATE,
                "Location" to MediaMetadataRetriever.METADATA_KEY_LOCATION,
                "Duration (ms)" to MediaMetadataRetriever.METADATA_KEY_DURATION,
                "Bitrate" to MediaMetadataRetriever.METADATA_KEY_BITRATE
            ).mapNotNull { (label, key) ->
                r.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let { MetaField(label, it) }
            }
        } finally {
            r.release()
        }
    }


    val EDITABLE_DOCUMENT_FIELDS = listOf("Title", "Author", "Subject", "Keywords", "Description")
    val EDITABLE_PDF_FIELDS = listOf("Title", "Author", "Subject", "Keywords", "Creator", "Producer")
    val EDITABLE_MP3_FIELDS = listOf("Title", "Artist", "Album", "Year", "Genre", "Comment")

    private fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\\"", "&quot;").replace("'", "&apos;")

    /** Only the requested Office core properties are modified; document contents are unchanged. */
    internal fun editOffice(bytes: ByteArray, edits: Map<String, String>): CleanResult {
        val tags = mapOf("Title" to "dc:title", "Author" to "dc:creator",
            "Subject" to "dc:subject", "Keywords" to "cp:keywords",
            "Description" to "dc:description")
        val out = ByteArrayOutputStream()
        var changed = 0
        ZipOutputStream(out).use { zout ->
            forEachZipEntry(bytes) { src, data ->
                var payload = data
                if (src.name == CORE) {
                    var xml = String(data, Charsets.UTF_8)
                    tags.forEach { (label, tag) ->
                        val value = edits[label] ?: return@forEach
                        val re = tagRegex(tag)
                        if (re.containsMatchIn(xml)) {
                            xml = re.replace(xml) { m ->
                                changed++
                                "<$tag${m.groupValues[1]}>${xmlEscape(value)}</$tag>"
                            }
                        } else if (value.isNotEmpty()) {
                            val close = "</cp:coreProperties>"
                            check(xml.contains(close)) { "Invalid Office core properties" }
                            xml = xml.replace(close, "<$tag>${xmlEscape(value)}</$tag>$close")
                            changed++
                        }
                    }
                    payload = xml.toByteArray(Charsets.UTF_8)
                }
                val entry = ZipEntry(src.name).apply {
                    method = src.method
                    if (method == ZipEntry.STORED) {
                        size = payload.size.toLong()
                        compressedSize = size
                        crc = java.util.zip.CRC32().also { it.update(payload) }.value
                    }
                }
                zout.putNextEntry(entry)
                zout.write(payload)
                zout.closeEntry()
            }
        }
        check(changed > 0 || edits.values.all { it.isEmpty() }) { "No editable core properties found" }
        return CleanResult(out.toByteArray(), changed, 0, "Updated supported Office core properties in a copy.")
    }

    private fun editPdf(context: Context, bytes: ByteArray, edits: Map<String, String>): CleanResult {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
            check(!doc.isEncrypted) { "Encrypted PDFs are not supported" }
            check(doc.signatureDictionaries.isEmpty()) { "Editing would invalidate PDF signatures" }
            val info = doc.documentInformation
            edits.forEach { (key, value) ->
                when (key) {
                    "Title" -> info.title = value
                    "Author" -> info.author = value
                    "Subject" -> info.subject = value
                    "Keywords" -> info.keywords = value
                    "Creator" -> info.creator = value
                    "Producer" -> info.producer = value
                }
            }
            val out = ByteArrayOutputStream()
            doc.save(out)
            return CleanResult(out.toByteArray(), edits.size, 0,
                "Updated PDF document information. Existing XMP may contain older values; it is not modified.")
        }
    }

    /** Write ID3v2.3 text frames while retaining audio bytes and unrelated existing frames. */
    internal fun editMp3(bytes: ByteArray, edits: Map<String, String>): CleanResult {
        val ids = mapOf("Title" to "TIT2", "Artist" to "TPE1", "Album" to "TALB",
            "Year" to "TYER", "Genre" to "TCON", "Comment" to "COMM")
        val oldTag = bytes.size >= 10 && String(bytes, 0, 3, Charsets.ISO_8859_1) == "ID3"
        val oldSize = if (oldTag) ((bytes[6].toInt() and 127) shl 21) or
            ((bytes[7].toInt() and 127) shl 14) or ((bytes[8].toInt() and 127) shl 7) or
            (bytes[9].toInt() and 127) else 0
        val version = if (oldTag) bytes[3].toInt() and 255 else 3
        check(!oldTag || version == 3) { "Only ID3v2.3 editing is supported safely" }
        val oldEnd = if (oldTag) 10 + oldSize + (if ((bytes[5].toInt() and 16) != 0) 10 else 0) else 0
        check(oldEnd <= bytes.size) { "Invalid ID3 tag size" }
        check(!oldTag || (bytes[5].toInt() and 0xC0) == 0) { "Compressed or unsynchronized ID3 tags are not supported" }
        val frames = ByteArrayOutputStream()
        var pos = 10
        if (oldTag) {
            if ((bytes[5].toInt() and 0x40) != 0) {
                val extended = java.nio.ByteBuffer.wrap(bytes, pos, 4).int
                check(extended >= 6 && pos + 4 + extended <= oldEnd) { "Invalid ID3 extended header" }
                pos += 4 + extended
            }
            while (pos + 10 <= oldEnd && bytes[pos] != 0.toByte()) {
                val id = String(bytes, pos, 4, Charsets.ISO_8859_1)
                val length = java.nio.ByteBuffer.wrap(bytes, pos + 4, 4).int
                check(length >= 0 && pos + 10L + length <= oldEnd) { "Invalid ID3 frame" }
                check(bytes[pos + 8] == 0.toByte() && bytes[pos + 9] == 0.toByte()) { "Protected ID3 frames cannot be edited safely" }
                if (id !in ids.filter { it.key in edits }.values) frames.write(bytes, pos, length + 10)
                pos += length + 10
            }
        }
        edits.forEach { (label, value) ->
            val id = ids[label] ?: return@forEach
            if (value.isEmpty()) return@forEach
            val payload = ByteArrayOutputStream()
            payload.write(1) // UTF-16 with BOM, ID3v2.3 compatible
            if (id == "COMM") payload.write("eng".toByteArray(Charsets.US_ASCII))
            payload.write(value.toByteArray(Charsets.UTF_16))
            val body = payload.toByteArray()
            frames.write(id.toByteArray(Charsets.US_ASCII))
            frames.write(java.nio.ByteBuffer.allocate(4).putInt(body.size).array())
            frames.write(byteArrayOf(0, 0))
            frames.write(body)
        }
        val data = frames.toByteArray()
        check(data.size < (1 shl 28)) { "ID3 tag too large" }
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            ((data.size shr 21) and 127).toByte(), ((data.size shr 14) and 127).toByte(),
            ((data.size shr 7) and 127).toByte(), (data.size and 127).toByte())
        return CleanResult(header + data + bytes.copyOfRange(oldEnd, bytes.size), edits.size, 0,
            "Updated ID3v2.3 tags; audio frames preserved. Other ID3 versions are not edited.")
    }

    fun editableFields(kind: Kind): List<String> = when (kind) {
        Kind.PDF -> EDITABLE_PDF_FIELDS
        Kind.OFFICE -> EDITABLE_DOCUMENT_FIELDS
        Kind.MP3 -> EDITABLE_MP3_FIELDS
        else -> emptyList()
    }

    fun edit(context: Context, uri: Uri, name: String, mime: String, edits: Map<String, String>): CleanResult =
        when (kindOf(name, mime)) {
            Kind.PDF -> editPdf(context, load(context, uri), edits)
            Kind.OFFICE -> editOffice(load(context, uri), edits)
            Kind.MP3 -> editMp3(load(context, uri), edits)
            else -> error("Metadata editing is not supported for this format")
        }

    // ---------- Public API ----------
    fun load(context: Context, uri: Uri): ByteArray {
        val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        check(size < 0 || size <= MAX_BYTES) { "File is larger than ${MAX_BYTES / (1024 * 1024)} MB limit" }
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Could not read this file")
    }

    /** Returns the metadata currently inside the file. An empty list means none found, not that the format is unsupported. */
    fun inspect(context: Context, uri: Uri, name: String, mime: String): List<MetaField> =
        SensitiveScan.annotate(
            when (kindOf(name, mime)) {
                Kind.IMAGE -> inspectImage(load(context, uri))
                Kind.OFFICE -> inspectOffice(load(context, uri))
                Kind.PDF -> inspectPdf(context, load(context, uri))
                Kind.MP3, Kind.OTHER_MEDIA -> inspectMedia(context, uri)
                Kind.UNSUPPORTED -> emptyList()
            }
        )

    /** Returns null when cleaning is not implemented for this format; the file is never touched in that case. */
    fun clean(context: Context, uri: Uri, name: String, mime: String): CleanResult? =
        when (kindOf(name, mime)) {
            Kind.IMAGE -> cleanImage(context, load(context, uri))
            Kind.MP3 -> cleanMp3(load(context, uri))
            Kind.OFFICE -> cleanOffice(load(context, uri))
            Kind.PDF -> cleanPdf(context, load(context, uri))
            else -> null
        }
}

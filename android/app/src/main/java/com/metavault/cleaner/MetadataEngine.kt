package com.metavault.cleaner

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class MetaField(val key: String, val value: String)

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
 * PDF: inspect/clean document Info and catalog XMP (not page objects or attachments).
 * Not implemented: video/audio cleaning other than MP3, invisible pixel watermarks (not metadata).
 */
object MetadataEngine {
    const val MAX_BYTES = 64L * 1024 * 1024
    private const val MAX_UNZIPPED = 512L * 1024 * 1024

    enum class Kind { IMAGE, MP3, OFFICE, PDF, MP4, OTHER_MEDIA, UNSUPPORTED }

    fun kindOf(name: String, mime: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            mime in setOf("image/jpeg", "image/png", "image/webp") || ext in setOf("jpg", "jpeg", "png", "webp") -> Kind.IMAGE
            mime == "audio/mpeg" || ext == "mp3" -> Kind.MP3
            ext in setOf("docx", "xlsx", "pptx") -> Kind.OFFICE
            mime == "application/pdf" || ext == "pdf" -> Kind.PDF
            mime == "video/mp4" || ext == "mp4" -> Kind.MP4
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
        "Date taken" to ExifInterface.TAG_DATETIME_ORIGINAL,
        "Camera make" to ExifInterface.TAG_MAKE,
        "Camera model" to ExifInterface.TAG_MODEL,
        "User comment" to ExifInterface.TAG_USER_COMMENT,
        "Date digitized" to ExifInterface.TAG_DATETIME_DIGITIZED,
        "Image unique ID" to ExifInterface.TAG_IMAGE_UNIQUE_ID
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
            exif.latLong?.let { out += MetaField("GPS position", String.format(Locale.US, "%.6f, %.6f", it[0], it[1])) }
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

    internal fun jpegOrientation(bytes: ByteArray): Int =
        readExif(bytes)?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) ?: 1

    private fun cleanJpeg(context: Context, bytes: ByteArray): CleanResult {
        val orientation = jpegOrientation(bytes)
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
    internal fun cleanMp3(bytes: ByteArray): CleanResult = Mp3Metadata.clean(bytes)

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
        require(bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) { "Not a supported Office ZIP archive" }
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                val data = readBounded(zin, minOf(MAX_BYTES, MAX_UNZIPPED - total))
                total += data.size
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
                    ?.let {
                        val label = when (tag) {
                            "dc:creator" -> "Author"
                            "dc:title" -> "Title"
                            "dc:subject" -> "Subject"
                            "cp:keywords" -> "Keywords"
                            "dc:description" -> "Description"
                            else -> tag.substringAfter(':')
                        }
                        out += MetaField(label, unescape(it))
                    }
            }
        }
        return out
    }

    internal fun cleanOffice(bytes: ByteArray): CleanResult {
        var removed = 0
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zout ->
            forEachZipEntry(bytes) { srcEntry, data ->
                require(!srcEntry.name.startsWith("_xmlsignatures/", ignoreCase = true)) {
                    "Signed Office documents cannot be safely cleaned because signatures would be invalidated"
                }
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

    /** Check only the properties the Office cleaner supports, on the prepared copy. */
    internal fun verifyOfficeCopy(bytes: ByteArray, documentPart: String) {
        var hasContentTypes = false
        var hasDocument = false
        forEachZipEntry(bytes) { entry, data ->
            when (entry.name) {
                "[Content_Types].xml" -> hasContentTypes = data.isNotEmpty()
                documentPart -> hasDocument = data.isNotEmpty()
                CORE, APP -> {
                    val xml = String(data, Charsets.UTF_8)
                    val tags = if (entry.name == CORE) CORE_TAGS else APP_TAGS
                    check(tags.none { tag -> tagRegex(tag).findAll(xml).any { it.groupValues[2].isNotBlank() } }) {
                        "A supported Office property remains"
                    }
                }
            }
        }
        require(hasContentTypes && hasDocument) { "File does not match the selected Office format" }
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
                "Bitrate" to MediaMetadataRetriever.METADATA_KEY_BITRATE,
                "Video width" to MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,
                "Video height" to MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,
                "Video rotation" to MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION,
                "MIME type" to MediaMetadataRetriever.METADATA_KEY_MIMETYPE,
                "Number of tracks" to MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS
            ).mapNotNull { (label, key) ->
                r.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let { MetaField(label, it) }
            }
        } finally {
            r.release()
        }
    }

    /** Supported editable fields only; all other media formats stay view-only. */
    fun editableFields(kind: Kind): List<String> = when (kind) {
        Kind.MP3 -> Mp3Metadata.editable.keys.toList()
        Kind.PDF -> PdfMetadata.editable
        Kind.OFFICE -> OfficeMetadataEditor.editable
        Kind.MP4 -> Mp4Metadata.editable.keys.toList()
        else -> emptyList()
    }

    fun canEdit(context: Context, uri: Uri, name: String, mime: String): Boolean = runCatching {
        when (kindOf(name, mime)) {
            Kind.IMAGE -> true
            Kind.MP3 -> Mp3Metadata.canEdit(load(context, uri))
            Kind.PDF -> PdfMetadata.canEdit(context, load(context, uri))
            Kind.OFFICE -> OfficeMetadataEditor.canEdit(load(context, uri), name.substringAfterLast('.', ""))
            Kind.MP4 -> {
                val size = reportedSize(context, uri)
                !exceedsMetadataLimit(size) && Mp4Metadata.canEdit(context, load(context, uri))
            }
            else -> false
        }
    }.getOrDefault(false)

    fun edit(context: Context, uri: Uri, name: String, mime: String, edits: Map<String, String>): CleanResult =
        when (kindOf(name, mime)) {
            Kind.MP3 -> Mp3Metadata.edit(load(context, uri), edits)
            Kind.PDF -> PdfMetadata.edit(context, load(context, uri), edits)
            Kind.OFFICE -> OfficeMetadataEditor.edit(load(context, uri), name.substringAfterLast('.', ""), edits)
            Kind.MP4 -> Mp4Metadata.edit(context, load(context, uri), edits)
            else -> error("Metadata editing is not supported for this format")
        }

    // ---------- Public API ----------
    internal fun reportedSize(context: Context, uri: Uri): Long? {
        val resolver = context.contentResolver
        val fromQuery = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { bytes -> bytes >= 0 } else null
            }
        }.getOrNull()
        return fromQuery ?: runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { n -> n >= 0 } } }.getOrNull()
    }

    fun load(context: Context, uri: Uri, limit: Long = MAX_BYTES): ByteArray {
        val size = reportedSize(context, uri)
        check(size == null || size <= limit) { "File is larger than the ${limit / (1024 * 1024)} MB processing limit" }
        return context.contentResolver.openInputStream(uri)?.use { readBounded(it, limit) } ?: error("Could not read this file")
    }

    /** Enforce limits while reading, including providers with unknown or incorrect lengths. */
    internal fun readBounded(input: InputStream, limit: Long): ByteArray {
        require(limit >= 0) { "Invalid read limit" }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            // Read at most one byte beyond the allowance, then reject before buffering it.
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total + 1).toInt())
            if (count < 0) break
            if (count == 0) {
                val next = input.read()
                if (next < 0) break
                check(total < limit) { "File or archive entry is too large to process safely" }
                output.write(next)
                total++
            } else {
                total += count
                check(total <= limit) { "File or archive entry is too large to process safely" }
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray()
    }

    /** Returns the metadata currently inside the file. An empty list means none found, not that the format is unsupported. */
    fun inspect(context: Context, uri: Uri, name: String, mime: String): List<MetaField> =
        SensitiveScan.annotate(when (kindOf(name, mime)) {
            Kind.IMAGE -> inspectImage(load(context, uri))
            Kind.OFFICE -> inspectOffice(load(context, uri))
            Kind.PDF -> PdfMetadata.inspect(context, load(context, uri))
            Kind.MP3 -> {
                val tags = Mp3Metadata.inspect(load(context, uri))
                val platform = runCatching { inspectMedia(context, uri) }.getOrDefault(emptyList())
                tags + platform.filterNot { p -> tags.any { it.key == p.key } }
            }
            Kind.MP4 -> {
                // Large or unusual MP4s remain viewable via Android even if our safe
                // metadata writer cannot read/remux them within its strict limits.
                val size = reportedSize(context, uri)
                // Android's retriever expects a seekable descriptor. For unknown-length
                // providers use the bounded local MP4 already opened for container inspection.
                if (size == null) {
                    runCatching {
                        Mp4Metadata.inspectStream(context, load(context, uri)) { local ->
                            runCatching { inspectMedia(context, Uri.fromFile(local)) }.getOrDefault(emptyList())
                        }
                    }.getOrElse {
                        runCatching { inspectMedia(context, uri) }.getOrDefault(emptyList())
                    }
                } else {
                    val container = if (exceedsMetadataLimit(size)) emptyList() else runCatching {
                        Mp4Metadata.inspect(context, load(context, uri))
                    }.getOrDefault(emptyList())
                    val platform = runCatching { inspectMedia(context, uri) }.getOrDefault(emptyList())
                    container + platform.filterNot { p -> container.any { it.key == p.key } }
                }
            }
            Kind.OTHER_MEDIA -> inspectMedia(context, uri)
            Kind.UNSUPPORTED -> emptyList()
        })

    /** Returns null when cleaning is not implemented for this format; the file is never touched in that case. */
    fun clean(context: Context, uri: Uri, name: String, mime: String): CleanResult? =
        when (kindOf(name, mime)) {
            Kind.IMAGE -> cleanImage(context, load(context, uri))
            Kind.MP3 -> cleanMp3(load(context, uri))
            Kind.OFFICE -> {
                val original = load(context, uri)
                val result = cleanOffice(original)
                val mainPart = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                    "docx" -> "word/document.xml"
                    "xlsx" -> "xl/workbook.xml"
                    "pptx" -> "ppt/presentation.xml"
                    else -> error("Unsupported Office document type")
                }
                verifyOfficeCopy(result.bytes, mainPart)
                OfficeMetadataEditor.verifyClean(original, result.bytes, name.substringAfterLast('.', ""))
                result
            }
            Kind.PDF -> PdfMetadata.clean(context, load(context, uri))
            Kind.MP4 -> Mp4Metadata.clean(context, load(context, uri))
            else -> null
        }
}

internal fun exceedsMetadataLimit(bytes: Long?) = bytes != null && bytes > MetadataEngine.MAX_BYTES

internal fun exceedsCleanLimit(kind: MetadataEngine.Kind, bytes: Long?): Boolean =
    bytes != null && bytes > if (kind == MetadataEngine.Kind.MP4) Mp4Metadata.LARGE_FILE_LIMIT else MetadataEngine.MAX_BYTES

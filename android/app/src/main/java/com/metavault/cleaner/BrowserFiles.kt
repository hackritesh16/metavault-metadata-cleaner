package com.metavault.cleaner

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

internal enum class BrowserSort { Name, Date, Size, Type }
internal enum class BrowserSource { Media, Docs, Folder }
internal enum class BrowserAction { View, Edit, Remove, Compress }

internal val browserFilters = mapOf("All Files" to "", "Images" to "Photo", "Videos" to "Video",
    "Audio" to "Audio", "PDF" to "PDF", "Documents" to "Document")

internal val DeviceMedia.extension get() = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
internal val DeviceMedia.isFolder get() = mime == Document.MIME_TYPE_DIR
internal val DeviceMedia.editableFormat get() = !exceedsMetadataLimit(size) &&
    MetadataEngine.kindOf(name, mime) !in setOf(MetadataEngine.Kind.UNSUPPORTED, MetadataEngine.Kind.OTHER_MEDIA)
internal val DeviceMedia.cleanableFormat get() = !exceedsCleanLimit(MetadataEngine.kindOf(name, mime), size) &&
    MetadataEngine.kindOf(name, mime) !in setOf(MetadataEngine.Kind.UNSUPPORTED, MetadataEngine.Kind.OTHER_MEDIA)

internal val DeviceMedia.compressibleFormat: Boolean
    get() {
        val limit = when (family(name, mime)) {
            FileFamily.IMAGE, FileFamily.VIDEO, FileFamily.AUDIO -> TRANSFORM_LIMIT
            FileFamily.PDF, FileFamily.OFFICE -> MetadataEngine.MAX_BYTES
            FileFamily.OTHER -> return false
        }
        return size == null || size in 1..limit
    }

internal fun filterBrowserFiles(files: List<DeviceMedia>, query: String, filter: String): List<DeviceMedia> {
    val needle = query.trim()
    if (needle.isEmpty() && filter.isEmpty()) return files
    return files.filter { (it.isFolder || filter.isEmpty() || it.category == filter) &&
        it.name.contains(needle, ignoreCase = true) }
}

internal fun sortBrowserFiles(files: List<DeviceMedia>, sort: BrowserSort, ascending: Boolean): List<DeviceMedia> {
    val byName = compareBy(String.CASE_INSENSITIVE_ORDER, DeviceMedia::name)
    val order = when (sort) {
        BrowserSort.Name -> byName
        BrowserSort.Date -> compareBy<DeviceMedia> { it.modified }
        BrowserSort.Size -> compareBy<DeviceMedia> { it.size }
        BrowserSort.Type -> compareBy<DeviceMedia> { it.extension.ifBlank { it.mime } }
    }
    return files.sortedWith(compareByDescending<DeviceMedia> { it.isFolder }
            .then(if (ascending) order else order.reversed()).then(byName).thenBy { it.uri.toString() })
}

private fun category(mime: String) = when {
    mime.startsWith("image/") -> "Photo"
    mime.startsWith("video/") -> "Video"
    mime.startsWith("audio/") -> "Audio"
    mime == "application/pdf" -> "PDF"
    mime.startsWith("text/") || mime.startsWith("application/vnd.") || mime in setOf("application/rtf", "application/msword", "application/epub+zip") -> "Document"
    else -> "Other"
}

internal suspend fun readBrowserEntries(context: Context, location: Uri, children: Boolean, parent: String?): List<DeviceMedia> {
    val resolver = context.contentResolver
    val target = if (children) DocumentsContract.buildChildDocumentsUriUsingTree(location, DocumentsContract.getDocumentId(location)) else location
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    val operation = currentCoroutineContext()
    val rows = mutableListOf<DeviceMedia>()
    val cursor = resolver.query(target, columns, null, null, null) ?: error("Provider did not return a file listing")
    cursor.use {
        val id = it.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
        val title = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
        val type = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
        val length = it.getColumnIndex(Document.COLUMN_SIZE)
        val date = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
        fun number(index: Int) = if (index < 0 || it.isNull(index)) null else it.getLong(index)
        while (it.moveToNext()) {
            operation.ensureActive()
            val uri = if (children) DocumentsContract.buildDocumentUriUsingTree(location, it.getString(id)) else location
            val name = it.getString(title) ?: "Unnamed file"
            val reported = if (type >= 0) it.getString(type) else null
            val mime = reported?.takeUnless { value -> value == "application/octet-stream" }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase(Locale.ROOT))
                ?: "application/octet-stream"
            rows += DeviceMedia(uri, name, mime, category(mime), number(length)?.takeIf { n -> n >= 0 },
                number(date)?.takeIf { n -> n > 0 }?.div(1000), parent)
        }
    }
    return rows
}

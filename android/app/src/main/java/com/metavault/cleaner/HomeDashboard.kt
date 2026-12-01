package com.metavault.cleaner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun HomeHeading(label: String) {
    Text(label, style = MaterialTheme.typography.titleMedium, color = TextMain)
}

@Composable
internal fun RowScope.HomeMetric(label: String, value: String) {
    Column(Modifier.weight(1f)) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = TextMain)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

@Composable
internal fun RowScope.HomeTile(label: String, icon: ImageVector, click: () -> Unit) {
    AuroraGlassCard(Modifier.weight(1f), onClick = click) {
        AuroraIconContainer(icon)
        Text(label, style = MaterialTheme.typography.titleMedium, color = TextMain)
    }
}

private data class Storage(val used: Long, val free: Long, val exports: Long?, val cache: Long?)

private fun storage(context: Context): Storage {
    val disk = StatFs(context.filesDir.path)
    val exports = if (Build.VERSION.SDK_INT < 29) null else runCatching {
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.SIZE), "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf("${Environment.DIRECTORY_PICTURES}/MetaVault/"), null)?.use { cursor ->
            var bytes = 0L
            while (cursor.moveToNext()) {
                if (cursor.isNull(0)) return@use null
                bytes += cursor.getLong(0)
            }
            bytes
        }
    }.getOrNull()
    val cache = runCatching { context.cacheDir.walkTopDown().onFail { _, error -> throw error }.filter { it.isFile }.sumOf { it.length() } }.getOrNull()
    return Storage(disk.totalBytes - disk.availableBytes, disk.availableBytes, exports, cache)
}

@Composable
internal fun HomeStorage(reload: Int, processed: Int) {
    val context = LocalContext.current
    val data by produceState<Storage?>(null, reload, processed) {
        value = withContext(Dispatchers.IO) { storage(context) }
    }
    fun size(bytes: Long?) = bytes?.let { Formatter.formatShortFileSize(context, it) } ?: if (data == null) "…" else "Unavailable"
    AuroraGlassCard {
        HomeHeading("Device Storage")
        Row { HomeMetric("Used", size(data?.used)); HomeMetric("Free", size(data?.free)) }
        HorizontalDivider(color = Line)
        Row { HomeMetric("Vault Exports", size(data?.exports)); HomeMetric("Temp Cache", size(data?.cache)) }
        Text("Exports in Pictures/MetaVault visible to this app", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

private data class ScannedFile(val uri: Uri, val name: String)
private data class FolderListing(val files: List<ScannedFile>, val limited: Boolean)

private fun scanFolder(context: Context, tree: Uri): FolderListing {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val files = mutableListOf<ScannedFile>()
    return context.contentResolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
        while (files.size < 500 && cursor.moveToNext()) {
            if (cursor.getString(2) == Document.MIME_TYPE_DIR) continue
            files += ScannedFile(DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
                cursor.getString(1) ?: "Unnamed file")
        }
        check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "Folder is still loading. Try again." }
        FolderListing(files, files.size == 500 && cursor.moveToNext())
    } ?: error("Folder is unavailable.")
}

@Composable
internal fun HomeFolderScan(modifier: Modifier, onFile: (Uri) -> Unit) {
    val context = LocalContext.current
    var tree by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(LocalFolder) { tree = it }
    AuroraOutlinedButton(onClick = { picker.launch(null) }, modifier = modifier) { Text("Quick Clean") }
    val folder = tree ?: return
    val listing by produceState<Result<FolderListing>?>(null, folder) {
        value = withContext(Dispatchers.IO) { runCatching { scanFolder(context, folder) } }
    }
    AlertDialog(onDismissRequest = { tree = null }, title = { Text("Quick Clean") }, text = {
        val result = listing
        val scan = result?.getOrNull()
        when {
            result == null -> Text("Reading folder…")
            scan == null -> Text(result.exceptionOrNull()?.localizedMessage ?: "Cannot read folder.")
            scan.files.isEmpty() -> Text("No files directly in this folder.")
            else -> Column {
                Text(if (scan.limited) "First 500 files · choose one to inspect" else "${scan.files.size} files · choose one to inspect")
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(scan.files, key = { it.uri.toString() }) { file ->
                        AuroraTextButton(onClick = { tree = null; onFile(file.uri) }) { Text(file.name) }
                    }
                }
            }
        }
    }, confirmButton = { AuroraTextButton(onClick = { tree = null }) { Text("Close") } })
}

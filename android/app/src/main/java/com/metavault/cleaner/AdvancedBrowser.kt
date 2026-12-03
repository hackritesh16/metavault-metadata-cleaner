package com.metavault.cleaner

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private object BrowserDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>) =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun keepBrowserAccess(context: Context, uri: Uri) {
    val resolver = context.contentResolver
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    runCatching { resolver.takePersistableUriPermission(uri, read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        .onFailure { runCatching { resolver.takePersistableUriPermission(uri, read) } }
}

@Composable
internal fun AdvancedBrowser(
    library: List<DeviceMedia>, loading: Boolean, revision: Int, pickingFor: String?,
    editGroup: CleanerGroup?, accessNeeded: List<String>, onAccess: (String) -> Unit, onRefresh: () -> Unit,
    onPick: () -> Unit, onFile: (DeviceMedia, BrowserAction?) -> Unit
) {
    val context = LocalContext.current
    var source by rememberSaveable { mutableStateOf(BrowserSource.Media) }
    var path by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var names by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var documents by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(BrowserSort.Date) }
    var ascending by rememberSaveable { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var ordering by remember { mutableStateOf(false) }
    fun changeSource(next: BrowserSource) {
        source = next
        filter = ""
        query = ""
    }
    fun up() {
        path = ArrayList(path.dropLast(1))
        names = ArrayList(names.dropLast(1))
        query = ""
    }
    BackHandler(source == BrowserSource.Folder && path.size > 1) { up() }
    val treePicker = rememberLauncherForActivityResult(LocalFolder) { tree ->
        if (tree != null) {
            keepBrowserAccess(context, tree)
            val id = DocumentsContract.getTreeDocumentId(tree)
            path = arrayListOf(DocumentsContract.buildDocumentUriUsingTree(tree, id).toString())
            names = arrayListOf(id.substringAfterLast('/').substringAfterLast(':').ifBlank { "Selected folder" })
            changeSource(BrowserSource.Folder)
        }
    }
    val docPicker = rememberLauncherForActivityResult(BrowserDocument) { uri ->
        if (uri != null) {
            keepBrowserAccess(context, uri)
            documents = ArrayList((documents + uri.toString()).distinct())
            changeSource(BrowserSource.Docs)
        }
    }
    val current = path.lastOrNull()
    var providerRows by remember(source, current, documents) { mutableStateOf(emptyList<DeviceMedia>()) }
    var reading by remember(source, current, documents) { mutableStateOf(source != BrowserSource.Media) }
    var error by remember(source, current, documents) { mutableStateOf<String?>(null) }
    LaunchedEffect(source, current, documents, revision) {
        reading = true
        error = null
        try {
            val parentName = names.lastOrNull()
            val rootFolder = path.size == 1
            var rootTitle: String? = null
            val (rows, warning) = withContext(Dispatchers.IO) {
                when (source) {
                    BrowserSource.Folder -> {
                        val entries = current?.let {
                            val directory = Uri.parse(it)
                            if (rootFolder) {
                                rootTitle = context.contentResolver.query(directory,
                                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                                    if (cursor.moveToFirst()) cursor.getString(0) else null
                                }
                            }
                            readBrowserEntries(context, directory, true, rootTitle ?: parentName)
                        }.orEmpty()
                        entries to null
                    }
                    BrowserSource.Docs -> {
                        var unavailable = 0
                        val result = documents.flatMap { raw ->
                            try { readBrowserEntries(context, Uri.parse(raw), false, null) }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { unavailable++; emptyList() }
                        }
                        result to if (unavailable > 0) "Some documents are unavailable. Choose them again to renew access." else null
                    }
                    BrowserSource.Media -> emptyList<DeviceMedia>() to null
                }
            }
            rootTitle?.let { names = arrayListOf(it) }
            providerRows = rows
            error = warning
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { providerRows = emptyList(); error = "Cannot read this folder. Select it again or check access." }
        finally { reading = false }
    }
    val sorted by key(source, current) {
        produceState(emptyList<DeviceMedia>(), library, providerRows, sort, ascending) {
            val indexed = library
            val selected = providerRows
            val order = sort
            val increasing = ascending
            value = withContext(Dispatchers.Default) {
                val input = when (source) {
                    BrowserSource.Media -> indexed
                    BrowserSource.Folder -> selected
                    BrowserSource.Docs -> (indexed.filter { it.category == "PDF" || it.category == "Document" } + selected).distinctBy { it.uri }
                }
                sortBrowserFiles(input, order, increasing)
            }
        }
    }
    val files by key(source, current) {
        produceState(emptyList<DeviceMedia>(), sorted, query, filter, editGroup) {
            val input = sorted
            val text = query
            val category = filter
            value = withContext(Dispatchers.Default) {
                val scoped = if (editGroup == null) input else input.filter { it.isFolder ||
                    (it.cleanableFormat && editGroup.acceptsEdit(it.name, it.mime)) }
                filterBrowserFiles(scoped, text, category)
            }
        }
    }
    val fileCount = remember(files) { files.count { !it.isFolder } }
    val scroll = rememberLazyGridState()
    // Keep the browser position on return from a metadata workflow; reset it when criteria change.
    val criteria = listOf(source.name, current.orEmpty(), query, filter, sort.name, ascending.toString())
    var previous by rememberSaveable { mutableStateOf(ArrayList(criteria)) }
    LaunchedEffect(criteria) {
        if (previous != criteria) { previous = ArrayList(criteria); scroll.scrollToItem(0) }
    }
    LazyVerticalGrid(columns = if (grid) GridCells.Adaptive(152.dp) else GridCells.Fixed(1), state = scroll,
        contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
        item(key = "toolbar", span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("File Browser", style = MaterialTheme.typography.headlineSmall, color = TextMain)
                        Text(editGroup?.label ?: pickingFor?.let { "Choose a file for $it" } ?: "Tap a file to inspect metadata", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Box {
                        IconButton(onClick = { ordering = true }) { Icon(Icons.Default.Sort, "Sort files", tint = TextMain) }
                        DropdownMenu(ordering, { ordering = false }) {
                            BrowserSort.entries.forEach { choice ->
                                DropdownMenuItem(text = { Text(choice.name) }, trailingIcon = { if (sort == choice) Icon(Icons.Default.Check, null) },
                                    onClick = { sort = choice; ordering = false })
                            }
                            HorizontalDivider()
                            listOf(true to "Ascending", false to "Descending").forEach { (value, label) ->
                                DropdownMenuItem(text = { Text(label) }, trailingIcon = { if (ascending == value) Icon(Icons.Default.Check, null) },
                                    onClick = { ascending = value; ordering = false })
                            }
                        }
                    }
                    IconButton(onClick = { grid = !grid }) { Icon(if (grid) Icons.Default.ViewList else Icons.Default.GridView, if (grid) "List view" else "Grid view", tint = AccentSoft) }
                    Box {
                        IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, "Browser options", tint = TextMain) }
                        DropdownMenu(options, { options = false }) {
                            DropdownMenuItem(text = { Text("Open file picker") }, onClick = { options = false; onPick() })
                            DropdownMenuItem(text = { Text("Refresh") }, onClick = { options = false; onRefresh() })
                            accessNeeded.forEach { label ->
                                DropdownMenuItem(text = { Text("Manage $label access") }, onClick = { options = false; onAccess(label) })
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrowserSource.entries.filterNot { editGroup == CleanerGroup.Visual && it == BrowserSource.Docs }.forEach { next ->
                        FilterChip(modifier = Modifier.weight(1f).heightIn(min = 42.dp), selected = source == next, onClick = {
                            if (next == BrowserSource.Folder && (path.isEmpty() || source == next)) treePicker.launch(null)
                            else changeSource(next)
                        }, leadingIcon = { Icon(when (next) {
                            BrowserSource.Media -> Icons.Default.PhotoLibrary
                            BrowserSource.Docs -> Icons.Default.Description
                            BrowserSource.Folder -> Icons.Default.FolderOpen
                        }, null, Modifier.size(16.dp), tint = if (source == next) Clean else AccentSoft) }, label = { Text(next.name, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Clean.copy(alpha = 0.18f), selectedLabelColor = Clean, containerColor = Surface2.copy(alpha = 0.3f), labelColor = TextMain))
                    }
                }
                if (source == BrowserSource.Docs) AuroraTextButton(onClick = { docPicker.launch(editGroup?.typesFor(BrowserAction.Edit) ?: arrayOf("application/*", "text/*")) }) { Text("Choose document") }
                if (source == BrowserSource.Folder) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (path.size > 1) IconButton(onClick = { up() }) { Icon(Icons.Default.ArrowUpward, "Parent folder") }
                    Text(names.joinToString(" / "), color = TextMain, style = MaterialTheme.typography.labelLarge)
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().heightIn(min = 56.dp), singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
                    placeholder = { Text("Search by filename or extension…", maxLines = 1) },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Clean, unfocusedBorderColor = Muted.copy(alpha = 0.5f)))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    browserFilters.forEach { (label, code) ->
                        if (editGroup == null || code.isEmpty() || (code in setOf("Photo", "Video")) == (editGroup == CleanerGroup.Visual)) FilterChip(selected = code == filter, onClick = { filter = code }, label = { Text(label, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Clean.copy(alpha = 0.2f), selectedLabelColor = Clean, containerColor = Surface2.copy(alpha = 0.3f), labelColor = TextMain))
                    }
                }
                val pending = reading || (source != BrowserSource.Folder && loading)
                Text(if (pending) "Loading files…" else "$fileCount files", color = Muted, style = MaterialTheme.typography.labelLarge)
                error?.let { Text(it, color = Warn) }
                if (!pending && files.isEmpty()) {
                    Text(if (query.isNotEmpty() || filter.isNotEmpty()) "No matching files" else "No accessible files here", color = TextMain)
                    if (source == BrowserSource.Media && accessNeeded.isNotEmpty()) {
                        AuroraTextButton(onClick = { options = true }) { Text("File access options") }
                    }
                }
            }
        }
        items(files, key = { it.uri.toString() }, contentType = { if (it.isFolder) "directory" else "file" }) { file ->
            BrowserCard(file, grid, showActions = editGroup == null, onTap = {
                if (file.isFolder) {
                    if (file.uri.toString() !in path) {
                        path = ArrayList(path + file.uri.toString())
                        names = ArrayList(names + file.name)
                        query = ""
                    }
                } else onFile(file, null)
            }, onAction = { onFile(file, it) })
        }
    }
}

@Composable
private fun BrowserCard(file: DeviceMedia, grid: Boolean, showActions: Boolean, onTap: () -> Unit, onAction: (BrowserAction) -> Unit) {
    val context = LocalContext.current
    var menu by remember(file.uri) { mutableStateOf(false) }
    var editable by remember(file) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(menu, file) {
        if (menu && file.cleanableFormat && editable == null) {
            editable = withContext(Dispatchers.IO) { MetadataEngine.canEdit(context, file.uri, file.name, file.mime) }
        }
    }
    val folder = file.isFolder
    val icon = when {
        folder -> Icons.Default.Folder
        file.category == "Photo" -> Icons.Default.Image
        file.category == "Video" -> Icons.Default.VideoLibrary
        file.category == "Audio" -> Icons.Default.MusicNote
        file.category == "PDF" -> Icons.Default.PictureAsPdf
        else -> Icons.Default.Description
    }
    val thumbnail: @Composable () -> Unit = {
        if (file.category in listOf("Photo", "Video")) {
            Thumb(file.uri, 160, Modifier.size(if (grid) 64.dp else 52.dp).clip(AuroraLayout.buttonShape), icon, file.modified)
        } else AuroraIconContainer(icon)
    }
    val metadata = remember(file) {
        listOfNotNull(file.size?.takeUnless { folder }?.let(::sizeText),
            file.modified?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it * 1000)) },
            file.folder?.trimEnd('/') ?: if (folder) null else "Folder unavailable").joinToString(" · ")
    }
    val info: @Composable () -> Unit = {
        Text(file.name, color = TextMain, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (metadata.isNotBlank()) Text(metadata, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!folder) {
            val type = file.extension.uppercase(Locale.ROOT).ifBlank { file.mime }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(type, color = AccentSoft, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.background(AccentSoft.copy(alpha = 0.14f), RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (file.cleanableFormat) "Cleanable" else "View only",
                    color = if (file.cleanableFormat) Clean else Muted, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.background((if (file.cleanableFormat) Clean else Muted).copy(alpha = 0.14f), RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
                    maxLines = 1)
            }
        }
    }
    val actions: @Composable () -> Unit = {
        if (!folder && showActions) Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Actions for ${file.name}", tint = AccentSoft) }
            DropdownMenu(menu, { menu = false }) {
                BrowserAction.entries.filter { when (it) {
                    BrowserAction.View -> true
                    BrowserAction.Edit -> file.cleanableFormat && editable != false
                    BrowserAction.Remove -> file.cleanableFormat
                    BrowserAction.Compress -> file.compressibleFormat
                } }.forEach { action ->
                    DropdownMenuItem(enabled = action != BrowserAction.Edit || editable == true,
                        text = { Text(action.name) }, onClick = { menu = false; onAction(action) })
                }
            }
        }
    }
    AuroraGlassCard(modifier = Modifier, onClick = onTap) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            thumbnail()
            if (grid) Spacer(Modifier.weight(1f)) else Column(Modifier.weight(1f)) { info() }
            actions()
        }
        if (grid) info()
    }
}

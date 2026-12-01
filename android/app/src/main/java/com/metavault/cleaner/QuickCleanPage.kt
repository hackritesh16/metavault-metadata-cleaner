package com.metavault.cleaner

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Fields that can identify the person or the place: location, device serials and owners, author names.
private val SENSITIVE_KEY = Regex("gps|latitude|longitude|location|serial|owner|artist|author|creator", RegexOption.IGNORE_CASE)

/** How many listed fields look personally identifying. This only reads the field names the scanners return. */
internal fun sensitiveFieldCount(fields: List<MetaField>): Int = fields.count { SENSITIVE_KEY.containsMatchIn(it.key) }

/** "JPEG", "PNG", "PDF"... for the page header. Falls back to the file extension. */
internal fun formatLabel(name: String, mime: String): String = when {
    mime == "image/jpeg" -> "JPEG"
    else -> name.substringAfterLast('.', "").uppercase().ifBlank { mime.substringAfter('/').uppercase().ifBlank { "FILE" } }
}

private val FIELD_ORDER = listOf("Title", "Artist", "Author", "Description", "Comment", "Copyright", "Software")

/** Edit-sheet fields for a kind, in a friendly order. Only fields the engine can really save are listed. */
internal fun quickEditLabels(kind: MetadataEngine.Kind): List<String> =
    (if (kind == MetadataEngine.Kind.IMAGE) MetadataEngine.EDITABLE_IMAGE_TAGS.keys.toList() else MetadataEngine.editableFields(kind))
        .sortedBy { FIELD_ORDER.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }

/** EXIF "Artist" is the picture's author, so the sheet calls it that. */
private fun editLabel(key: String) = if (key == "Artist") "Author" else key

private fun copyText(context: Context, label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

/**
 * Quick Clean: every metadata block of one file, with Edit and Remove pinned at the bottom.
 * It reads the state MainActivity already holds for the selected file, so nothing is scanned twice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickCleanPage(
    uri: Uri, name: String, mime: String, kind: MetadataEngine.Kind, fields: List<MetaField>?,
    inspecting: Boolean, inspectError: String?, editAvailable: Boolean, editValues: MutableMap<String, String>,
    busy: Boolean, error: String?, background: @Composable () -> Unit,
    onBack: () -> Unit, onRemove: () -> Unit, onSaveEdits: () -> Unit
) {
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf(false) }
    BackHandler { if (editing) editing = false else if (!busy) onBack() }
    val fileBytes by produceState<Long?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { toolSource(context, uri).size }.getOrNull() }
    }
    val supported = kind !in setOf(MetadataEngine.Kind.OTHER_MEDIA, MetadataEngine.Kind.UNSUPPORTED)
    val list = fields.orEmpty()
    val blocks = remember(fields, kind) { groupMetadata(kind, list) }
    val format = formatLabel(name, mime)

    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }, color = Bg) {
        background()
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = TextMain) }
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleLarge, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (fields == null) "$format • reading metadata…"
                        else "$format • ${list.size} embedded field(s) • ${sensitiveFieldCount(list)} sensitive",
                        style = MaterialTheme.typography.bodyMedium, color = Muted
                    )
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = AuroraLayout.padding, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(AuroraLayout.gap)
            ) {
                item { StatusBanner(kind, supported, fields, inspecting, inspectError, error) }
                item {
                    AuroraGlassCard {
                        Text("File Properties", style = MaterialTheme.typography.titleMedium, color = AccentSoft)
                        FieldRow("File Name", name, last = false)
                        FieldRow("Format", mime.ifBlank { format }, last = false)
                        FieldRow("File Size", fileBytes?.let(::sizeText) ?: "Unavailable", last = true)
                    }
                }
                items(blocks, key = { it.first }) { (title, group) ->
                    AuroraGlassCard {
                        Text("$title (${group.size})", style = MaterialTheme.typography.titleMedium, color = AccentSoft)
                        group.forEachIndexed { i, f -> FieldRow(f.key, f.value, last = i == group.lastIndex) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = AuroraLayout.padding, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                AuroraOutlinedButton(onClick = { editing = true }, modifier = Modifier.weight(1f),
                    enabled = !busy && !inspecting && fields != null && quickEditLabels(kind).isNotEmpty()) {
                    Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Edit Metadata", maxLines = 1)
                }
                Column(Modifier.weight(1f)) {
                    AuroraGlassButton("Remove Metadata", Icons.Default.CleaningServices, onRemove,
                        enabled = supported && !busy && !inspecting && inspectError == null && fields != null, loading = busy)
                }
            }
        }
        if (editing) {
            ModalBottomSheet(
                onDismissRequest = { if (!busy) editing = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = Bg, contentColor = TextMain
            ) {
                val labels = quickEditLabels(kind)
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().imePadding(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Edit $format Metadata", style = MaterialTheme.typography.headlineSmall, color = TextMain)
                    Text("Leave a field blank to clear it. Changes are saved to a new copy and verified.", color = Muted)
                    if (!editAvailable) Text("Editing is unavailable for this file.", color = Warn)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        labels.forEach { key ->
                            OutlinedTextField(
                                value = editValues[key].orEmpty(), onValueChange = { editValues[key] = it },
                                label = { Text(editLabel(key)) }, singleLine = true,
                                enabled = editAvailable && !busy, modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    error?.let { Text(it, color = Warn) }
                    AuroraGlassButton("Save Edited Copy & Verify", Icons.Default.Edit, onSaveEdits,
                        enabled = editAvailable && !busy && changedMetadata(list, editValues).isNotEmpty(), loading = busy)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(
    kind: MetadataEngine.Kind, supported: Boolean, fields: List<MetaField>?, inspecting: Boolean, inspectError: String?, error: String?
) {
    val found = fields.orEmpty().isNotEmpty()
    val (icon, tint) = if (found && supported) Icons.Default.Warning to Warn else Icons.Default.Shield to Clean
    val (title, detail) = when {
        inspectError != null -> "Could not read metadata" to inspectError
        inspecting || fields == null -> "Reading metadata…" to "Every embedded block will be listed here."
        !supported -> "View only" to "MetaVault can show this file's metadata but cannot clean it yet."
        found -> "Embedded metadata found" to when (kind) {
            MetadataEngine.Kind.IMAGE -> "Remove Metadata makes a cleaned copy. The picture data is not re-encoded."
            else -> "Remove Metadata makes a cleaned copy. Your original stays untouched until you choose how to save."
        }
        else -> "No Removable Embedded Metadata Found" to "Nothing MetaVault can remove was detected in this file."
    }
    AuroraGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(36.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = TextMain)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Muted)
                error?.let { Text(it, color = Warn) }
            }
        }
    }
}

@Composable
private fun FieldRow(key: String, value: String, last: Boolean) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(key, style = MaterialTheme.typography.bodyLarge, color = TextMain)
            Text(value, style = TechnicalLabel, color = Muted)
        }
        IconButton(onClick = { copyText(context, key, value) }) { Icon(Icons.Default.ContentCopy, "Copy $key", tint = Muted) }
    }
    if (!last) HorizontalDivider(color = Line)
}

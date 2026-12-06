package com.metavault.cleaner

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal enum class CleanerGroup(val label: String, val types: Array<String>) {
    Visual("Photo / Video", arrayOf("image/*", "video/*")),
    Documents("PDF / Audio / Documents", arrayOf("application/pdf", "audio/*", BatchFormat.DOCX.mime, BatchFormat.XLSX.mime, BatchFormat.PPTX.mime));

    fun typesFor(action: BrowserAction): Array<String> {
        if (action == BrowserAction.View) return types
        return when (this) {
            Visual -> arrayOf("image/jpeg", "image/png", "image/webp", "video/mp4")
            Documents -> arrayOf("application/pdf", "audio/mpeg", BatchFormat.DOCX.mime, BatchFormat.XLSX.mime, BatchFormat.PPTX.mime)
        }
    }

    fun acceptsEdit(name: String, mime: String) = includes(name, mime) && BatchFormat.resolve(name, mime) != null

    fun includes(name: String, mime: String): Boolean = when (this) {
        Visual -> mime.startsWith("image/") || mime.startsWith("video/") || family(name, mime) in setOf(FileFamily.IMAGE, FileFamily.VIDEO)
        Documents -> mime.startsWith("audio/") || family(name, mime) in setOf(FileFamily.AUDIO, FileFamily.PDF, FileFamily.OFFICE)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CleanerDashboard(
    name: String?, mime: String, group: CleanerGroup, onGroup: (CleanerGroup) -> Unit,
    bytes: Long?, canClean: Boolean, canEdit: Boolean, checking: Boolean, issue: String?,
    onChoose: () -> Unit, onAction: (CleanerGroup, BrowserAction) -> Unit,
    onConvert: () -> Unit, onBatch: () -> Unit, queueTotal: Int, results: List<BatchResult>,
    running: Boolean, finished: Boolean
) {
    var formats by rememberSaveable { mutableStateOf(false) }
    val current = name?.takeIf { group.includes(it, mime) }
    val kind = if (current != null) MetadataEngine.kindOf(current, mime) else MetadataEngine.Kind.UNSUPPORTED
    PageHeading("Cleaner", "Inspect, edit and remove supported metadata on your device.")
    AuroraGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraIconContainer(Icons.Default.CleaningServices)
            Text("Metadata Cleaner & Editor", style = MaterialTheme.typography.titleLarge, color = TextMain)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CleanerGroup.entries.forEach { choice ->
                FilterChip(
                    selected = group == choice,
                    onClick = { onGroup(choice) },
                    leadingIcon = if (group == choice) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null,
                    label = { Text(choice.label, maxLines = 1) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Surface2.copy(alpha = 0.35f),
                        labelColor = TextMain,
                        selectedContainerColor = AccentSoft.copy(alpha = 0.20f),
                        selectedLabelColor = TextMain,
                        selectedLeadingIconColor = AccentSoft
                    )
                )
            }
        }
        HorizontalDivider(color = Muted.copy(alpha = 0.18f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(if (current == null) "Choose a file" else "Selected file", style = MaterialTheme.typography.labelMedium, color = Muted)
                if (current != null) {
                    Text(current, style = MaterialTheme.typography.titleMedium, color = TextMain, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(mime.ifBlank { null }, bytes?.let(::sizeText)).joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            AuroraTextButton(onClick = onChoose) {
                Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (current == null) "Browse files" else "Change file")
            }
        }
        if (current != null) {
            Text(when {
                exceedsCleanLimit(kind, bytes) -> "This file exceeds the ${if (kind == MetadataEngine.Kind.MP4) "512 MB" else "64 MB"} metadata limit."
                issue != null -> issue
                !canClean -> "Metadata editing and removal are unavailable for this format."
                kind == MetadataEngine.Kind.MP4 && exceedsMetadataLimit(bytes) -> "Large MP4: container metadata removal supports up to 512 MB; editing is limited to 64 MB."
                checking -> "Checking editable fields…"
                !canEdit -> "Editing is unavailable for this file."
                else -> "View, edit or remove metadata from this file."
            }, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        AuroraGlassButton("View Metadata", Icons.Default.Search, { onAction(group, BrowserAction.View) })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AuroraOutlinedButton(enabled = current == null || canEdit, onClick = { onAction(group, BrowserAction.Edit) }) {
                Icon(Icons.Default.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Edit Metadata")
            }
            AuroraOutlinedButton(enabled = current == null || canClean, onClick = { onAction(group, BrowserAction.Remove) }) {
                Icon(Icons.Default.CleaningServices, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Remove Metadata")
            }
        }
    }
    AuroraGlassCard(onClick = onConvert) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraIconContainer(Icons.Default.AspectRatio)
            Column(Modifier.weight(1f)) {
                Text("Compression & Format Converter", style = MaterialTheme.typography.titleMedium, color = TextMain)
                Text("Open converter", color = AccentSoft, style = MaterialTheme.typography.labelLarge)
            }
            Icon(Icons.Default.ChevronRight, null, tint = Muted)
        }
    }
    AuroraGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraIconContainer(Icons.Default.Collections)
            Text("Batch Processing Queue", style = MaterialTheme.typography.titleMedium, color = TextMain)
        }
        if (queueTotal == 0) Text("Clean multiple files and verify each saved copy.", color = Muted, style = MaterialTheme.typography.bodySmall)
        else {
            val counts = results.groupingBy { it.status }.eachCount()
            if (running) AuroraProgress(results.size, queueTotal)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${counts[BatchStatus.SAVED] ?: 0} saved", color = Clean)
                Text("${counts[BatchStatus.SKIPPED] ?: 0} skipped", color = Muted)
                Text("${counts[BatchStatus.FAILED] ?: 0} failed", color = if (BatchStatus.FAILED in counts) Warn else Muted)
                val remaining = queueTotal - results.size
                if (remaining > 0) Text("$remaining " + if (finished) "unprocessed" else "remaining", color = TextMain)
            }
        }
        AuroraOutlinedButton(onClick = onBatch) { Text(if (queueTotal == 0) "Choose batch files" else "Open queue") }
    }
    AuroraGlassCard {
        AuroraTextButton(onClick = { formats = !formats }) {
            Icon(if (formats) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            Text(if (formats) "Hide format capabilities" else "Show format capabilities")
        }
        if (formats) {
            Text("Clean · Edit · Compress", style = MaterialTheme.typography.titleMedium, color = TextMain)
            val rows = listOf(
                "JPEG / PNG / WebP" to "Clean metadata blocks · Edit supported EXIF · Compress or convert still images.",
                "MP4" to "Clean and edit supported container tags by stream copy · Convert supported SDR video.",
                "MOV" to "View metadata · Clean and edit unavailable · Convert supported SDR video.",
                "MP3" to "Clean ID3v1/v2 · Edit supported ID3v2.3 text · Convert audio.",
                "M4A / FLAC / OGG" to "View metadata · Clean and edit unavailable · Convert a single audio track.",
                "PDF" to "Clean Info and catalog XMP · Edit Info · Optimize eligible PDFs. Signed or encrypted files have restrictions.",
                "DOCX / XLSX / PPTX" to "Clean selected properties · Edit existing core properties in unsigned packages · Recompress the package."
            )
            rows.forEach { (format, details) ->
                HorizontalDivider()
                Text(format, style = MaterialTheme.typography.labelLarge, color = Clean)
                Text(details, color = TextMain, style = MaterialTheme.typography.bodySmall)
            }
            Text("Most metadata tools and batch operations have a 64 MB limit. Single-file MP4 metadata removal supports up to 512 MB via disk-backed stream copy, depending on available storage. Media conversion accepts up to 512 MB.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

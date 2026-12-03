package com.metavault.cleaner

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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

    fun includes(name: String, mime: String): Boolean = when (this) {
        Visual -> mime.startsWith("image/") || mime.startsWith("video/") || family(name, mime) in setOf(FileFamily.IMAGE, FileFamily.VIDEO)
        Documents -> mime.startsWith("audio/") || family(name, mime) in setOf(FileFamily.AUDIO, FileFamily.PDF, FileFamily.OFFICE)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CleanerDashboard(
    name: String?, mime: String, group: CleanerGroup, onGroup: (CleanerGroup) -> Unit,
    onBrowse: () -> Unit, onAction: (CleanerGroup, BrowserAction) -> Unit,
    onConvert: () -> Unit, onBatch: () -> Unit, queueTotal: Int, complete: Int, running: Boolean
) {
    var formats by rememberSaveable { mutableStateOf(false) }
    PageHeading("Cleaner", "Inspect, edit and remove supported metadata on your device.")
    AuroraGlassCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraIconContainer(Icons.Default.CleaningServices)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Metadata Cleaner & Editor", style = MaterialTheme.typography.titleMedium, color = TextMain)
                Text("Choose a file and select your metadata operation.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        HorizontalDivider(color = Muted.copy(alpha = 0.18f))
        Text("File categories", color = TextMain, style = MaterialTheme.typography.labelLarge)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            CleanerGroup.entries.forEach { choice ->
                FilterChip(
                    selected = group == choice, onClick = { onGroup(choice) },
                    label = { Text(choice.label, maxLines = 1) },
                    leadingIcon = if (group == choice) {
                        { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }
                    } else null,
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
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Current selection", style = MaterialTheme.typography.labelMedium, color = Muted)
                Text(name?.takeIf { group.includes(it, mime) } ?: "Choose a file",
                    style = MaterialTheme.typography.bodyMedium, color = TextMain,
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            AuroraTextButton(onClick = onBrowse) {
                Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Browse files")
            }
        }
        // Full-width buttons are readable on narrow screens and with large accessibility fonts.
        // All three actions now select their target file through the same in-app browser.
        AuroraGlassButton("View Metadata", Icons.Default.Search, { onAction(group, BrowserAction.View) })
        AuroraGlassButton("Edit Metadata", Icons.Default.Edit,
            { onAction(group, BrowserAction.Edit) }, primary = false)
        AuroraGlassButton("Remove Metadata", Icons.Default.CleaningServices,
            { onAction(group, BrowserAction.Remove) }, primary = false)
        Text("Only supported metadata is modified. Review the prepared copy before saving.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    AuroraGlassCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraIconContainer(Icons.Default.AspectRatio)
            Column(Modifier.weight(1f)) {
                Text("Compression & Format Converter", color = TextMain,
                    style = MaterialTheme.typography.titleMedium)
                Text("Resize images, adjust quality, or convert supported media.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        AuroraGlassButton("Open converter", Icons.Default.AspectRatio, onConvert, primary = false)
    }
    AuroraGlassCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraIconContainer(Icons.Default.Collections)
            Column(Modifier.weight(1f)) {
                Text("Batch Processing Queue", style = MaterialTheme.typography.titleMedium, color = TextMain)
                Text(if (queueTotal == 0) "Select multiple files and save verified copies."
                    else "$complete of $queueTotal processed" + if (running) " · Running" else "",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        AuroraGlassButton(if (queueTotal == 0) "Choose batch files" else "Open queue",
            Icons.Default.Collections, onBatch, primary = false)
    }
    AuroraGlassCard {
        AuroraTextButton(onClick = { formats = !formats }) { Text(if (formats) "Hide format capabilities" else "Show format capabilities") }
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
            Text("Most metadata tools and batch operations have a 64 MB limit. Single-file MP4 metadata removal supports up to 512 MB via disk-backed stream copy, depending on available storage. Video/audio are not re-encoded; stream-level metadata may remain. Media conversion accepts up to 512 MB.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

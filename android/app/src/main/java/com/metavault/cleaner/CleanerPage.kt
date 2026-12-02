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

@Composable
internal fun CleanerDashboard(
    name: String?, mime: String, group: CleanerGroup, onGroup: (CleanerGroup) -> Unit,
    onAction: (CleanerGroup, BrowserAction) -> Unit,
    onConvert: () -> Unit, onBatch: () -> Unit, queueTotal: Int, complete: Int, running: Boolean
) {
    var formats by rememberSaveable { mutableStateOf(false) }
    Text("Cleaner", style = MaterialTheme.typography.headlineMedium, color = TextMain)
    AuroraGlassCard {
        Text("Metadata Cleaner & Editor", style = MaterialTheme.typography.titleLarge, color = TextMain)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CleanerGroup.entries.forEach { choice ->
                FilterChip(selected = group == choice, onClick = { onGroup(choice) }, label = { Text(choice.label) })
            }
        }
        val current = name?.takeIf { group.includes(it, mime) }
        Text(current ?: "Choose a file when you open a tool.", color = Muted)
        AuroraGlassButton("View Metadata", Icons.Default.Search, { onAction(group, BrowserAction.View) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AuroraOutlinedButton(onClick = { onAction(group, BrowserAction.Edit) }, modifier = Modifier.weight(1f)) { Text("Edit Metadata") }
            AuroraOutlinedButton(onClick = { onAction(group, BrowserAction.Remove) }, modifier = Modifier.weight(1f)) { Text("Remove Metadata") }
        }
        Text("Cleaning keeps encoded pixels and supported media streams. Review the prepared copy before saving.", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    AuroraGlassCard {
        Text("Compression & Format Converter", style = MaterialTheme.typography.titleMedium)
        Text("Resize images and video, adjust quality or export audio as M4A or FLAC.", color = Muted)
        AuroraGlassButton("Open converter", Icons.Default.AspectRatio, onConvert)
    }
    AuroraGlassCard {
        Text("Batch Processing Queue", style = MaterialTheme.typography.titleMedium)
        Text(if (queueTotal == 0) "Select multiple files, review output names and save verified copies."
            else "$complete of $queueTotal processed" + if (running) " · Running" else "", color = Muted)
        AuroraGlassButton(if (queueTotal == 0) "Choose batch files" else "Open queue", Icons.Default.Collections, onBatch)
    }
    AuroraGlassCard {
        AuroraTextButton(onClick = { formats = !formats }) { Text(if (formats) "Hide format capabilities" else "Show format capabilities") }
        if (formats) {
            Text("Clean · Edit · Compress", style = MaterialTheme.typography.titleMedium)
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
            Text("Metadata operations support up to 64 MB, with a lower safe limit for batch work on some devices. Media conversion accepts up to 512 MB and checks available storage.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

package com.metavault.cleaner

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// View Metadata: a read-only page that groups the fields the existing MetadataEngine already
// found. It never scans the file itself, so what it shows always matches the inspection result.
// ---------------------------------------------------------------------------------------------

internal enum class MetaBlock(val title: String) {
    BASIC("Basic"),
    EXIF("EXIF"),
    GPS("GPS"),
    XMP("XMP"),
    IPTC("IPTC"),
    C2PA("C2PA"),
    PROPERTIES("Properties"),
    OTHER("Additional blocks"),
}

internal data class MetaGroup(val block: MetaBlock, val title: String, val fields: List<MetaField>)

/** Labels of the general, human-readable image fields shown first. */
private val BASIC_LABELS =
    setOf(
        "Camera make",
        "Camera model",
        "Software",
        "Date",
        "Date taken",
        "Date digitized",
        "Artist",
        "Copyright",
        "Description",
        "User comment",
        "Owner name",
        "Image width",
        "Image length",
        "Orientation",
    )

/**
 * Decides which block a field belongs to from the label the engine gave it. Every field lands in
 * exactly one block; anything unrecognised goes to [MetaBlock.OTHER] instead of being dropped.
 */
internal fun classifyField(field: MetaField, kind: MetadataEngine.Kind, exifLabels: Set<String>): MetaBlock {
    val label = field.key
    return when (kind) {
        MetadataEngine.Kind.IMAGE ->
            when {
                label.startsWith("C2PA") -> MetaBlock.C2PA
                label.startsWith("XMP") -> MetaBlock.XMP
                label.startsWith("IPTC") -> MetaBlock.IPTC
                label == "GPS position" || label.startsWith("Gps ", ignoreCase = true) -> MetaBlock.GPS
                label in BASIC_LABELS -> MetaBlock.BASIC
                label == "EXIF block" || label in exifLabels -> MetaBlock.EXIF
                else -> MetaBlock.OTHER
            }
        MetadataEngine.Kind.OFFICE -> MetaBlock.PROPERTIES
        MetadataEngine.Kind.MP3,
        MetadataEngine.Kind.OTHER_MEDIA ->
            if (label == "Location") MetaBlock.GPS else MetaBlock.PROPERTIES
        MetadataEngine.Kind.UNSUPPORTED -> MetaBlock.OTHER
    }
}

/** Groups fields in a fixed block order, keeping the engine's order inside each block. */
internal fun groupMetadata(
    fields: List<MetaField>,
    kind: MetadataEngine.Kind,
    exifLabels: Set<String>,
): List<MetaGroup> {
    val byBlock = fields.groupBy { classifyField(it, kind, exifLabels) }
    return MetaBlock.entries.mapNotNull { block ->
        val list = byBlock[block] ?: return@mapNotNull null
        val title =
            if (block == MetaBlock.PROPERTIES)
                if (kind == MetadataEngine.Kind.OFFICE) "Document properties" else "Media properties"
            else block.title
        MetaGroup(block, title, list)
    }
}

internal fun fileTypeLabel(name: String, mime: String): String {
    val ext = name.substringAfterLast('.', "").uppercase(Locale.ROOT)
    val type = mime.takeIf { it.isNotBlank() && it != "application/octet-stream" }
    return when {
        ext.isNotEmpty() && type != null -> "$ext · $type"
        ext.isNotEmpty() -> ext
        type != null -> type
        else -> "Unknown type"
    }
}

@Composable
private fun HeaderPair(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = TextMain)
    }
}

@Composable
private fun MetaGroupCard(group: MetaGroup, expanded: Boolean, onToggle: () -> Unit) {
    AuroraGlassCard {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = AuroraLayout.touchTarget)
                .clickable(
                    role = Role.Button,
                    onClickLabel = (if (expanded) "Collapse " else "Expand ") + group.title,
                    onClick = onToggle,
                )
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AuroraLayout.gap),
        ) {
            Text(
                group.title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = TextMain,
            )
            Text("${group.fields.size}", style = TechnicalLabel, color = Muted)
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                null,
                tint = Muted,
            )
        }
        if (expanded)
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.fields.forEachIndexed { index, field ->
                        if (index > 0) HorizontalDivider(color = Line)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                field.key,
                                color = Muted,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(0.4f),
                            )
                            Text(
                                field.value,
                                color = TextMain,
                                style = TechnicalLabel,
                                modifier = Modifier.weight(0.6f),
                            )
                        }
                    }
                }
            }
    }
}

@Composable
internal fun ViewMetadataPage(
    fileName: String,
    mime: String,
    size: Long?,
    kind: MetadataEngine.Kind,
    uri: Uri?,
    fields: List<MetaField>?,
    inspecting: Boolean,
    inspectError: String?,
    locationMayBeHidden: Boolean,
    onLocationAccess: () -> Unit,
    busy: Boolean,
    viewerBackground: @Composable () -> Unit,
    onChangeFile: () -> Unit,
    onRemove: () -> Unit,
    preview: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeading(
            "View metadata",
            "Everything MetaVault can read in this file. Nothing is changed on this page.",
        )
        if (uri == null) {
            AuroraGlassCard {
                Icon(Icons.Default.FolderOpen, null, tint = AccentSoft)
                Text("No file selected", style = MaterialTheme.typography.titleMedium, color = TextMain)
                Text(
                    "Pick a photo, MP3 or Office file from Browse to see its metadata.",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                AuroraGlassButton("Choose a file", Icons.Default.FolderOpen, onChangeFile)
            }
            return@Column
        }
        key(uri) {
            val groups =
                remember(fields, kind) {
                    groupMetadata(
                        fields.orEmpty(),
                        kind,
                        if (kind == MetadataEngine.Kind.IMAGE) MetadataEngine.exifLabels()
                        else emptySet(),
                    )
                }
            // Collapsed block titles, joined so the state survives rotation without a custom saver.
            var collapsed by rememberSaveable { mutableStateOf("") }
            val collapsedSet = collapsed.split('|').filter { it.isNotEmpty() }.toSet()
            fun toggle(title: String) {
                val next = collapsedSet.toMutableSet()
                if (!next.add(title)) next.remove(title)
                collapsed = next.joinToString("|")
            }

            AuroraGlassCard {
                preview()
                Text(
                    fileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextMain,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(AuroraLayout.gap)) {
                    HeaderPair("Type", fileTypeLabel(fileName, mime), Modifier.weight(1.5f))
                    HeaderPair("Size", size?.let(::sizeText) ?: "Unknown", Modifier.weight(1f))
                }
                AuroraTextButton(onClick = onChangeFile, enabled = !busy) {
                    Text("Choose a different file")
                }
            }

            if (kind == MetadataEngine.Kind.IMAGE && locationMayBeHidden)
                AuroraGlassCard {
                    Text(
                        "Android may hide GPS location here. Optional location-metadata access reads location already stored in this photo; it does not track your device.",
                        color = Warn,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    AuroraTextButton(onClick = onLocationAccess, enabled = !busy && !inspecting) {
                        Text("Allow location metadata")
                    }
                }

            when {
                inspecting -> AuroraGlassCard { AuroraLoadingLabel("Reading metadata…") }
                inspectError != null ->
                    AuroraGlassCard {
                        Text(inspectError, color = Warn, style = MaterialTheme.typography.bodySmall)
                    }
                kind == MetadataEngine.Kind.UNSUPPORTED ->
                    AuroraGlassCard {
                        Text(
                            "Viewing metadata is not supported for this format yet.",
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                fields == null ->
                    AuroraGlassCard {
                        Text("No metadata loaded.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                fields.isEmpty() ->
                    AuroraGlassCard {
                        Text(
                            "No metadata found in the fields MetaVault can read.",
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${fields.size} fields in ${groups.size} blocks",
                            Modifier.weight(1f),
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        AuroraTextButton(onClick = { collapsed = "" }) { Text("Expand all") }
                        AuroraTextButton(
                            onClick = { collapsed = groups.joinToString("|") { it.title } }
                        ) {
                            Text("Collapse all")
                        }
                    }
                    groups.forEach { group ->
                        MetaGroupCard(group, group.title !in collapsedSet) { toggle(group.title) }
                    }
                }
            }

            if (kind == MetadataEngine.Kind.IMAGE)
                AuroraGlassCard {
                    Text(
                        "Raw metadata blocks",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextMain,
                    )
                    Text(
                        "Open the byte-level viewer to inspect every embedded block.",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    AdvancedMetadataEntry(uri, enabled = !busy, background = viewerBackground)
                }

            val canRemove =
                kind == MetadataEngine.Kind.IMAGE ||
                    kind == MetadataEngine.Kind.MP3 ||
                    kind == MetadataEngine.Kind.OFFICE
            AuroraGlassButton(
                "Remove Metadata",
                Icons.Default.AutoAwesome,
                onRemove,
                enabled = canRemove && !busy,
            )
            if (!canRemove)
                Text(
                    "Removing metadata is not supported for this format yet. Your file is unchanged.",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
        }
    }
}

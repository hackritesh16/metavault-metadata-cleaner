package com.metavault.cleaner

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.ui.Alignment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun metadataExtension(name: String, mime: String): String =
    name.substringAfterLast('.', "").lowercase().ifBlank {
        MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: error("Unknown output extension")
    }

internal fun changedMetadata(original: List<MetaField>, values: Map<String, String>): Map<String, String> {
    val before = original.associate { it.key to it.value }
    return values.filter { (key, value) -> value != before[key].orEmpty() }
}

/** Fields the Edit page can only show: everything when editing is unavailable, otherwise those without an editor. */
internal fun readOnlyMetadata(fields: List<MetaField>, editableKeys: Set<String>, editable: Boolean): List<MetaField> =
    if (editable) fields.filter { it.key !in editableKeys } else fields

internal fun verifyMetadataEdits(context: Context, uri: Uri, ext: String, expected: Map<String, String>) {
    val saved = if (ext == "mp3") Mp3Metadata.inspect(MetadataEngine.load(context, uri))
        else MetadataEngine.inspect(context, uri, "saved.$ext", "")
    expected.forEach { (key, value) ->
        val actual = saved.firstOrNull { it.key == key }?.value.orEmpty()
        check(actual == value.ifBlank { "" }) { "Saved field could not be verified: $key" }
    }
}

// Convert from the prepared copy each time so repeated format changes never compound quality loss.
internal fun convertMetadataCopy(context: Context, bytes: ByteArray, ext: String, edits: Map<String, String>): ByteArray {
    val format = Output.entries.first { it.ext == ext }
    val source = File.createTempFile("metadata-source-", ".tmp", context.cacheDir)
    try {
        val output = File.createTempFile("metadata-output-", ".$ext", context.cacheDir)
        try {
            source.writeBytes(bytes)
            transformImage(source, output, TransformPlan(image = format, quality = 96)) {}
            val uri = Uri.fromFile(output)
            if (edits.isEmpty()) return MetadataEngine.load(context, uri)
            return MetadataEngine.editImage(context, uri, edits.mapKeys { MetadataEngine.EDITABLE_IMAGE_TAGS.getValue(it.key) }).bytes
        } finally { output.delete() }
    } finally { source.delete() }
}

@Composable
internal fun MetadataFileInfo(uri: Uri, name: String, mime: String) {
    val context = LocalContext.current
    val bytes by produceState<Long?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { toolSource(context, uri).size }.getOrNull() }
    }
    val preview = rememberPreview(uri, family(name, mime), mime)
    AuroraGlassCard {
        Text(
            text = name,
            style = MaterialTheme.typography.titleMedium,
            color = TextMain,
            softWrap = true
        )
        Text("${mime.ifBlank { "Unknown type" }} · ${bytes?.let(::sizeText) ?: "Size unavailable"}", color = Muted)
        preview?.bitmap?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "File preview",
                modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 340.dp),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit
            )
        }
        preview?.text?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun MetadataGroups(fields: List<MetaField>, kind: MetadataEngine.Kind) {
    if (fields.isEmpty()) Text(if (kind == MetadataEngine.Kind.UNSUPPORTED) "Unsupported file format" else "No fields to display", color = Muted)
    remember(fields, kind) { groupMetadata(kind, fields) }.forEach { (title, group) ->
        // The View screen shows every detected field immediately; users may collapse a block.
        var expanded by rememberSaveable(title) { mutableStateOf(true) }
        AuroraGlassCard {
            AuroraTextButton(onClick = { expanded = !expanded }) {
                Text("$title (${group.size}) · " + if (expanded) "Show less" else "Show more")
            }
            if (expanded) group.forEachIndexed { index, field ->
                Row(
                    modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.Top
                ) {
                    Text(
                        text = field.key,
                        modifier = Modifier.weight(0.43f),
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        softWrap = true
                    )
                    Text(
                        text = field.value,
                        modifier = Modifier.weight(0.57f),
                        style = TechnicalLabel,
                        color = TextMain,
                        softWrap = true
                    )
                }
                if (index != group.lastIndex) {
                    HorizontalDivider(color = Muted.copy(alpha = 0.18f))
                }
            }
        }
    }
}

@Composable
internal fun MetadataRemovalSummary(kind: MetadataEngine.Kind, fields: List<MetaField>) {
    AuroraGlassCard {
        Text("Metadata removal preview", style = MaterialTheme.typography.titleMedium, color = TextMain)
        Text(when (kind) {
            MetadataEngine.Kind.IMAGE -> "Remove supported EXIF, GPS and embedded metadata blocks. Orientation and some format-specific data may remain."
            MetadataEngine.Kind.MP3 -> "Remove supported ID3v1 and ID3v2 tags while preserving audio frames."
            MetadataEngine.Kind.MP4 -> "Remove supported MP4 container tags. Stream-level metadata may remain."
            MetadataEngine.Kind.PDF -> "Clear document Info and catalog XMP. Page content and attachments remain."
            MetadataEngine.Kind.OFFICE -> "Clear supported Office core and application properties. Embedded files and revision history remain."
            else -> "This format is available for inspection only."
        }, color = Muted)
        val candidates = fields.filter { f ->
            f.key in MetadataEngine.editableFields(kind) ||
                f.key in MetadataEngine.EDITABLE_IMAGE_TAGS ||
                listOf("GPS", "XMP", "IPTC", "C2PA", "EXIF", "ID3", "author", "creator", "producer", "comment", "title")
                    .any { token -> f.key.contains(token, ignoreCase = true) }
        }
        Text("Detected metadata: ${fields.size} fields", color = Muted)
        // Show real metadata even when the field names are not in the removal-name heuristic.
        // These are inspection samples, not a promise that every displayed field is removable.
        val previewFields = if (candidates.isNotEmpty()) candidates else fields
        if (previewFields.isNotEmpty()) {
            Text("Metadata preview", style = MaterialTheme.typography.titleSmall, color = TextMain)
            previewFields.take(5).forEachIndexed { index, field ->
                Row(
                    modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.Top
                ) {
                    Text(field.key, modifier = Modifier.weight(0.43f),
                        color = Muted, style = MaterialTheme.typography.bodySmall, softWrap = true)
                    Text(field.value, modifier = Modifier.weight(0.57f),
                        color = TextMain, style = TechnicalLabel, softWrap = true)
                }
                if (index < minOf(previewFields.size, 5) - 1)
                    HorizontalDivider(color = Muted.copy(alpha = 0.18f))
            }
            if (fields.size > 5) Text("Showing a short preview. View Metadata displays all detected fields.", color = Muted)
        } else {
            Text("No metadata fields were detected in this file.", color = Muted)
        }
        Text("Cleaning removes only metadata supported by this format. Review the prepared copy in Advanced Save.", color = Muted)
    }
}
@Composable
internal fun MetadataEditor(kind: MetadataEngine.Kind, editable: Boolean, fields: List<MetaField>?, values: MutableMap<String, String>, busy: Boolean) {
    if (fields == null) return
    val editableKeys: Set<String> = if (kind == MetadataEngine.Kind.IMAGE)
        MetadataEngine.EDITABLE_IMAGE_TAGS.keys else MetadataEngine.editableFields(kind).toSet()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val groups = remember(kind, fields, editableKeys) {
        val existing = fields.filter { it.key !in editableKeys }
        groupMetadata(kind, existing)
    }

    if (editable && editableKeys.isNotEmpty()) {
        var editorsOpen by rememberSaveable(kind) { mutableStateOf(false) }
        AuroraGlassCard {
            AuroraTextButton(onClick = { editorsOpen = !editorsOpen }) {
                Text("Editable metadata (${editableKeys.size}) · " + if (editorsOpen) "Show less" else "Show more")
            }
            if (editorsOpen) editableKeys.forEach { label ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedTextField(value = values[label].orEmpty(), onValueChange = { values[label] = it },
                        label = { Text(label) }, enabled = !busy, singleLine = false,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(values[label].orEmpty())) }) {
                        Icon(androidx.compose.material.icons.Icons.Default.ContentCopy,
                            contentDescription = "Copy $label", tint = AccentSoft)
                    }
                }
            }
        }
    } else {
        Text("Editing is unavailable for this file. You can still inspect and copy its metadata.", color = Muted)
    }

    if (groups.isEmpty() && fields.isEmpty()) Text("No metadata detected.", color = Muted)
    groups.forEach { (title, group) ->
        var expanded by rememberSaveable(kind, title) { mutableStateOf(false) }
        AuroraGlassCard {
            AuroraTextButton(onClick = { expanded = !expanded }) {
                Text("$title (${group.size}) · " + if (expanded) "Show less" else "Show more")
            }
            if (expanded) group.forEachIndexed { index, field ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(field.key, color = Muted, style = MaterialTheme.typography.labelMedium)
                        Text(field.value, color = TextMain, style = TechnicalLabel, softWrap = true)
                    }
                    IconButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(field.value)) }) {
                        Icon(androidx.compose.material.icons.Icons.Default.ContentCopy,
                            contentDescription = "Copy ${field.key}", tint = AccentSoft)
                    }
                }
                if (index != group.lastIndex) HorizontalDivider(color = Muted.copy(alpha = 0.18f))
            }
        }
    }
}

/** Compact, read-only metadata inspector heading; the complete detected fields remain in MetadataGroups. */
@Composable
internal fun MetadataInspectorHeader(name: String, mime: String, kind: MetadataEngine.Kind, fields: List<MetaField>) {
    AuroraGlassCard {
        Text(name, color = TextMain, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text("${metadataExtensionOrType(name, mime)} · ${fields.size} embedded metadata field(s)",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        Text(
            if (kind == MetadataEngine.Kind.UNSUPPORTED || kind == MetadataEngine.Kind.OTHER_MEDIA)
                "Metadata inspection only · Cleaning unavailable for this format"
            else "Metadata detected on this device · Only supported fields can be removed",
            color = Clean, style = MaterialTheme.typography.bodySmall
        )
    }
}

private fun metadataExtensionOrType(name: String, mime: String): String =
    name.substringAfterLast('.', "").takeIf { it.isNotBlank() }?.uppercase(java.util.Locale.ROOT)
        ?: mime.ifBlank { "Unknown format" }

/** Theme-reactive inspector title with a soft glowing gradient underline. */
/** Hue-rotated opposite of a theme colour, kept bright enough to glow on the dark background. */
internal fun oppositeOf(c: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    hsv[0] = (hsv[0] + 180f) % 360f
    if (hsv[1] >= 0.08f) hsv[1] = hsv[1].coerceAtLeast(0.45f)
    hsv[2] = hsv[2].coerceAtLeast(0.88f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

@Composable
internal fun MetadataInspectorTitle(text: String = "Metadata Inspector") {
    val assets = LocalContext.current.assets
    val family = remember(assets) {
        runCatching { FontFamily(android.graphics.Typeface.createFromAsset(assets, "fonts/Air Travelers Personal Use.otf")) }
            .getOrNull() ?: DisplayFont
    }
    val start = oppositeOf(Accent)
    val end = oppositeOf(AccentSoft)
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text,
            style = TextStyle(
                fontFamily = family, fontSize = 38.sp, lineHeight = 46.sp,
                brush = Brush.horizontalGradient(listOf(start, end)),
                shadow = Shadow(color = start.copy(alpha = 0.75f), offset = Offset(0f, 7f), blurRadius = 26f)),
            maxLines = 1)
        Canvas(Modifier.fillMaxWidth(0.7f).height(12.dp)) {
            val from = Offset(0f, size.height / 2f)
            val to = Offset(size.width, size.height / 2f)
            drawLine(Brush.horizontalGradient(listOf(start.copy(alpha = 0.0f),
                start.copy(alpha = 0.32f), end.copy(alpha = 0.0f))),
                start = from, end = to, strokeWidth = size.height)
            drawLine(Brush.horizontalGradient(listOf(start, end.copy(alpha = 0.0f))),
                start = from, end = to, strokeWidth = 2.dp.toPx())
        }
    }
}

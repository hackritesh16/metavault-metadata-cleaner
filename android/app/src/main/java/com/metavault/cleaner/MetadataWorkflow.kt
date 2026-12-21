package com.metavault.cleaner

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.Alignment
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontStyle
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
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
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = name, style = MaterialTheme.typography.titleMedium, color = TextMain, softWrap = true)
                Text("${mime.ifBlank { "Unknown type" }} · ${bytes?.let(::sizeText) ?: "Size unavailable"}", color = Muted)
            }
            preview?.bitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = "File preview",
                    modifier = Modifier.size(width = 132.dp, height = 176.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.25f)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                )
            }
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
        Text("Cleaning removes only metadata supported by this format. Review the prepared copy on the save screen.", color = Muted)
    }
}
/** All detected metadata stays visible in its original block; only supported fields are editable. */
@Composable
internal fun MetadataEditor(
    kind: MetadataEngine.Kind,
    editable: Boolean,
    fields: List<MetaField>?,
    values: MutableMap<String, String>,
    busy: Boolean
) {
    if (fields == null) return

    val editableKeys: Set<String> = if (kind == MetadataEngine.Kind.IMAGE)
        MetadataEngine.EDITABLE_IMAGE_TAGS.keys else MetadataEngine.editableFields(kind).toSet()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // Preserve every inspected field, including editable fields, under the same
    // category as View Metadata. Do not silently hide editable fields from groups.
    val groups = remember(kind, fields) { groupMetadata(kind, fields) }
    val existingKeys = remember(fields) { fields.map { it.key }.toSet() }
    val addableKeys = editableKeys.filterNot { it in existingKeys }

    if (!editable) {
        Text("Editing is unavailable for this file. You can still inspect and copy its metadata.", color = Muted)
    }
    if (fields.isEmpty()) {
        Text("No embedded metadata detected.", color = Muted)
    }

    // The Edit screen starts collapsed, unlike View Metadata, which starts expanded.
    groups.forEach { (title, group) ->
        var expanded by rememberSaveable(kind, title) { mutableStateOf(false) }
        AuroraGlassCard {
            AuroraTextButton(onClick = { expanded = !expanded }) {
                Text("$title (${group.size}) · " + if (expanded) "Show less" else "Show more")
            }
            if (expanded) group.forEachIndexed { index, field ->
                val supportsEditing = editable && field.key in editableKeys
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (supportsEditing) {
                        OutlinedTextField(
                            value = values[field.key] ?: field.value,
                            onValueChange = { values[field.key] = it },
                            label = { Text(field.key) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Column(Modifier.weight(1f)) {
                            Text(field.key, color = Muted, style = MaterialTheme.typography.labelMedium)
                            Text(field.value, color = TextMain, style = TechnicalLabel, softWrap = true)
                        }
                    }
                    IconButton(onClick = {
                        val text = if (supportsEditing) values[field.key] ?: field.value else field.value
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy ${field.key}", tint = AccentSoft)
                    }
                }
                if (index != group.lastIndex) HorizontalDivider(color = Muted.copy(alpha = 0.18f))
            }
        }
    }

    // Supported tags absent from the original file can be added without
    // inventing an editor for unsupported EXIF, XMP or C2PA fields.
    if (editable && addableKeys.isNotEmpty()) {
        var expanded by rememberSaveable(kind, "add-editable") { mutableStateOf(false) }
        AuroraGlassCard {
            AuroraTextButton(onClick = { expanded = !expanded }) {
                Text("Add editable fields (${addableKeys.size}) · " + if (expanded) "Show less" else "Show more")
            }
            if (expanded) addableKeys.forEach { label ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = values[label].orEmpty(),
                        onValueChange = { values[label] = it },
                        label = { Text(label) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(values[label].orEmpty())) }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy $label", tint = AccentSoft)
                    }
                }
            }
        }
    }
}

/** Compact, read-only metadata inspector heading; the complete detected fields remain in MetadataGroups. */
@Composable
internal fun MetadataInspectorHeader(uri: Uri, name: String, mime: String, kind: MetadataEngine.Kind, fields: List<MetaField>) {
    val preview = rememberPreview(uri, family(name, mime), mime)
    AuroraGlassCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, color = TextMain, style = MaterialTheme.typography.titleMedium,
                    maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("${metadataExtensionOrType(name, mime)} · ${fields.size} embedded metadata field(s)",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                if (fields.any { it.name.contains("GPS", ignoreCase = true) || it.name.contains("location", ignoreCase = true) }) {
                    Text("Contains location data", color = Color(0xFFFFB454), style = MaterialTheme.typography.labelLarge)
                }
                Text(
                    if (kind == MetadataEngine.Kind.UNSUPPORTED || kind == MetadataEngine.Kind.OTHER_MEDIA)
                        "Metadata inspection only · Cleaning unavailable for this format"
                    else "Metadata detected on this device · Only supported fields can be removed",
                    color = Clean, style = MaterialTheme.typography.bodySmall
                )
            }
            preview?.bitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = "File preview",
                    modifier = Modifier.size(width = 120.dp, height = 160.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.25f)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                )
            }
        }
        preview?.text?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun metadataExtensionOrType(name: String, mime: String): String =
    name.substringAfterLast('.', "").takeIf { it.isNotBlank() }?.uppercase(java.util.Locale.ROOT)
        ?: mime.ifBlank { "Unknown format" }

/** Premium page heading: gradient icon tile, white lead word, theme-gradient last word, glowing swoosh. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MetadataInspectorTitle(text: String, icon: ImageVector, done: Boolean = false) {
    val from = AccentSoft
    val to = Accent
    val lead = text.substringBefore(' ')
    val rest = text.substringAfter(' ', "")
    val face = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold,
        fontStyle = FontStyle.Italic, fontSize = 32.sp, lineHeight = 38.sp)
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(52.dp)) {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(to, from)))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(26.dp))
                }
                if (done) Box(Modifier.align(Alignment.BottomEnd).offset(6.dp, 6.dp).size(22.dp)
                    .clip(CircleShape).background(Clean).border(1.5.dp, Bg, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (rest.isEmpty()) "" else lead, style = face, color = TextMain)
                Text(if (rest.isEmpty()) lead else rest,
                    style = face.merge(TextStyle(
                        brush = Brush.horizontalGradient(listOf(from, to)),
                        shadow = Shadow(color = from.copy(alpha = 0.6f), offset = Offset(0f, 4f), blurRadius = 22f))))
            }
        }
        Canvas(Modifier.fillMaxWidth().height(34.dp).padding(top = 6.dp)) {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                moveTo(0f, h * 0.82f)
                lineTo(w * 0.58f, h * 0.82f)
                cubicTo(w * 0.8f, h * 0.82f, w * 0.9f, h * 0.5f, w * 0.96f, h * 0.14f)
            }
            val line = Brush.horizontalGradient(listOf(from, to, to.copy(alpha = 0.0f)), 0f, w)
            drawPath(path, line, alpha = 0.28f, style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round))
            drawPath(path, line, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            val c = Offset(w * 0.96f, h * 0.14f)
            val r = 7.dp.toPx()
            val star = Path().apply {
                moveTo(c.x, c.y - r); quadraticBezierTo(c.x, c.y, c.x + r, c.y)
                quadraticBezierTo(c.x, c.y, c.x, c.y + r); quadraticBezierTo(c.x, c.y, c.x - r, c.y)
                quadraticBezierTo(c.x, c.y, c.x, c.y - r); close()
            }
            drawPath(star, Color.White.copy(alpha = 0.95f))
        }
    }
}

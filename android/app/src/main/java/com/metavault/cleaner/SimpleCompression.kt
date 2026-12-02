@file:OptIn(ExperimentalLayoutApi::class)

package com.metavault.cleaner

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PhotoSizeSelectSmall
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------------------------
// Simple Mode: three beginner tasks that are translated into the existing TransformPlan, so the
// same processing, review and save code is used as in Advanced mode.
// ---------------------------------------------------------------------------------------------

internal enum class SimpleTask(val label: String, val detail: String) {
    COMPRESS("Compress Photo", "Make the file smaller. The picture size stays the same."),
    RESIZE("Resize Photo", "Make the picture smaller. It keeps its proportions."),
    CONVERT("Convert Format", "Save the photo as another file type, such as JPG or WEBP."),
}

internal enum class SimplePreset(
    val label: String,
    val short: String,
    val quality: Int,
    val detail: String,
) {
    HIGH("High Quality", "Best look", 94, "Looks almost identical to the original. Saves a little space."),
    BALANCED("Balanced", "Everyday", 82, "A good picture and a clearly smaller file."),
    SMALL("Small Size", "Smallest", 58, "The smallest file. Very fine detail may look softer."),
}

internal enum class SizeUnit(val label: String, val bytes: Long) {
    KB("KB", 1024L),
    MB("MB", 1_048_576L),
}

internal data class SimpleSettings(
    val task: SimpleTask = SimpleTask.COMPRESS,
    val preset: SimplePreset = SimplePreset.BALANCED,
    /** Percentage used by the Resize presets (75, 50 or 25). */
    val scale: Int = 50,
    val byWidth: Boolean = false,
    val width: String = "1080",
    val convertTo: Output = Output.JPG,
    val target: String = "",
    val unit: SizeUnit = SizeUnit.KB,
    val shrinkToFit: Boolean = true,
)

internal val SimpleSettingsSaver =
    listSaver<SimpleSettings, String>(
        save = {
            listOf(
                it.task.name,
                it.preset.name,
                it.scale.toString(),
                it.byWidth.toString(),
                it.width,
                it.convertTo.name,
                it.target,
                it.unit.name,
                it.shrinkToFit.toString(),
            )
        },
        restore = {
            SimpleSettings(
                SimpleTask.valueOf(it[0]),
                SimplePreset.valueOf(it[1]),
                it[2].toInt(),
                it[3].toBoolean(),
                it[4],
                Output.valueOf(it[5]),
                it[6],
                SizeUnit.valueOf(it[7]),
                it[8].toBoolean(),
            )
        },
    )

/** Parses "500", "1.5" or "1,5" in the chosen unit. Returns null when blank or out of range. */
internal fun simpleTargetBytes(text: String, unit: SizeUnit): Long? =
    text
        .trim()
        .replace(',', '.')
        .toDoubleOrNull()
        ?.times(unit.bytes)
        ?.takeIf { it.isFinite() && it >= 1 && it <= TRANSFORM_LIMIT }
        ?.toLong()

/** Compress and Resize keep the photo's own format. Mixed or unusual formats fall back to JPG. */
internal fun simpleKeepFormat(extensions: List<String>): Output {
    val formats =
        extensions
            .map {
                when (it.lowercase(java.util.Locale.ROOT)) {
                    "png" -> Output.PNG
                    "webp" -> Output.WEBP
                    else -> Output.JPG
                }
            }
            .distinct()
    return formats.singleOrNull() ?: Output.JPG
}

internal fun simpleValid(s: SimpleSettings): Boolean {
    if (s.task == SimpleTask.RESIZE && s.byWidth && s.width.trim().toIntOrNull() !in 1..8192)
        return false
    if (s.task != SimpleTask.RESIZE && s.target.isNotBlank() && simpleTargetBytes(s.target, s.unit) == null)
        return false
    return true
}

internal fun simplePlan(s: SimpleSettings, extensions: List<String>): TransformPlan {
    val resizing = s.task == SimpleTask.RESIZE
    val target = if (resizing) null else simpleTargetBytes(s.target, s.unit)
    val image = if (s.task == SimpleTask.CONVERT) s.convertTo else simpleKeepFormat(extensions)
    val byWidth = resizing && s.byWidth
    return TransformPlan(
        resize = if (byWidth) Resize.PIXELS else Resize.PERCENT,
        percent = if (resizing && !byWidth) s.scale else 100,
        width = if (byWidth) s.width.trim().toIntOrNull() ?: 1080 else 1080,
        lockRatio = true,
        quality = s.preset.quality,
        target = target,
        image = image,
        fitImageTarget = s.shrinkToFit && target != null && image != Output.PDF,
    )
}

internal fun simpleFormatHelp(format: Output): String =
    when (format) {
        Output.JPG,
        Output.JPEG ->
            "Best for photos. Small files that open almost everywhere. Transparent areas become white."
        Output.PNG -> "Sharp and lossless, and it keeps transparency. Files are larger."
        Output.WEBP -> "Small files with good quality. Works in modern apps and browsers."
        Output.HEIC,
        Output.AVIF -> "Very small files. Some apps and devices cannot open this format."
        else -> ""
    }

internal data class SimpleEstimateSummary(
    val headline: String,
    val detail: String?,
    val warning: Boolean,
)

/**
 * Turns a sample-based size estimate into plain words. When a target is set and the estimate is
 * above it, the screen reports the target as the aim, because processing lowers quality (and size,
 * if allowed) until it fits.
 */
internal fun simpleEstimateSummary(
    original: Long?,
    estimate: Long?,
    target: Long?,
): SimpleEstimateSummary? {
    if (estimate == null && target == null) return null
    val aiming = target != null && (estimate == null || estimate > target)
    val shown = if (aiming) target!! else estimate!!
    val headline = (if (aiming) "Aiming for under " else "About ") + sizeText(shown)
    if (original == null || original <= 0)
        return SimpleEstimateSummary(headline, null, false)
    val saved = original - shown
    val percent = saved * 100.0 / original
    return when {
        percent >= 1.0 ->
            SimpleEstimateSummary(
                headline,
                "Saves about ${percent.roundToInt()}% (${sizeText(saved)})" +
                    if (aiming) " if the target is reached" else "",
                false,
            )
        percent <= -1.0 ->
            SimpleEstimateSummary(
                headline,
                "May be about ${(-percent).roundToInt()}% larger than the original. " +
                    "Try Small Size or Convert Format.",
                true,
            )
        else -> SimpleEstimateSummary(headline, "About the same size as the original.", false)
    }
}

/** Compresses a small preview with the planned settings and scales by pixel count. */
internal fun estimateImageBytes(sample: Bitmap, width: Int, height: Int, plan: TransformPlan): Long? {
    if (width <= 0 || height <= 0 || sample.width <= 0 || sample.height <= 0) return null
    val (w, h) = plan.dimensions(width, height)
    val out = ByteArrayOutputStream()
    if (!sample.compress(bitmapEncoder(plan.image, plan.quality), plan.quality, out)) return null
    return (out.size().toDouble() * w * h / (sample.width.toDouble() * sample.height))
        .toLong()
        .takeIf { it > 0 }
}

// ---------------------------------------------------------------------------------------------
// UI
// ---------------------------------------------------------------------------------------------

@Composable
internal fun SimpleModeToggle(simple: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().auroraGlass(AuroraLayout.pill).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(true to "Simple", false to "Advanced").forEach { (value, label) ->
            val selected = simple == value
            Box(
                Modifier.weight(1f)
                    .heightIn(min = AuroraLayout.touchTarget)
                    .clip(AuroraLayout.pill)
                    .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton) { onChange(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (selected) TextMain else Muted,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun SimpleChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon =
            if (selected) {
                { Icon(Icons.Default.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
            } else null,
    )
}

@Composable
private fun TaskChoiceCard(
    selected: Boolean,
    icon: ImageVector,
    title: String,
    detail: String,
    onClick: () -> Unit,
) {
    val shape = AuroraLayout.cardShape
    Row(
        Modifier.fillMaxWidth()
            .auroraGlass(shape)
            .then(if (selected) Modifier.border(2.dp, AccentSoft, shape) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(AuroraLayout.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AuroraLayout.padding),
    ) {
        AuroraIconContainer(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun PresetOption(
    preset: SimplePreset,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = AuroraLayout.buttonShape
    Column(
        modifier
            .heightIn(min = 72.dp)
            .auroraGlass(shape)
            .then(if (selected) Modifier.border(2.dp, AccentSoft, shape) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (selected) Icon(Icons.Default.Check, null, tint = AccentSoft, modifier = Modifier.size(16.dp))
        Text(
            preset.label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
        Text(
            preset.short,
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun InfoPair(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SimpleSourceCard(
    sources: List<ToolSource>,
    index: Int,
    onIndex: (Int) -> Unit,
    plan: TransformPlan?,
    valid: Boolean,
    errors: Map<Uri, String>,
    onChoose: () -> Unit,
    onAdvanced: () -> Unit,
) {
    AuroraGlassCard {
        val photosOnly = sources.isNotEmpty() && sources.all { it.family == FileFamily.IMAGE }
        if (sources.isEmpty()) {
            Text("Choose a photo", style = MaterialTheme.typography.titleMedium)
            Text(
                "Pick one or more photos to compress, resize or convert. Your originals are never changed.",
                color = Muted,
            )
            AuroraGlassButton("Choose photo", Icons.Default.AddPhotoAlternate, onChoose)
        } else if (!photosOnly) {
            Text("Simple Mode is for photos", style = MaterialTheme.typography.titleMedium)
            Text(
                "Your selection includes audio, video or documents. Choose photos, or switch to Advanced for other file types.",
                color = Muted,
            )
            AuroraGlassButton("Switch to Advanced", Icons.Default.AspectRatio, onAdvanced)
            AuroraOutlinedButton(onClick = onChoose) { Text("Choose different files") }
        } else {
            val source = sources[index.coerceIn(sources.indices)]
            val data = rememberPreview(source.uri, FileFamily.IMAGE, source.mime, 640)
            if (sources.size > 1) {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    AuroraOutlinedButton(onClick = { expanded = true }) {
                        Text("Photo ${index.coerceIn(sources.indices) + 1} of ${sources.size} ▾")
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        sources.forEachIndexed { i, file ->
                            DropdownMenuItem(
                                text = { Text(file.name) },
                                onClick = {
                                    onIndex(i)
                                    expanded = false
                                },
                            )
                        }
                    }
                }
                Text(
                    "These settings apply to all ${sources.size} photos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            val bitmap = data?.bitmap
            if (bitmap != null)
                Image(
                    bitmap.asImageBitmap(),
                    "Selected photo preview",
                    Modifier.fillMaxWidth().height(220.dp).clip(AuroraLayout.buttonShape),
                    contentScale = ContentScale.Fit,
                )
            else
                Text(
                    if (data == null) "Loading preview…" else "Preview unavailable",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            Text(
                source.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(AuroraLayout.gap)) {
                InfoPair("Original size", source.size?.let(::sizeText) ?: "Unknown", Modifier.weight(1f))
                InfoPair(
                    "Dimensions",
                    data?.text?.takeIf { it.contains("px") } ?: "Unknown",
                    Modifier.weight(1.2f),
                )
                InfoPair(
                    "Format",
                    source.ext.uppercase().ifBlank { source.mime.ifBlank { "Unknown" } },
                    Modifier.weight(0.8f),
                )
            }
            if (valid && plan != null && data != null && data.width > 0 && data.height > 0) {
                val dims = runCatching { plan.dimensions(data.width, data.height) }.getOrNull()
                if (dims != null)
                    Text(
                        (if (plan.fitImageTarget) "Up to " else "") +
                            "After · ${dims.first} × ${dims.second} px · ${plan.image.ext.uppercase()}",
                        color = AccentSoft,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                else Text("Choose smaller dimensions for this photo.", color = Warn)
            }
            errors[source.uri]?.let { Text(it, color = Warn) }
            AuroraOutlinedButton(onClick = onChoose) { Text("Choose different photos") }
        }
    }
}

@Composable
private fun SimpleNumberField(
    label: String,
    value: String,
    decimal: Boolean,
    isError: Boolean,
    supporting: String?,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        { text -> change(text.filter { it.isDigit() || (decimal && (it == '.' || it == ',')) }.take(9)) },
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = supporting?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions =
            KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
    )
}

@Composable
private fun SimpleDetailCard(
    s: SimpleSettings,
    onChange: (SimpleSettings) -> Unit,
    keep: Output,
    optional: Set<Output>,
) {
    AuroraGlassCard {
        when (s.task) {
            SimpleTask.COMPRESS -> {
                Text("Compress Photo", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Keeps the same picture size and saves it as ${keep.ext.uppercase()}.",
                    color = Muted,
                )
                if (keep == Output.PNG && s.target.isBlank())
                    Text(
                        "PNG photos are lossless, so Compress may not save much. For a much smaller file, choose Convert Format and pick JPG or WEBP.",
                        color = Warn,
                        style = MaterialTheme.typography.bodySmall,
                    )
            }
            SimpleTask.RESIZE -> {
                Text("New size", style = MaterialTheme.typography.titleMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(75, 50, 25).forEach { percent ->
                        SimpleChip("$percent%", !s.byWidth && s.scale == percent) {
                            onChange(s.copy(byWidth = false, scale = percent))
                        }
                    }
                    SimpleChip("Exact width", s.byWidth) { onChange(s.copy(byWidth = true)) }
                }
                if (s.byWidth)
                    SimpleNumberField(
                        "Width (px)",
                        s.width,
                        decimal = false,
                        isError = s.width.trim().toIntOrNull() !in 1..8192,
                        supporting = "1 to 8192. The height follows automatically.",
                    ) {
                        onChange(s.copy(width = it))
                    }
                else Text("Percent of the original width and height.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            SimpleTask.CONVERT -> {
                Text("Convert to", style = MaterialTheme.typography.titleMedium)
                val formats =
                    listOf(Output.JPG, Output.PNG, Output.WEBP) +
                        optional.toList().sortedBy { it.ordinal }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    formats.forEach { format ->
                        SimpleChip(format.name, s.convertTo == format) {
                            onChange(s.copy(convertTo = format))
                        }
                    }
                }
                Text(simpleFormatHelp(s.convertTo), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SimpleQualityCard(s: SimpleSettings, onChange: (SimpleSettings) -> Unit, outputIsPng: Boolean) {
    AuroraGlassCard {
        Text("Quality", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SimplePreset.entries.forEach { preset ->
                PresetOption(preset, s.preset == preset, Modifier.weight(1f)) {
                    onChange(s.copy(preset = preset))
                }
            }
        }
        Text(s.preset.detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        if (outputIsPng)
            Text(
                "PNG keeps every pixel, so quality presets do not change PNG files.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
    }
}

@Composable
private fun SimpleTargetCard(s: SimpleSettings, onChange: (SimpleSettings) -> Unit) {
    val bytes = simpleTargetBytes(s.target, s.unit)
    val invalid = s.target.isNotBlank() && bytes == null
    AuroraGlassCard {
        Text("Target size (optional)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Need a specific file size, such as under 500 KB? Enter it here and MetaVault aims for it.",
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        SimpleNumberField(
            "Maximum size",
            s.target,
            decimal = true,
            isError = invalid,
            supporting = if (invalid) "Enter a size between 1 byte and 512 MB." else null,
        ) {
            onChange(s.copy(target = it))
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SizeUnit.entries.forEach { unit ->
                SimpleChip(unit.label, s.unit == unit) { onChange(s.copy(unit = unit)) }
            }
            listOf(100 to SizeUnit.KB, 500 to SizeUnit.KB, 1 to SizeUnit.MB).forEach { (amount, unit) ->
                SimpleChip("$amount ${unit.label}", s.target == amount.toString() && s.unit == unit) {
                    onChange(s.copy(target = amount.toString(), unit = unit))
                }
            }
        }
        if (bytes != null)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(s.shrinkToFit, { onChange(s.copy(shrinkToFit = it)) })
                Text(
                    "Make the picture smaller if needed to reach this size",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
    }
}

@Composable
private fun SimpleEstimateCard(source: ToolSource, plan: TransformPlan, valid: Boolean) {
    val uri = source.seed?.let(Uri::fromFile) ?: source.uri
    val sample = rememberPreview(uri, FileFamily.IMAGE, source.mime)
    var bytes by remember(source, plan) { mutableStateOf<Long?>(null) }
    LaunchedEffect(sample, plan, valid) {
        bytes = null
        val preview = sample
        val bitmap = preview?.bitmap
        if (valid && preview != null && bitmap != null) {
            delay(300)
            bytes =
                withContext(Dispatchers.IO) {
                    runCatching { estimateImageBytes(bitmap, preview.width, preview.height, plan) }
                        .getOrNull()
                }
        }
    }
    val summary = if (valid) simpleEstimateSummary(source.size, bytes, plan.target) else null
    AuroraGlassCard {
        Text("Estimated result", style = MaterialTheme.typography.titleMedium)
        if (summary != null) {
            Text(summary.headline, style = MaterialTheme.typography.titleLarge)
            summary.detail?.let {
                Text(it, color = if (summary.warning) Warn else Clean)
            }
        } else
            Text(
                when {
                    !valid -> "Fix the highlighted setting to see an estimate."
                    sample == null -> "Preparing a small sample…"
                    else -> "An estimate is not available for this format. The exact size is measured before you save."
                },
                color = Muted,
            )
        Text(
            "Estimates come from a small sample of your photo. The exact size is measured before you save.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
}

/** Adds every Simple Mode card to the screen's list. */
internal fun LazyListScope.simpleModeItems(
    sources: List<ToolSource>,
    index: Int,
    onIndex: (Int) -> Unit,
    settings: SimpleSettings,
    onSettings: (SimpleSettings) -> Unit,
    optional: Set<Output>,
    errors: Map<Uri, String>,
    onChoose: () -> Unit,
    onAdvanced: () -> Unit,
) {
    val photosOnly = sources.isNotEmpty() && sources.all { it.family == FileFamily.IMAGE }
    val extensions = sources.map { it.ext }
    val valid = simpleValid(settings)
    val plan = if (photosOnly) simplePlan(settings, extensions) else null
    item(key = "simple-source") {
        SimpleSourceCard(sources, index, onIndex, plan, valid, errors, onChoose, onAdvanced)
    }
    if (!photosOnly || plan == null) return
    item(key = "simple-task") {
        Column(verticalArrangement = Arrangement.spacedBy(AuroraLayout.gap)) {
            Text("What would you like to do?", style = MaterialTheme.typography.titleMedium)
            SimpleTask.entries.forEach { task ->
                TaskChoiceCard(
                    selected = settings.task == task,
                    icon =
                        when (task) {
                            SimpleTask.COMPRESS -> Icons.Default.PhotoSizeSelectSmall
                            SimpleTask.RESIZE -> Icons.Default.AspectRatio
                            SimpleTask.CONVERT -> Icons.Default.SwapHoriz
                        },
                    title = task.label,
                    detail = task.detail,
                ) {
                    onSettings(settings.copy(task = task))
                }
            }
        }
    }
    item(key = "simple-detail") {
        SimpleDetailCard(settings, onSettings, simpleKeepFormat(extensions), optional)
    }
    item(key = "simple-quality") {
        SimpleQualityCard(settings, onSettings, plan.image == Output.PNG)
    }
    if (settings.task != SimpleTask.RESIZE)
        item(key = "simple-target") { SimpleTargetCard(settings, onSettings) }
    item(key = "simple-estimate") {
        SimpleEstimateCard(sources[index.coerceIn(sources.indices)], plan, valid)
    }
}

package com.metavault.cleaner

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun ToolChoice(
    label: String,
    choices: List<String>,
    selected: String,
    onChange: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AuroraOutlinedButton(onClick = { expanded = true }) { Text("$label · $selected ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { value ->
                DropdownMenuItem(
                    text = { Text(value) },
                    onClick = {
                        expanded = false
                        onChange(value)
                    },
                )
            }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    change: (String) -> Unit,
    decimal: Boolean = false,
) {
    OutlinedTextField(
        value,
        change,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions =
            KeyboardOptions(
                keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number
            ),
    )
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    AuroraGlassCard {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
internal fun FileToolsDialog(model: FileToolsSession) {
    val writeConsentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            model.completeWriteConsent(result.resultCode == Activity.RESULT_OK)
        }
    LaunchedEffect(model.writeConsentRequest) {
        val sender = model.writeConsentRequest ?: return@LaunchedEffect
        runCatching { writeConsentLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .onFailure { model.completeWriteConsent(false) }
    }
    if (!model.visible) return
    val files = rememberLauncherForActivityResult(LocalFiles) { model.select(it) }
    val folder = rememberLauncherForActivityResult(LocalFolder) { if (it != null) model.save(it) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Overwrite originals?") },
            text = {
                Text(
                    "Replace the remaining originals with the reviewed files. MetaVault creates verified backups first. You can restore them in History."
                )
            },
            confirmButton = {
                AuroraTextButton(
                    onClick = {
                        confirm = false
                        model.save(null)
                    }
                ) {
                    Text("Overwrite", color = Warn)
                }
            },
            dismissButton = { AuroraTextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )

    // Simple Mode is the default. Advanced keeps every existing control unchanged.
    var simple by rememberSaveable { mutableStateOf(!model.converterOnly) }
    var simpleSettings by
        rememberSaveable(stateSaver = SimpleSettingsSaver) { mutableStateOf(SimpleSettings()) }
    var autoSave by rememberSaveable { mutableStateOf(false) }
    var resize by rememberSaveable { mutableStateOf(Resize.PERCENT) }
    var fitImages by rememberSaveable { mutableStateOf(false) }
    var percent by rememberSaveable { mutableStateOf("100") }
    var width by rememberSaveable { mutableStateOf("1280") }
    var height by rememberSaveable { mutableStateOf("720") }
    var lock by rememberSaveable { mutableStateOf(true) }
    var resolution by rememberSaveable { mutableIntStateOf(720) }
    var mode by rememberSaveable { mutableStateOf("Medium") }
    var quality by rememberSaveable { mutableIntStateOf(82) }
    var target by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf("KB") }
    var image by rememberSaveable { mutableStateOf(Output.JPG) }
    var audio by rememberSaveable { mutableStateOf(Output.M4A) }
    var video by rememberSaveable { mutableStateOf(Output.MP4) }
    var pdf by rememberSaveable { mutableStateOf(Output.PDF) }
    var compressPhotos by rememberSaveable { mutableStateOf(false) }
    var metadata by rememberSaveable { mutableStateOf(false) }
    val optional by
        produceState<Set<Output>>(emptySet()) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching { optionalImageEncoders() }.getOrDefault(emptySet())
                }
        }
    val targetValue =
        target
            .trim()
            .toDoubleOrNull()
            ?.times(if (unit == "KB") 1024 else 1048576)
            ?.takeIf { it.isFinite() && it >= 1 && it <= TRANSFORM_LIMIT }
            ?.toLong()
    val groups = model.sources.map { it.family }.toSet()
    val audioLosslessOnly = groups == setOf(FileFamily.AUDIO) && audio == Output.FLAC
    val visual = groups.any { it == FileFamily.IMAGE || it == FileFamily.VIDEO } && !metadata
    val valid =
        (!visual ||
            when (resize) {
                Resize.HEIGHT -> height.toIntOrNull() in 1..8192
                Resize.PERCENT -> percent.toIntOrNull() in 1..400
                Resize.PIXELS ->
                    width.toIntOrNull() in 1..8192 && (lock || height.toIntOrNull() in 1..8192)
                Resize.RESOLUTION -> true
            }) && (target.isBlank() || targetValue != null || metadata || audioLosslessOnly)
    val plan =
        TransformPlan(
            resize,
            percent.toIntOrNull() ?: 100,
            width.toIntOrNull() ?: 1280,
            height.toIntOrNull() ?: 720,
            lock,
            resolution,
            quality,
            if (metadata || audioLosslessOnly) null else targetValue,
            image,
            video,
            pdf,
            metadata,
            compressPhotos,
            audio = audio,
            fitImageTarget = fitImages && image != Output.PDF && targetValue != null && !metadata,
        )
    val remaining = model.results.filter { it.source.uri !in model.saved }
    val eligible = model.sources.any { it.supportsOperation(metadata) }
    // Simple Mode only handles photos; it builds the same TransformPlan that Advanced does.
    val photosOnly = model.sources.isNotEmpty() && model.sources.all { it.family == FileFamily.IMAGE }
    val simpleReady = photosOnly && simpleValid(simpleSettings)
    val simplePlanValue =
        if (photosOnly) simplePlan(simpleSettings, model.sources.map { it.ext }) else null
    // "Save Photo" processes the photo, then opens the folder chooser once the copy is ready.
    LaunchedEffect(autoSave, model.busy, model.reviewing) {
        if (autoSave && !model.busy) {
            autoSave = false
            if (model.reviewing && remaining.isNotEmpty()) folder.launch(null)
        }
    }
    val listState = rememberLazyListState()
    var previewIndex by rememberSaveable(model.sources) { mutableIntStateOf(0) }
    val source = model.sources.getOrNull(previewIndex)
    val selectedPreview =
        if (source != null && !model.reviewing && !model.busy)
            rememberPreview(source.uri, family(source.name, source.mime), source.mime)
        else null
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    LaunchedEffect(model.reviewing, model.sources) { listState.scrollToItem(0) }
    // A full-screen layer in the activity window, not a Dialog. A Dialog has its own window whose
    // system-bar
    // and keyboard insets are not reliable, which pushed the pinned action button off the bottom of
    // the screen.
    // Here the activity's edge-to-edge insets apply: the list scrolls and the button stays above
    // the navigation
    // bar, gesture area and keyboard.
    BackHandler { if (!model.busy) model.close() }
    Surface(
        color = Bg,
        contentColor = TextMain,
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} },
    ) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = AuroraLayout.contentMaxWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (scrolled && source?.family == FileFamily.IMAGE)
                        selectedPreview?.bitmap?.let {
                            Image(it.asImageBitmap(), "Selected image", Modifier.size(48.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                    Text(
                        if (model.reviewing) "Save options" else "Resize & Compress",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    AuroraTextButton(
                        onClick = { if (model.busy) model.visible = false else model.close() }
                    ) {
                        Text(if (model.busy) "Hide" else "Close")
                    }
                }
                if (model.message.isNotBlank())
                    Text(
                        model.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                if (model.busy) {
                    LinearProgressIndicator(
                        progress = { model.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AuroraTextButton(onClick = model::cancel) { Text("Cancel operation") }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    state = listState,
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!model.reviewing && !model.busy) {
                        item(key = "mode-toggle") { SimpleModeToggle(simple) { simple = it } }
                        if (simple) {
                            simpleModeItems(
                                sources = model.sources,
                                index = previewIndex,
                                onIndex = { previewIndex = it },
                                settings = simpleSettings,
                                onSettings = { simpleSettings = it },
                                optional = optional,
                                errors = model.errors,
                                onChoose = { files.launch(arrayOf("*/*")) },
                                onAdvanced = { simple = false },
                            )
                        } else {
                            item {
                                AuroraGlassCard {
                                    if (model.sources.isEmpty()) {
                                        Text(
                                            "Select a file",
                                            style = MaterialTheme.typography.titleMedium,
                                        )
                                        Text(
                                            "Choose images, videos or documents. You can select several at once.",
                                            color = Muted,
                                        )
                                    } else {
                                        SelectedFilePreview(
                                            model.sources,
                                            previewIndex,
                                            { previewIndex = it },
                                            selectedPreview,
                                            plan,
                                            valid,
                                            model.errors,
                                        )
                                    }
                                    AuroraOutlinedButton(
                                        onClick = { files.launch(arrayOf("*/*")) }
                                    ) {
                                        Text(
                                            if (model.sources.isEmpty()) "Choose file"
                                            else "Change selection"
                                        )
                                    }
                                }
                            }
                            if (model.sources.isNotEmpty()) {
                                if (!model.converterOnly) item {
                                    SettingsCard("Processing mode") {
                                        ToolChoice(
                                            "Operation",
                                            listOf("Resize or convert", "Remove metadata"),
                                            if (metadata) "Remove metadata" else "Resize or convert",
                                        ) {
                                            metadata = it == "Remove metadata"
                                        }
                                    }
                                }
                                if (visual)
                                    item {
                                        SettingsCard("Dimensions") {
                                            ToolChoice(
                                                "Resize",
                                                Resize.entries.map { it.label },
                                                resize.label,
                                            ) { v ->
                                                resize = Resize.entries.first { it.label == v }
                                            }
                                            when (resize) {
                                                Resize.PERCENT -> {
                                                    NumberField(
                                                        "Scale (%) · 1–400",
                                                        percent,
                                                        { percent = it },
                                                    )
                                                    Slider(
                                                        value =
                                                            (percent.toFloatOrNull() ?: 100f)
                                                                .coerceIn(1f, 400f),
                                                        onValueChange = {
                                                            percent = it.roundToInt().toString()
                                                        },
                                                        valueRange = 1f..400f,
                                                    )
                                                }
                                                Resize.HEIGHT ->
                                                    NumberField(
                                                        "Height (px)",
                                                        height,
                                                        { height = it },
                                                    )
                                                Resize.PIXELS -> {
                                                    NumberField("Width (px)", width, { width = it })
                                                    Row {
                                                        Checkbox(lock, { lock = it })
                                                        Text("Keep aspect ratio")
                                                    }
                                                    if (!lock)
                                                        NumberField(
                                                            "Height (px)",
                                                            height,
                                                            { height = it },
                                                        )
                                                }
                                                Resize.RESOLUTION ->
                                                    ToolChoice(
                                                        "Short edge",
                                                        listOf("480p", "720p", "1080p", "4K (2160p)"),
                                                        if (resolution == 2160) "4K (2160p)"
                                                        else "${resolution}p",
                                                    ) {
                                                        resolution =
                                                            it.removeSuffix("p").toIntOrNull()
                                                                ?: 2160
                                                    }
                                            }
                                        }
                                    }
                                if (!metadata && !audioLosslessOnly && groups.any { it != FileFamily.OTHER })
                                    item {
                                        SettingsCard("Compression") {
                                            if (
                                                FileFamily.VIDEO in groups || (FileFamily.AUDIO in groups && audio == Output.M4A) ||
                                                    (FileFamily.IMAGE in groups &&
                                                        image !in listOf(Output.PNG, Output.PDF)) ||
                                                    (!metadata &&
                                                        FileFamily.PDF in groups &&
                                                        pdf == Output.PDF &&
                                                        compressPhotos)
                                            ) {
                                                ToolChoice(
                                                    "Compression",
                                                    listOf("Low", "Medium", "High", "Custom"),
                                                    mode,
                                                ) {
                                                    mode = it
                                                    quality =
                                                        when (it) {
                                                            "Low" -> 94
                                                            "Medium" -> 82
                                                            "High" -> 58
                                                            else -> quality
                                                        }
                                                }
                                                Text("Quality · $quality")
                                                Slider(
                                                    quality.toFloat(),
                                                    {
                                                        mode = "Custom"
                                                        quality = it.roundToInt()
                                                    },
                                                    valueRange = 35f..100f,
                                                )
                                            }
                                            NumberField(
                                                "Target size per file (optional)",
                                                target,
                                                { target = it },
                                                true,
                                            )
                                            ToolChoice(
                                                "Target preset",
                                                listOf(
                                                    "Custom",
                                                    "50 KB",
                                                    "100 KB",
                                                    "500 KB",
                                                    "1 MB",
                                                    "10 MB",
                                                ),
                                                if (
                                                    "$target $unit" in
                                                        listOf(
                                                            "50 KB",
                                                            "100 KB",
                                                            "500 KB",
                                                            "1 MB",
                                                            "10 MB",
                                                        )
                                                )
                                                    "$target $unit"
                                                else "Custom",
                                            ) { choice ->
                                                if (choice == "Custom") target = ""
                                                else {
                                                    target = choice.substringBefore(' ')
                                                    unit = choice.substringAfter(' ')
                                                }
                                            }
                                            ToolChoice("Unit", listOf("KB", "MB"), unit) {
                                                unit = it
                                            }
                                            if (FileFamily.IMAGE in groups && image == Output.PNG)
                                                Text(
                                                    "PNG preserves pixel values at the chosen dimensions.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            if (
                                                targetValue != null &&
                                                    FileFamily.IMAGE in groups &&
                                                    image != Output.PDF
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Checkbox(fitImages, { fitImages = it })
                                                    Text(
                                                        "Allow smaller image dimensions to meet target"
                                                    )
                                                }
                                            }
                                            if (target.isNotBlank() && targetValue == null)
                                                Text(
                                                    "Enter a positive size up to 512 MB.",
                                                    color = Warn,
                                                )
                                            if (model.sources.size == 1 && valid)
                                                FileSizeEstimate(model.sources.first(), plan)
                                        }
                                    }
                                if (!metadata && groups.any { it != FileFamily.OTHER })
                                    item {
                                        SettingsCard("Output settings") {
                                            if (!metadata && FileFamily.IMAGE in groups) {
                                                val formats =
                                                    listOf(
                                                        Output.JPG,
                                                        Output.JPEG,
                                                        Output.PNG,
                                                        Output.WEBP,
                                                    ) + optional + Output.PDF
                                                ToolChoice(
                                                    "Image output",
                                                    formats.map { it.name },
                                                    image.name,
                                                ) {
                                                    image = Output.valueOf(it)
                                                }
                                                Text(
                                                    "Still images only. JPEG, HEIC, AVIF and PDF flatten transparency on white. HEIC and AVIF require a compatible device encoder.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                            if (!metadata && FileFamily.AUDIO in groups) {
                                                ToolChoice("Audio output", listOf("M4A", "FLAC"), audio.name) { audio = Output.valueOf(it) }
                                                Text(if (audio == Output.M4A) "AAC bitrate follows quality and the optional size target."
                                                    else "FLAC uses lossless encoding. Size depends on the signal and may increase.",
                                                    style = MaterialTheme.typography.bodySmall)
                                                Text("Exports one audio track. Artwork, chapters and tags are omitted.", color = Muted)
                                            }
                                            if (!metadata && FileFamily.VIDEO in groups) {
                                                ToolChoice(
                                                    "Video output",
                                                    listOf("MP4", "WEBM", "MKV"),
                                                    video.name,
                                                ) {
                                                    video = Output.valueOf(it)
                                                }
                                                Text(
                                                    "Exports the first video and audio tracks in SDR. Subtitles and additional tracks are omitted.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                            if (!metadata && FileFamily.PDF in groups)
                                                ToolChoice(
                                                    "PDF output",
                                                    listOf("PDF", "TXT"),
                                                    pdf.name,
                                                ) {
                                                    pdf = Output.valueOf(it)
                                                }
                                            if (
                                                !metadata &&
                                                    FileFamily.PDF in groups &&
                                                    pdf == Output.PDF
                                            ) {
                                                Row(
                                                    verticalAlignment =
                                                        androidx.compose.ui.Alignment.CenterVertically
                                                ) {
                                                    Checkbox(
                                                        compressPhotos,
                                                        { compressPhotos = it },
                                                    )
                                                    Text("Allow recompressing embedded JPEG photos")
                                                }
                                            }
                                            if (!metadata && FileFamily.OFFICE in groups)
                                                Text(
                                                    "Office documents use lossless package compression and keep their format.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                        }
                                    }
                            }
                        }
                    }
                    if (model.reviewing) {
                        items(model.results, key = { it.source.uri.toString() }) { result ->
                            var preview by
                                remember(result) { mutableStateOf(model.results.size == 1) }
                            AuroraGlassCard {
                                Text(
                                    result.source.name,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(comparison(result.originalBytes, result.file.length()))
                                Text(
                                    result.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted,
                                )
                                if (result.target != null && result.file.length() > result.target)
                                    Text(
                                        "Above target. A smaller result needs lower quality, smaller dimensions or another format.",
                                        color = Warn,
                                    )
                                AuroraTextButton(onClick = { preview = !preview }) {
                                    Text(if (preview) "Hide comparison" else "Preview comparison")
                                }
                                if (preview) ToolComparison(result)
                                val done = model.saved[result.source.uri]
                                if (done != null) Text("Saved · $done", color = Clean)
                                else
                                    ExportNameField(
                                        model.names[result.source.uri].orEmpty(),
                                        { model.names[result.source.uri] = it },
                                        result.ext,
                                        "Output name",
                                        !model.busy,
                                    )
                            }
                        }
                        items(model.errors.entries.toList()) { (uri, error) ->
                            Text(
                                "${model.sources.find { it.uri==uri }?.name}: $error",
                                color = Warn,
                            )
                        }
                        if (!model.busy)
                            item {
                                AuroraGlassCard {
                                    if (remaining.isNotEmpty()) {
                                        val namesValid =
                                            remaining.all {
                                                validStem(model.names[it.source.uri].orEmpty())
                                            }
                                        if (simple)
                                            AuroraGlassButton(
                                                if (remaining.size > 1) "Save ${remaining.size} Photos"
                                                else "Save Photo",
                                                Icons.Default.Save,
                                                { folder.launch(null) },
                                                enabled = namesValid,
                                            )
                                        else
                                            AuroraOutlinedButton(
                                                onClick = { folder.launch(null) },
                                                enabled = namesValid,
                                            ) {
                                                Text("Save as new in folder (${remaining.size})")
                                            }
                                        Text(
                                            if (simple)
                                                "Your original photo is not changed. MetaVault saves a new copy in the folder you choose."
                                            else
                                                "Original files are preserved. The folder provider assigns available names.",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                        if (!simple) {
                                            AuroraTextButton(
                                                onClick = { confirm = true },
                                                enabled = remaining.all { it.overwriteAllowed },
                                            ) {
                                                Text("Overwrite originals…", color = Warn)
                                            }
                                            if (remaining.any { !it.overwriteAllowed })
                                                Text(
                                                    "Replacement requires the same format and files within the backup limit.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                        }
                                    }
                                    AuroraTextButton(onClick = model::configure) {
                                        Text(
                                            if (simple) "Change settings"
                                            else "Change output format or settings"
                                        )
                                    }
                                }
                            }
                    }
                }
                if (!model.reviewing && !model.busy) {
                    HorizontalDivider()
                    if (simple)
                        AuroraGlassButton(
                            if (model.sources.size > 1) "Save ${model.sources.size} Photos"
                            else "Save Photo",
                            Icons.Default.Save,
                            {
                                simplePlanValue?.let {
                                    autoSave = true
                                    model.prepare(it)
                                }
                            },
                            enabled = simpleReady,
                        )
                    else
                        AuroraGlassButton(
                            if (metadata) "Remove metadata" else "Resize / Compress",
                            Icons.Default.AspectRatio,
                            { model.prepare(plan) },
                            enabled = valid && eligible,
                        )
                }
            }
        }
    }
}

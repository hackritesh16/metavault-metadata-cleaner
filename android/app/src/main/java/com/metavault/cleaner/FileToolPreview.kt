package com.metavault.cleaner

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

internal data class FileToolPreview(
    val text: String,
    val bitmap: Bitmap? = null,
    val width: Int = 0,
    val height: Int = 0,
)

internal fun readFileToolPreview(
    context: Context,
    uri: Uri,
    type: FileFamily,
    mime: String,
    imagePreviewEdge: Int = 384,
): FileToolPreview {
    val resolver = context.contentResolver
    return when {
        type == FileFamily.IMAGE -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > imagePreviewEdge) sample *= 2
            val image =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(
                        it,
                        null,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }
            val orientation =
                runCatching {
                        resolver.openFileDescriptor(uri, "r")?.use {
                            val exif = ExifInterface(it.fileDescriptor)
                            exif.rotationDegrees to exif.isFlipped
                        }
                    }
                    .getOrNull()
            val rotation = orientation?.first ?: 0
            val rotated = rotation % 180 != 0
            val w = if (rotated) bounds.outHeight else bounds.outWidth
            val h = if (rotated) bounds.outWidth else bounds.outHeight
            val thumbnail =
                if (image == null || (rotation == 0 && orientation?.second != true)) image
                else
                    Bitmap.createBitmap(
                        image,
                        0,
                        0,
                        image.width,
                        image.height,
                        Matrix().apply {
                            if (orientation?.second == true) postScale(-1f, 1f)
                            postRotate(rotation.toFloat())
                        },
                        true,
                    )
            FileToolPreview(
                if (w > 0 && h > 0) "$w × $h px" else "Dimensions unavailable",
                thumbnail,
                w,
                h,
            )
        }
        type == FileFamily.PDF -> {
            val fd = resolver.openFileDescriptor(uri, "r") ?: error("No PDF preview")
            fd.use {
                PdfRenderer(it).use { renderer ->
                    renderer.openPage(0).use { page ->
                        val scale = 256f / maxOf(page.width, page.height)
                        val bmp =
                            Bitmap.createBitmap(
                                (page.width * scale).toInt().coerceAtLeast(1),
                                (page.height * scale).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888,
                            )
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        FileToolPreview(
                            "Page 1 of ${renderer.pageCount} · ${page.width} × ${page.height} pt",
                            bmp,
                        )
                    }
                }
            }
        }
        type == FileFamily.VIDEO -> {
            val retriever = MediaMetadataRetriever()
            try {
                if (uri.scheme == "file") retriever.setDataSource(uri.path)
                else retriever.setDataSource(context, uri)
                val w =
                    retriever
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull() ?: 0
                val h =
                    retriever
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull() ?: 0
                val scale = 256f / maxOf(w, h, 1)
                val rotated =
                    (retriever
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                        ?.toIntOrNull() ?: 0) % 180 != 0
                val width = if (rotated) h else w
                val height = if (rotated) w else h
                FileToolPreview(
                    if (w > 0 && h > 0) "$width × $height px" else "Dimensions unavailable",
                    if (w <= 0 || h <= 0) null
                    else if (android.os.Build.VERSION.SDK_INT >= 27)
                        retriever.getScaledFrameAtTime(
                            0,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            (w * scale).toInt().coerceAtLeast(1),
                            (h * scale).toInt().coerceAtLeast(1),
                        )
                    else if (w.toLong() * h <= 1_000_000) retriever.getFrameAtTime(0) else null,
                    width,
                    height,
                )
            } finally {
                retriever.release()
            }
        }
        mime == "text/plain" ->
            FileToolPreview(
                resolver
                    .openInputStream(uri)
                    ?.bufferedReader()
                    ?.use {
                        val chars = CharArray(180)
                        val n = it.read(chars)
                        if (n > 0) String(chars, 0, n) else ""
                    }
                    .orEmpty()
            )
        type == FileFamily.AUDIO -> FileToolPreview("Audio track · audio has no pixel dimensions")
        type == FileFamily.OFFICE ->
            FileToolPreview(officeExcerpt(context, uri) ?: "Document preview unavailable")
        else -> FileToolPreview("Preview unavailable")
    }
}

// Read only a bounded prefix of the selected OOXML part, even for huge worksheets.
private fun officeExcerpt(context: Context, uri: Uri): String? =
    context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
        ZipFile("/proc/self/fd/${fd.fd}").use { zip ->
            val entry =
                listOf("word/document.xml", "ppt/slides/slide1.xml", "xl/workbook.xml")
                    .firstNotNullOfOrNull { zip.getEntry(it) } ?: return null
            val prefix = ByteArray(32 * 1024)
            val count =
                zip.getInputStream(entry).use { input ->
                    var read = 0
                    while (read < prefix.size) {
                        val n = input.read(prefix, read, prefix.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    read
                }
            val parser = android.util.Xml.newPullParser()
            parser.setInput(prefix.inputStream(0, count), null)
            val excerpt = StringBuilder()
            // The bounded prefix may end in the middle of a tag.
            try {
                while (excerpt.length < 160 && parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType != XmlPullParser.START_TAG) continue
                    val text =
                        when (parser.name) {
                            "sheet" -> parser.getAttributeValue(null, "name")
                            "t" -> parser.nextText()
                            else -> null
                        }
                    if (!text.isNullOrBlank()) {
                        if (excerpt.isNotEmpty()) excerpt.append(' ')
                        excerpt.append(text.take(160 - excerpt.length))
                    }
                }
            } catch (_: org.xmlpull.v1.XmlPullParserException) {}
            excerpt.toString().takeIf { it.isNotBlank() }
        }
    }

@Composable
internal fun rememberPreview(
    uri: Uri,
    type: FileFamily,
    mime: String,
    imagePreviewEdge: Int = 384,
): FileToolPreview? {
    val context = LocalContext.current
    var data by
        remember(uri, type, mime, imagePreviewEdge) { mutableStateOf<FileToolPreview?>(null) }
    LaunchedEffect(uri, type, mime, imagePreviewEdge) {
        data =
            withContext(Dispatchers.IO) {
                try {
                    readFileToolPreview(context, uri, type, mime, imagePreviewEdge)
                } catch (_: Exception) {
                    FileToolPreview("Preview unavailable")
                }
            }
    }
    return data
}

internal fun ToolSource.supportsOperation(metadata: Boolean): Boolean =
    if (metadata) BatchFormat.resolve(processingName, if (seedExt == null) mime else null) != null
    else family != FileFamily.OTHER

@Composable
internal fun SelectedFilePreview(
    sources: List<ToolSource>,
    index: Int,
    select: (Int) -> Unit,
    data: FileToolPreview?,
    plan: TransformPlan,
    valid: Boolean,
    errors: Map<Uri, String>,
) {
    val source = sources.getOrElse(index) { sources.first() }
    if (sources.size > 1) {
        var expanded by remember { mutableStateOf(false) }
        Box {
            AuroraOutlinedButton(onClick = { expanded = true }) {
                Text("File ${index + 1} of ${sources.size} ▾")
            }
            DropdownMenu(expanded, { expanded = false }) {
                sources.forEachIndexed { i, file ->
                    DropdownMenuItem(
                        text = { Text(file.name) },
                        onClick = {
                            select(i)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
    val originalFamily = family(source.name, source.mime)
    Text(source.name, style = MaterialTheme.typography.titleMedium)
    val format = source.ext.uppercase().ifBlank { source.mime.ifBlank { "Unknown format" } }
    Text(
        "$format · ${source.size?.let(::sizeText) ?: "Size unknown"}",
        color = Muted,
        style = MaterialTheme.typography.bodySmall,
    )
    data?.bitmap?.let {
        Image(it.asImageBitmap(), "Original preview", Modifier.fillMaxWidth().height(112.dp))
    }
    Text(data?.text ?: "Loading preview…", style = MaterialTheme.typography.bodyMedium)
    if (originalFamily == FileFamily.OFFICE)
        Text("No fixed pixel dimensions", color = Muted, style = MaterialTheme.typography.bodySmall)
    if (
        valid &&
            !plan.metadataOnly &&
            source.seed == null &&
            data != null &&
            data.width > 0 &&
            data.height > 0
    ) {
        val dims =
            runCatching {
                    plan.dimensions(data.width, data.height, source.family == FileFamily.VIDEO)
                }
                .getOrNull()
        if (dims != null)
            Text(
                (if (plan.fitImageTarget && source.family == FileFamily.IMAGE) "Maximum"
                else "Output") +
                    " · ${dims.first} × ${dims.second} px · ${plan.format(source.family).name}",
                color = AccentSoft,
            )
        else Text("Choose smaller dimensions for this file.", color = Warn)
    }
    if (!source.supportsOperation(plan.metadataOnly))
        Text("Unsupported for this operation", color = Warn)
    errors[source.uri]?.let { Text(it, color = Warn) }
}

@Composable
internal fun ToolComparison(result: ToolResult) {
    val originalFamily = family(result.source.name, result.source.mime)
    val finalFamily = family("file." + result.ext, result.mime)
    val original = rememberPreview(result.source.uri, originalFamily, result.source.mime)
    val final = rememberPreview(Uri.fromFile(result.file), finalFamily, result.mime)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Original" to original, "Final" to final).forEach { (label, data) ->
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelLarge)
                data?.bitmap?.let {
                    Image(it.asImageBitmap(), label, Modifier.fillMaxWidth().height(94.dp))
                }
                Text(data?.text ?: "Loading…", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (
        originalFamily == FileFamily.IMAGE &&
            finalFamily == FileFamily.IMAGE &&
            original?.bitmap != null &&
            final?.bitmap != null
    ) {
        var compare by
            rememberSaveable(result.source.uri, result.file.path) { mutableStateOf(false) }
        AuroraTextButton(onClick = { compare = !compare }) {
            Text(if (compare) "Close split view" else "Compare image quality")
        }
        if (compare) {
            val left =
                rememberPreview(result.source.uri, originalFamily, result.source.mime, 1024)?.bitmap
                    ?: original.bitmap
            val right =
                rememberPreview(Uri.fromFile(result.file), finalFamily, result.mime, 1024)?.bitmap
                    ?: final.bitmap
            var fraction by remember { mutableFloatStateOf(0.5f) }
            Box(Modifier.fillMaxWidth().height(200.dp)) {
                Image(right.asImageBitmap(), "Processed image", Modifier.fillMaxSize())
                Image(
                    left.asImageBitmap(),
                    "Original on the left",
                    Modifier.fillMaxSize().drawWithContent {
                        clipRect(right = size.width * fraction) {
                            drawRect(Bg)
                            this@drawWithContent.drawContent()
                        }
                        val x = size.width * fraction
                        drawLine(
                            androidx.compose.ui.graphics.Color.White,
                            Offset(x, 0f),
                            Offset(x, size.height),
                            1.dp.toPx(),
                        )
                    },
                )
            }
            Text(
                "Original on the left · Final on the right",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = fraction,
                onValueChange = { fraction = it },
                modifier = Modifier.semantics { contentDescription = "Comparison divider" },
            )
        }
    }
}

@Composable
internal fun FileSizeEstimate(source: ToolSource, plan: TransformPlan) {
    if (source.family == FileFamily.VIDEO && !plan.metadataOnly) {
        val context = LocalContext.current
        var estimate by remember(source, plan) { mutableStateOf<Long?>(null) }
        LaunchedEffect(source, plan) {
            delay(350)
            estimate =
                withContext(Dispatchers.IO) {
                    runCatching {
                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(context, source.uri)
                                fun field(key: Int) = retriever.extractMetadata(key)
                                val duration =
                                    field(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                        ?.toDoubleOrNull()
                                        ?.div(1000) ?: return@runCatching null
                                val w =
                                    field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                                        ?.toIntOrNull() ?: return@runCatching null
                                val h =
                                    field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                                        ?.toIntOrNull() ?: return@runCatching null
                                val swapped =
                                    (field(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                        ?.toIntOrNull() ?: 0) % 180 != 0
                                val (width, height) =
                                    plan.dimensions(
                                        if (swapped) h else w,
                                        if (swapped) w else h,
                                        true,
                                    )
                                val audio =
                                    if (
                                        field(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) ==
                                            "yes"
                                    )
                                        96000
                                    else 0
                                val fps =
                                    field(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                                        ?.toDoubleOrNull() ?: 30.0
                                val range = videoRates(width, height, fps, plan.quality)
                                ((plannedRate(range, duration, audio, plan.target) + audio) *
                                        duration / 8.0)
                                    .toLong()
                            } finally {
                                retriever.release()
                            }
                        }
                        .getOrNull()
                }
        }
        estimate?.let {
            Text(
                "Estimated video size · ${sizeText(it)}",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
        return
    }
    if (
        source.family != FileFamily.IMAGE ||
            plan.image !in listOf(Output.JPG, Output.JPEG, Output.PNG, Output.WEBP) ||
            plan.metadataOnly
    )
        return
    val uri = source.seed?.let(Uri::fromFile) ?: source.uri
    val data = rememberPreview(uri, FileFamily.IMAGE, source.mime)
    val sample = data?.bitmap ?: return
    var bytes by remember(source, plan) { mutableStateOf<Long?>(null) }
    LaunchedEffect(data, plan) {
        delay(350)
        bytes =
            withContext(Dispatchers.IO) {
                runCatching {
                        val (w, h) = plan.dimensions(data.width, data.height)
                        val stream = ByteArrayOutputStream()
                        val format = bitmapEncoder(plan.image, plan.quality)
                        if (sample.compress(format, plan.quality, stream))
                            (stream.size().toDouble() * w * h / sample.width / sample.height)
                                .toLong()
                        else null
                    }
                    .getOrNull()
            }
    }
    bytes?.let {
        Text(
            "Sample estimate at this quality · ${sizeText(it)}",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
}

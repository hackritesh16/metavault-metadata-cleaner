package com.metavault.cleaner

import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.media.MediaCodecList
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.AvifWriter
import androidx.heifwriter.HeifWriter
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun optionalImageEncoders(): Set<Output> {
    val types =
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos
            .filter { it.isEncoder }
            .flatMap { it.supportedTypes.toList() }
            .toSet()
    return buildSet {
        if (
            Build.VERSION.SDK_INT >= 28 &&
                types.any { it == "image/vnd.android.heic" || it == "video/hevc" }
        )
            add(Output.HEIC)
        if (Build.VERSION.SDK_INT >= 34 && types.any { it == "image/avif" || it == "video/av01" })
            add(Output.AVIF)
    }
}

internal fun transformImage(
    input: File,
    output: File,
    plan: TransformPlan,
    active: () -> Unit,
): String {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(input.path, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Android cannot decode this image." }
    val exif = runCatching { ExifInterface(input) }.getOrNull()
    val angle = exif?.rotationDegrees ?: 0
    val swapped = angle == 90 || angle == 270
    val (w, h) =
        plan.dimensions(
            if (swapped) bounds.outHeight else bounds.outWidth,
            if (swapped) bounds.outWidth else bounds.outHeight,
        )
    val destW = if (swapped) h else w
    val destH = if (swapped) w else h
    val memory = minOf(144L shl 20, Runtime.getRuntime().maxMemory() / 3)
    val targetBytes = w.toLong() * h * 4
    require(targetBytes <= memory / 2) { "Use smaller dimensions on this device." }
    var sample = 1
    while (
        (bounds.outWidth.toLong() / sample * bounds.outHeight / sample) * 4 >
            memory - targetBytes ||
            (bounds.outWidth / (sample * 2) >= destW && bounds.outHeight / (sample * 2) >= destH)
    ) sample *= 2
    active()
    val src =
        BitmapFactory.decodeFile(
            input.path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: error("Cannot decode this image.")
    val bitmap =
        try {
            val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            if (plan.image !in listOf(Output.PNG, Output.WEBP)) canvas.drawColor(Color.WHITE)
            canvas.translate(w / 2f, h / 2f)
            canvas.rotate(angle.toFloat())
            if (exif?.isFlipped == true) canvas.scale(-1f, 1f)
            canvas.drawBitmap(
                src,
                null,
                RectF(-destW / 2f, -destH / 2f, destW / 2f, destH / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            result
        } finally {
            src.recycle()
        }
    try {
        active()
        if (plan.image == Output.PDF) {
            val pdf = PdfDocument()
            try {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(w, h, 1).create())
                page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                pdf.finishPage(page)
                output.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
            }
        } else {
            return encodeForTarget(bitmap, output, plan, active)
        }
        return "$w × $h px · still image"
    } finally {
        bitmap.recycle()
    }
}

private fun encodeForTarget(
    original: Bitmap,
    output: File,
    plan: TransformPlan,
    active: () -> Unit,
): String {
    val scratch = File.createTempFile("encode-", ".tmp", output.parentFile)
    val target = plan.target
    val adaptive = plan.fitImageTarget && target != null
    val lossless = plan.image == Output.PNG
    var w = original.width
    var h = original.height
    var bestW = w
    var bestH = h
    var bestQuality = plan.quality
    var bestBytes = Long.MAX_VALUE
    try {
        // Every retry scales the original pixels. Keep the best actual encoding on disk.
        for (pass in 0..6) {
            active()
            val frame = if (pass == 0) original else Bitmap.createScaledBitmap(original, w, h, true)
            var trialBytes = Long.MAX_VALUE
            try {
                searchQuality(
                    plan.quality,
                    if (lossless) null else target,
                    trial = { q ->
                        active()
                        encodeStill(frame, plan.image, q, scratch)
                        scratch.length()
                    },
                    keep = { encodedQuality ->
                        trialBytes = scratch.length()
                        if (trialBytes < bestBytes || (target != null && trialBytes <= target)) {
                            Files.copy(
                                scratch.toPath(),
                                output.toPath(),
                                StandardCopyOption.REPLACE_EXISTING,
                            )
                            bestBytes = trialBytes
                            bestW = w
                            bestH = h
                            bestQuality = encodedQuality
                        }
                    },
                    floor = if (adaptive) minOf(65, plan.quality) else 35,
                )
            } finally {
                if (frame !== original) frame.recycle()
            }
            if (!adaptive || target == null || bestBytes <= target || (w == 1 && h == 1)) break
            val factor = sqrt(target.toDouble() / trialBytes).coerceIn(0.1, 0.85)
            val edge = maxOf(w, h)
            val next = (edge * factor).roundToInt().coerceIn(1, edge - 1)
            val scale = next.toDouble() / maxOf(original.width, original.height)
            w = (original.width * scale).roundToInt().coerceAtLeast(1)
            h = (original.height * scale).roundToInt().coerceAtLeast(1)
        }
        val check = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(output.path, check)
        require(check.outWidth == bestW && check.outHeight == bestH) {
            "Cannot verify encoded image on this device."
        }
        val qualityLabel = if (lossless) "Lossless PNG" else "Quality $bestQuality/100"
        return "$bestW × $bestH px · $qualityLabel"
    } finally {
        scratch.delete()
    }
}

private fun encodeStill(bitmap: Bitmap, format: Output, q: Int, scratch: File) {
    when (format) {
        Output.HEIC -> {
            require(Build.VERSION.SDK_INT >= 28)
            HeifWriter.Builder(
                    scratch.path,
                    bitmap.width,
                    bitmap.height,
                    HeifWriter.INPUT_MODE_BITMAP,
                )
                .setQuality(q)
                .build()
                .use {
                    it.start()
                    it.addBitmap(bitmap)
                    it.stop(30_000)
                }
        }
        Output.AVIF -> {
            require(Build.VERSION.SDK_INT >= 34)
            AvifWriter.Builder(
                    scratch.path,
                    bitmap.width,
                    bitmap.height,
                    AvifWriter.INPUT_MODE_BITMAP,
                )
                .setQuality(q)
                .build()
                .use {
                    it.start()
                    it.addBitmap(bitmap)
                    it.stop(30_000)
                }
        }
        else -> {
            val encoder = bitmapEncoder(format, q)
            scratch.outputStream().use {
                check(bitmap.compress(encoder, q, it)) { "Image encoding failed." }
            }
        }
    }
}

internal fun bitmapEncoder(format: Output, quality: Int): Bitmap.CompressFormat =
    when (format) {
        Output.JPG,
        Output.JPEG -> Bitmap.CompressFormat.JPEG
        Output.PNG -> Bitmap.CompressFormat.PNG
        Output.WEBP ->
            if (Build.VERSION.SDK_INT >= 30) {
                if (quality == 100) Bitmap.CompressFormat.WEBP_LOSSLESS
                else Bitmap.CompressFormat.WEBP_LOSSY
            } else Bitmap.CompressFormat.WEBP
        else -> error("Unsupported bitmap encoder.")
    }

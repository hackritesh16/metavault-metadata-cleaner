package com.metavault.cleaner

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.runtime.State
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The app background. It reads the look from [AppearanceState], so every control on the appearance page shows up here. */
@Composable
internal fun AuroraBackground(scrollOffset: () -> Float, photo: Bitmap?, showTheme: Boolean) {
    val look = AppearanceState.current
    val palette = ActiveTheme.palette
    val motion = LocalMotionEnabled.current && look.speed > 0
    Box(Modifier.fillMaxSize().background(palette.bg)) {
        if (photo != null) {
            val photoBitmap = remember(photo) { photo.asImageBitmap() }
            // Blur needs Android 12 (API 31); older versions simply show the photo sharp.
            val blurModifier = if (look.blur > 0) Modifier.blur((look.blur / 100f * 24f).dp, BlurredEdgeTreatment.Unbounded) else Modifier
            Image(photoBitmap, null, Modifier.fillMaxSize().then(blurModifier), contentScale = ContentScale.Crop)
            if (look.photoScrim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = look.photoScrim)))
            when (look.overlay) {
                PhotoOverlay.NONE -> {}
                PhotoOverlay.SOFT_GLOW -> Backdrop(palette, look.copy(style = BackdropStyle.GLOW), motion, scrollOffset)
                PhotoOverlay.TINT -> Box(Modifier.fillMaxSize().background(palette.accent.copy(alpha = tintAlpha(look))))
            }
        } else if (showTheme) {
            Backdrop(palette, look, motion, scrollOffset)
        }
    }
}

private fun tintAlpha(look: Appearance) = 0.22f * look.intensity / 100f

@Composable
private fun Backdrop(palette: ThemePalette, look: Appearance, motion: Boolean, scrollOffset: () -> Float) {
    var drift by remember { mutableFloatStateOf(0f) }
    var direction by remember { mutableFloatStateOf(1f) }
    val sway = motion && look.style != BackdropStyle.WAVES
    if (sway) {
        LaunchedEffect(palette, look.speed) {
            val start = drift
            val target = direction
            direction = -direction
            val stepMillis = 500L * 100L / look.speed.coerceAtLeast(1)
            // At this amplitude each step is under 1 dp. Don't schedule 720 frames for 9 dp of travel.
            for (step in 1..24) {
                delay(stepMillis)
                withFrameMillis { drift = start + (target - start) * step / 24f }
            }
        }
    }
    val wave: State<Float>? = if (motion && look.style == BackdropStyle.WAVES) {
        rememberInfiniteTransition(label = "waves").animateFloat(
            0f, 1f, infiniteRepeatable(tween((24_000L * 100L / look.speed.coerceAtLeast(1)).toInt(), easing = LinearEasing), RepeatMode.Restart),
            label = "wave phase"
        )
    } else null
    Crossfade(palette, animationSpec = tween(320), label = "aurora palette") { colours ->
        Box(Modifier.fillMaxSize().drawBehind {
            drawBackdrop(colours, look, drift, wave?.value ?: 0f, scrollOffset())
        })
    }
}

/** Draws the chosen style. Shared by the live background and the lock screen picture. */
internal fun DrawScope.drawBackdrop(p: ThemePalette, a: Appearance, drift: Float, wave: Float, scroll: Float) {
    val strength = a.intensity / 100f
    when (a.style) {
        BackdropStyle.GLOW -> drawGlows(p, a.angle, strength, drift, scroll)
        BackdropStyle.LINEAR -> drawLinear(p, a.angle, strength)
        BackdropStyle.WAVES -> drawWaves(p, a.angle, strength, wave)
    }
}

private fun DrawScope.glow(color: Color, centre: Offset, radius: Float) {
    drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), centre, radius), radius, centre)
}

private fun DrawScope.drawGlows(p: ThemePalette, angle: Int, strength: Float, drift: Float, scroll: Float) {
    // The angle turns both glows around the middle of the screen. 132 degrees is the original position.
    val turn = (angle - 132) * PI / 180.0
    val c = cos(turn).toFloat()
    val s = sin(turn).toFloat()
    fun place(x: Float, y: Float): Offset {
        val dx = x - 0.5f
        val dy = y - 0.5f
        return Offset(size.width * (0.5f + dx * c - dy * s), size.height * (0.5f + dx * s + dy * c))
    }
    val radius = size.minDimension.coerceAtLeast(1f) * 0.90f
    val shift = (scroll * 0.16f).coerceIn(0f, size.height * 0.55f)
    val sway = 9.dp.toPx() * drift
    val upper = place(0.86f, 0.12f)
    val lower = place(0.08f, 0.76f)
    glow(p.glowUpper.copy(alpha = 0.40f * strength), Offset(upper.x - sway, upper.y - shift), radius)
    glow(p.glowLower.copy(alpha = 0.214f * strength), Offset(lower.x + sway * 0.72f, lower.y + shift * 0.72f), radius)
}

private fun DrawScope.drawLinear(p: ThemePalette, angle: Int, strength: Float) {
    val rad = angle * PI / 180.0
    val dx = cos(rad).toFloat()
    val dy = sin(rad).toFloat()
    val half = (abs(size.width * dx) + abs(size.height * dy)) / 2f
    val mid = Offset(size.width / 2f, size.height / 2f)
    val brush = Brush.linearGradient(
        listOf(p.accent.copy(alpha = 0.55f * strength), p.bg.copy(alpha = 0f), p.accentSoft.copy(alpha = 0.42f * strength)),
        start = Offset(mid.x - dx * half, mid.y - dy * half), end = Offset(mid.x + dx * half, mid.y + dy * half)
    )
    drawRect(brush)
}

private fun DrawScope.drawWaves(p: ThemePalette, angle: Int, strength: Float, phase: Float) {
    val w = size.width
    val h = size.height
    val tilt = sin(angle * PI / 180.0).toFloat() * 0.12f
    val step = 12.dp.toPx()
    for (band in 0 until 3) {
        val colour = if (band % 2 == 0) p.glowUpper else p.glowLower
        val baseY = h * (0.34f + 0.20f * band)
        val amplitude = h * 0.045f * (1f + 0.3f * band)
        val direction = if (band % 2 == 0) 1f else -1f
        fun yAt(x: Float): Float {
            val t = x / w
            return baseY + amplitude * sin(2.0 * PI * (t * (1.2f + 0.35f * band) + phase * direction + band * 0.37f)).toFloat() +
                tilt * h * (t - 0.5f)
        }
        val path = Path()
        path.moveTo(0f, yAt(0f))
        var x = 0f
        while (x < w) {
            x = min(w, x + step)
            path.lineTo(x, yAt(x))
        }
        path.lineTo(w, h)
        path.lineTo(0f, h)
        path.close()
        drawPath(path, Brush.verticalGradient(
            listOf(colour.copy(alpha = 0.34f * strength), colour.copy(alpha = 0f)), startY = baseY - amplitude, endY = baseY + h * 0.4f
        ))
    }
}

private fun DrawScope.drawCenterCrop(image: ImageBitmap) {
    val scale = max(size.width / image.width, size.height / image.height)
    val srcW = (size.width / scale).roundToInt().coerceIn(1, image.width)
    val srcH = (size.height / scale).roundToInt().coerceIn(1, image.height)
    drawImage(
        image, srcOffset = IntOffset((image.width - srcW) / 2, (image.height - srcH) / 2), srcSize = IntSize(srcW, srcH),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
    )
}

/** Paints the current look into a picture. Photo blur is left out; everything else matches the app background. */
internal fun renderBackdropBitmap(context: Context, a: Appearance, p: ThemePalette, photo: Bitmap?, width: Int, height: Int): Bitmap {
    val image = ImageBitmap(width, height)
    val soft = photo?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
    CanvasDrawScope().draw(Density(context), LayoutDirection.Ltr, Canvas(image), Size(width.toFloat(), height.toFloat())) {
        drawRect(p.bg)
        if (soft != null) {
            drawCenterCrop(soft.asImageBitmap())
            if (a.photoScrim > 0f) drawRect(Color.Black.copy(alpha = a.photoScrim))
            when (a.overlay) {
                PhotoOverlay.NONE -> {}
                PhotoOverlay.SOFT_GLOW -> drawBackdrop(p, a.copy(style = BackdropStyle.GLOW), 0f, 0f, 0f)
                PhotoOverlay.TINT -> drawRect(p.accent.copy(alpha = tintAlpha(a)))
            }
        } else {
            drawBackdrop(p, a, 0f, 0f, 0f)
        }
    }
    return image.asAndroidBitmap()
}

/** Sets the current look as the lock screen wallpaper. The home screen wallpaper is not touched. */
internal suspend fun applyLockScreenWallpaper(context: Context, a: Appearance, photo: Bitmap?): Result<Unit> =
    withContext(Dispatchers.Default) {
        runCatching {
            val manager = WallpaperManager.getInstance(context)
            check(manager.isWallpaperSupported && manager.isSetWallpaperAllowed) { "This device does not allow changing the wallpaper." }
            val metrics = context.resources.displayMetrics
            val picture = renderBackdropBitmap(context, a, a.palette(), photo, metrics.widthPixels, metrics.heightPixels)
            manager.setBitmap(picture, null, true, WallpaperManager.FLAG_LOCK)
            Unit
        }
    }

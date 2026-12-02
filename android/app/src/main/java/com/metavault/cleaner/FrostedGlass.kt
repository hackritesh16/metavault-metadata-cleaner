package com.metavault.cleaner

import android.os.Build
import android.os.Process
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild

/**
 * Only the ARM64 process receives the additional blur surfaces. In particular, a 32-bit
 * armeabi-v7a APK on a 64-bit device still uses the regular lightweight Aurora UI.
 * x86_64 emulators and devices do not get these extra rendering effects.
 */
internal fun supportsArm64LiquidGlass(): Boolean =
    Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && Process.is64Bit()

internal val LocalFrostedGlass = staticCompositionLocalOf<HazeState?> { null }

/** Capture only the wallpaper/backdrop, not the interactive controls themselves. */
@Composable
internal fun Modifier.frostedGlassSource(): Modifier {
    val state = LocalFrostedGlass.current
    return if (state != null) this.haze(state = state) else this
}

/**
 * Real backdrop sampling and blur for selected ARM64 controls. Other ABIs preserve the
 * previously implemented translucent Aurora styling. Clipping precedes the effect so
 * the blurred pixels stay within the pill/card radius.
 */
@Composable
internal fun Modifier.frostedGlassSurface(shape: Shape): Modifier {
    val state = LocalFrostedGlass.current ?: return this
    return this.clip(shape).hazeChild(
        state = state,
        style = HazeStyle(
            backgroundColor = Color(0xFF101B2D),
            tints = emptyList(),
            blurRadius = 20.dp,
            noiseFactor = 0.06f
        )
    )
}

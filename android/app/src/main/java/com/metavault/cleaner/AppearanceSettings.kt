package com.metavault.cleaner

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class BackdropStyle(val label: String) { GLOW("Soft Glow"), WAVES("Fluid Waves"), LINEAR("Gradient") }
internal enum class PhotoOverlay(val label: String) { NONE("None"), SOFT_GLOW("Soft Glow"), TINT("Theme tint") }

internal const val CUSTOM_THEME = "Custom"
internal const val MAX_CUSTOM_COLORS = 6
internal const val MAX_PRESETS = 12

/** Everything the Theme & appearance page controls. Percent values are whole numbers. */
internal data class Appearance(
    val theme: String = "Aurora",
    val customColors: List<Int> = emptyList(),
    val customIndex: Int = 0,
    val angle: Int = 132,
    val intensity: Int = 70,
    /** Animation speed in percent of normal. 0 turns the motion off. */
    val speed: Int = 100,
    val style: BackdropStyle = BackdropStyle.GLOW,
    val blur: Int = 0,
    val brightness: Int = 52,
    val overlay: PhotoOverlay = PhotoOverlay.NONE,
    val preview: Boolean = true
) {
    /** Forces every value into its valid range, so stored or imported data can never break the UI. */
    fun sanitized(): Appearance {
        val colors = customColors.distinct().take(MAX_CUSTOM_COLORS)
        val resolved = when {
            theme == CUSTOM_THEME && colors.isNotEmpty() -> CUSTOM_THEME
            theme in AuroraThemeNames -> theme
            else -> "Aurora"
        }
        return copy(
            theme = resolved, customColors = colors,
            customIndex = customIndex.coerceIn(0, (colors.size - 1).coerceAtLeast(0)),
            angle = angle.coerceIn(0, 360), intensity = intensity.coerceIn(0, 100), speed = speed.coerceIn(0, 200),
            blur = blur.coerceIn(0, 100), brightness = brightness.coerceIn(20, 100)
        )
    }

    /** How much black is laid over a photo wallpaper. 52% brightness is the 0.48 scrim the app used before. */
    val photoScrim: Float get() = (1f - brightness / 100f).coerceIn(0f, 0.8f)

    fun palette(): ThemePalette =
        if (theme == CUSTOM_THEME && customColors.isNotEmpty()) customPalette(customColors[customIndex.coerceIn(0, customColors.size - 1)])
        else paletteFor(theme)
}

internal data class SavedPreset(val name: String, val appearance: Appearance)

internal fun encodeAppearance(a: Appearance): String = listOf(
    a.theme, a.customColors.joinToString(",") { Integer.toHexString(it) }, a.customIndex, a.angle, a.intensity, a.speed,
    a.style.name, a.blur, a.brightness, a.overlay.name, a.preview
).joinToString(";")

internal fun decodeAppearance(text: String): Appearance? {
    val p = text.split(";")
    if (p.size < 11) return null
    return runCatching {
        Appearance(
            theme = p[0],
            customColors = p[1].split(",").filter { it.isNotBlank() }.map { java.lang.Long.parseLong(it, 16).toInt() },
            customIndex = p[2].toInt(), angle = p[3].toInt(), intensity = p[4].toInt(), speed = p[5].toInt(),
            style = BackdropStyle.entries.firstOrNull { it.name == p[6] } ?: BackdropStyle.GLOW,
            blur = p[7].toInt(), brightness = p[8].toInt(),
            overlay = PhotoOverlay.entries.firstOrNull { it.name == p[9] } ?: PhotoOverlay.NONE,
            preview = p[10].toBooleanStrict()
        ).sanitized()
    }.getOrNull()
}

internal fun encodePresets(presets: List<SavedPreset>): String =
    presets.joinToString("\n") { it.name.replace(Regex("[|\\n\\r;]"), " ") + "|" + encodeAppearance(it.appearance) }

internal fun decodePresets(text: String): List<SavedPreset> =
    text.lines().filter { '|' in it }.mapNotNull { line ->
        decodeAppearance(line.substringAfter('|'))?.let { SavedPreset(line.substringBefore('|').ifBlank { "Preset" }, it) }
    }.take(MAX_PRESETS)

/** Name for the next saved preset: "Preset 1", "Preset 2", and so on, skipping names already used. */
internal fun nextPresetName(existing: List<SavedPreset>): String {
    val used = existing.map { it.name }.toSet()
    var n = existing.size + 1
    while ("Preset $n" in used) n++
    return "Preset $n"
}

/** The look in use and the saved presets. Compose state, saved to preferences when a change is committed. */
internal object AppearanceState {
    var current by mutableStateOf(Appearance())
        private set
    var presets by mutableStateOf(emptyList<SavedPreset>())
        private set
    private var prefs: SharedPreferences? = null

    fun load(context: Context) {
        val p = context.getSharedPreferences("metavault_ui", Context.MODE_PRIVATE)
        prefs = p
        val stored = p.getString("appearance", null)?.let { decodeAppearance(it) }
        // Older versions only stored the theme name.
        val base = stored ?: Appearance(theme = p.getString("theme", "Aurora") ?: "Aurora")
        presets = decodePresets(p.getString("appearance_presets", "").orEmpty())
        show(base)
    }

    /** Applies a change at once. Pass persist = false while a slider is dragged and call [commit] when it is released. */
    fun update(persist: Boolean = true, change: (Appearance) -> Appearance) {
        show(change(current))
        if (persist) commit()
    }

    fun commit() {
        prefs?.edit()?.putString("appearance", encodeAppearance(current))?.putString("theme", current.theme)?.apply()
    }

    fun savePreset(): String? {
        if (presets.size >= MAX_PRESETS) return null
        val name = nextPresetName(presets)
        presets = presets + SavedPreset(name, current)
        prefs?.edit()?.putString("appearance_presets", encodePresets(presets))?.apply()
        return name
    }

    fun deletePreset(index: Int) {
        presets = presets.filterIndexed { i, _ -> i != index }
        prefs?.edit()?.putString("appearance_presets", encodePresets(presets))?.apply()
    }

    fun applyPreset(index: Int) {
        val preset = presets.getOrNull(index) ?: return
        update { preset.appearance.copy(preview = it.preview) }
    }

    private fun show(a: Appearance) {
        val clean = a.sanitized()
        current = clean
        ActiveTheme.set(clean.theme, clean.palette())
    }
}

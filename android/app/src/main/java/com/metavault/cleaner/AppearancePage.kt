package com.metavault.cleaner

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private fun swatch(p: ThemePalette) = Brush.linearGradient(listOf(p.accent, p.accentSoft))

/** Settings > Theme & appearance. Every control here changes the whole app at once. */
@Composable
internal fun AppearancePage(
    photo: Bitmap?, hasCustomPhoto: Boolean, onCustomPhoto: () -> Unit, onClearPhoto: () -> Unit, onMessage: (String) -> Unit
) {
    val look = AppearanceState.current
    val presets = AppearanceState.presets
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    val usingCustom = look.theme == CUSTOM_THEME

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeading("Theme & appearance", "Colours, motion and wallpaper for the whole app.")

        AuroraGlassCard {
            Text("Active gradient", color = Muted, style = MaterialTheme.typography.labelLarge)
            Text(if (usingCustom) "Custom colour" else look.theme, color = TextMain, style = MaterialTheme.typography.headlineMedium)
            Box(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(swatch(look.palette())))
        }

        AuroraGlassCard {
            Text("Gradient presets", color = TextMain, style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AuroraThemeNames.forEach { name ->
                    GradientTile(name, paletteFor(name), look.theme == name) { AppearanceState.update { it.copy(theme = name) } }
                }
            }
        }

        AuroraGlassCard {
            Text("Wallpapers", color = TextMain, style = MaterialTheme.typography.titleMedium)
            Text("Ready-made backgrounds. Tap one to apply its colours and style.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BuiltInWallpapers.forEach { w ->
                    GradientTile(w.name, paletteFor(w.theme), look.theme == w.theme && look.style == w.style && look.angle == w.angle) {
                        AppearanceState.update { it.copy(theme = w.theme, style = w.style, angle = w.angle, intensity = w.intensity) }
                    }
                }
            }
        }

        AuroraGlassCard {
            Text("Adjustments", color = TextMain, style = MaterialTheme.typography.titleMedium)
            SettingRow("Preview theme backgrounds", "Show the chosen theme behind the glass", look.preview) { on ->
                AppearanceState.update { it.copy(preview = on) }
            }
            Text("Style", color = TextMain, style = MaterialTheme.typography.bodyMedium)
            ChoiceRow(BackdropStyle.entries, look.style, { it.label }) { choice -> AppearanceState.update { it.copy(style = choice) } }
            LabeledSlider("Angle", "${look.angle}°", look.angle.toFloat(), 0f..360f) { v -> AppearanceState.update(false) { it.copy(angle = v.roundToInt()) } }
            LabeledSlider("Intensity", "${look.intensity}%", look.intensity.toFloat(), 0f..100f) { v -> AppearanceState.update(false) { it.copy(intensity = v.roundToInt()) } }
            LabeledSlider(
                "Animation speed", if (look.speed == 0) "Off" else "%.1fx".format(look.speed / 100f), look.speed.toFloat(), 0f..200f
            ) { v -> AppearanceState.update(false) { it.copy(speed = (v / 10f).roundToInt() * 10) } }
        }

        AuroraGlassCard {
            Text("Custom colour pickers", color = TextMain, style = MaterialTheme.typography.titleMedium)
            Text("Pick any colour and the whole app follows it.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                look.customColors.forEachIndexed { index, argb ->
                    val selected = usingCustom && look.customIndex == index
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(swatch(customPalette(argb)))
                            .border(if (selected) 3.dp else 1.dp, if (selected) TextMain else Color.White.copy(alpha = 0.3f), CircleShape)
                            .selectable(selected, role = Role.RadioButton) { AppearanceState.update { it.copy(theme = CUSTOM_THEME, customIndex = index) } },
                        contentAlignment = Alignment.Center
                    ) { if (selected) Icon(Icons.Default.Check, "Selected colour", tint = Color.White) }
                }
                if (look.customColors.size < MAX_CUSTOM_COLORS) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).border(BorderStroke(1.5.dp, Muted), CircleShape)
                            .clickable(role = Role.Button, onClickLabel = "Add a colour") { picking = true },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Add, null, tint = Muted) }
                }
            }
            if (usingCustom) {
                AuroraTextButton(onClick = {
                    AppearanceState.update { cur ->
                        val rest = cur.customColors.filterIndexed { i, _ -> i != cur.customIndex }
                        cur.copy(customColors = rest, customIndex = 0, theme = if (rest.isEmpty()) "Aurora" else CUSTOM_THEME)
                    }
                }) { Text("Remove selected colour") }
            }
        }

        AuroraGlassCard {
            Text("Photo wallpaper", color = TextMain, style = MaterialTheme.typography.titleMedium)
            if (!hasCustomPhoto) {
                Text("Choose a photo from your gallery as the app background. Blur, brightness and overlay then apply to it.", color = Muted, style = MaterialTheme.typography.bodySmall)
                AuroraOutlinedButton(onClick = onCustomPhoto) {
                    Icon(Icons.Default.Image, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Use your own photo")
                }
            } else {
                Text("Your custom photo is active.", color = Clean, style = MaterialTheme.typography.bodySmall)
                LabeledSlider("Blur", "${look.blur}%", look.blur.toFloat(), 0f..100f) { v -> AppearanceState.update(false) { it.copy(blur = v.roundToInt()) } }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && look.blur > 0)
                    Text("Blur needs Android 12 or newer on the live background.", color = Warn, style = MaterialTheme.typography.bodySmall)
                LabeledSlider("Brightness", "${look.brightness}%", look.brightness.toFloat(), 20f..100f) { v -> AppearanceState.update(false) { it.copy(brightness = v.roundToInt()) } }
                Text("Overlay", color = TextMain, style = MaterialTheme.typography.bodyMedium)
                ChoiceRow(PhotoOverlay.entries, look.overlay, { it.label }) { choice -> AppearanceState.update { it.copy(overlay = choice) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AuroraOutlinedButton(onClick = onCustomPhoto, modifier = Modifier.weight(1f)) { Text("Change photo") }
                    AuroraOutlinedButton(onClick = onClearPhoto, modifier = Modifier.weight(1f)) { Text("Remove photo") }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuroraOutlinedButton(
                onClick = {
                    applying = true
                    scope.launch {
                        val result = applyLockScreenWallpaper(context, look, photo.takeIf { hasCustomPhoto })
                        applying = false
                        onMessage(if (result.isSuccess) "Lock screen wallpaper updated." else "Could not set the lock screen: ${result.exceptionOrNull()?.message ?: "unknown error"}")
                    }
                },
                enabled = !applying, modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Lock, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (applying) "Applying…" else "Apply to lock screen", maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            AuroraOutlinedButton(
                onClick = { onMessage(AppearanceState.savePreset()?.let { "Saved as $it." } ?: "You can keep up to $MAX_PRESETS presets. Delete one first.") },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Bookmark, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Save preset")
            }
        }

        if (presets.isNotEmpty()) {
            AuroraGlassCard {
                Text("Saved presets", color = TextMain, style = MaterialTheme.typography.titleMedium)
                presets.forEachIndexed { index, preset ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Apply ${preset.name}") { AppearanceState.applyPreset(index) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(28.dp).clip(CircleShape).background(swatch(preset.appearance.palette())))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(preset.name, color = TextMain, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${if (preset.appearance.theme == CUSTOM_THEME) "Custom colour" else preset.appearance.theme} · ${preset.appearance.style.label}",
                                    color = Muted, style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        AuroraTextButton(onClick = { AppearanceState.deletePreset(index) }) { Text("Delete") }
                    }
                }
            }
        }

        AuroraTextButton(onClick = {
            AppearanceState.update { Appearance(customColors = it.customColors, preview = it.preview) }
            onMessage("Appearance reset to defaults.")
        }) { Text("Reset to defaults") }
    }

    if (picking) {
        ColorPickerDialog(
            onDismiss = { picking = false },
            onAdd = { argb ->
                picking = false
                AppearanceState.update { cur ->
                    val colours = (cur.customColors + argb).distinct().take(MAX_CUSTOM_COLORS)
                    cur.copy(customColors = colours, customIndex = colours.indexOf(argb).coerceAtLeast(0), theme = CUSTOM_THEME)
                }
            }
        )
    }
}

@Composable
private fun GradientTile(name: String, palette: ThemePalette, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.width(72.dp).selectable(selected, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier.size(60.dp).clip(shape).background(swatch(palette))
                .border(if (selected) 3.dp else 1.dp, if (selected) TextMain else Color.White.copy(alpha = 0.3f), shape),
            contentAlignment = Alignment.Center
        ) { if (selected) Icon(Icons.Default.Check, null, tint = Color.White) }
        Text(name, color = if (selected) TextMain else Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun <T> ChoiceRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            FilterChip(
                selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option), maxLines = 1) },
                modifier = Modifier.weight(1f),
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentTint, selectedLabelColor = TextMain)
            )
        }
    }
}

@Composable
private fun LabeledSlider(label: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = TextMain, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, color = AccentSoft, style = TechnicalLabel)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range,
            onValueChangeFinished = { AppearanceState.commit() },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Accent, inactiveTrackColor = Line)
        )
    }
}

@Composable
private fun ColorPickerDialog(onDismiss: () -> Unit, onAdd: (Int) -> Unit) {
    var red by remember { mutableIntStateOf(120) }
    var green by remember { mutableIntStateOf(104) }
    var blue by remember { mutableIntStateOf(255) }
    val argb = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface2,
        title = { Text("Add a colour") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp)).background(swatch(customPalette(argb))))
                LabeledColourSlider("Red", red) { red = it }
                LabeledColourSlider("Green", green) { green = it }
                LabeledColourSlider("Blue", blue) { blue = it }
            }
        },
        confirmButton = { AuroraTextButton(onClick = { onAdd(argb) }) { Text("Add colour") } },
        dismissButton = { AuroraTextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun LabeledColourSlider(label: String, value: Int, onChange: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(value.toString(), color = AccentSoft, style = TechnicalLabel)
        }
        Slider(
            value = value.toFloat(), onValueChange = { onChange(it.roundToInt()) }, valueRange = 0f..255f,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Accent, inactiveTrackColor = Line)
        )
    }
}

private class BuiltInWallpaper(val name: String, val theme: String, val style: BackdropStyle, val angle: Int, val intensity: Int)

private val BuiltInWallpapers = listOf(
    BuiltInWallpaper("Deep Ocean", "Deep Ocean", BackdropStyle.GLOW, 132, 85),
    BuiltInWallpaper("Blue Waves", "Deep Ocean", BackdropStyle.WAVES, 160, 80),
    BuiltInWallpaper("Nebula", "Nebula", BackdropStyle.GLOW, 210, 90),
    BuiltInWallpaper("Violet Tide", "Nebula", BackdropStyle.WAVES, 120, 75),
    BuiltInWallpaper("Night Sky", "Midnight", BackdropStyle.LINEAR, 180, 70)
)

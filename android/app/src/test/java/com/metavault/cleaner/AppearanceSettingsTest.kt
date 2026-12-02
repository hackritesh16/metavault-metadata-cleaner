package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceSettingsTest {
    private val custom = Appearance(
        theme = CUSTOM_THEME, customColors = listOf(0xFF7868FF.toInt(), 0xFFE0689B.toInt()), customIndex = 1,
        angle = 200, intensity = 40, speed = 150, style = BackdropStyle.WAVES, blur = 35, brightness = 60,
        overlay = PhotoOverlay.TINT, preview = false
    )

    @Test fun appearanceSurvivesSaveAndLoad() {
        assertEquals(custom, decodeAppearance(encodeAppearance(custom)))
    }

    @Test fun brokenTextIsRejected() {
        assertNull(decodeAppearance("nonsense"))
        assertNull(decodeAppearance("Aurora;;0;x;70;100;GLOW;0;52;NONE;true"))
    }

    @Test fun outOfRangeValuesAreClamped() {
        val a = Appearance(angle = 900, intensity = -5, speed = 999, blur = 500, brightness = 0).sanitized()
        assertEquals(360, a.angle); assertEquals(0, a.intensity); assertEquals(200, a.speed)
        assertEquals(100, a.blur); assertEquals(20, a.brightness)
    }

    @Test fun customThemeWithoutColoursFallsBackToAurora() {
        assertEquals("Aurora", Appearance(theme = CUSTOM_THEME).sanitized().theme)
        assertEquals("Aurora", Appearance(theme = "Nope").sanitized().theme)
    }

    @Test fun customIndexStaysInsideTheColourList() {
        assertEquals(1, custom.copy(customIndex = 9).sanitized().customIndex)
    }

    @Test fun defaultBrightnessKeepsTheOldScrim() {
        assertEquals(0.48f, Appearance().photoScrim, 0.001f)
    }

    @Test fun customColourMakesItsOwnPalette() {
        val p = Appearance(theme = CUSTOM_THEME, customColors = listOf(0xFF2FBF8F.toInt())).palette()
        assertEquals(androidx.compose.ui.graphics.Color(0xFF2FBF8F), p.accent)
        assertTrue(p.bg != paletteFor("Aurora").bg)
    }

    @Test fun presetsSurviveSaveAndLoad() {
        val list = listOf(SavedPreset("Preset 1", custom), SavedPreset("Night | mode", Appearance()))
        val back = decodePresets(encodePresets(list))
        assertEquals(2, back.size)
        assertEquals(custom, back[0].appearance)
        assertEquals("Night   mode", back[1].name)
    }

    @Test fun presetNamesDoNotClash() {
        val taken = listOf(SavedPreset("Preset 2", Appearance()))
        assertEquals("Preset 3", nextPresetName(taken))
        assertEquals("Preset 1", nextPresetName(emptyList()))
    }
}

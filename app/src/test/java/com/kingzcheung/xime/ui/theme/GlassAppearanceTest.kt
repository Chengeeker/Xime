package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.kingzcheung.xime.settings.KeyboardGlassConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassAppearanceTest {
    @Test
    fun equalOpticsKeepTheChosenNameWithoutReordering() {
        val items = listOf(GlassPreset("a", LucentGlass()), GlassPreset("b", LucentGlass()))
        val saved = GlassAppearance(mode = GlassMode.CUSTOM, presets = items, selectedPreset = "b")
        val loaded = GlassAppearance.decode(saved.encode())
        assertEquals(saved, loaded)
        assertEquals(items.last(), loaded.activePreset)
        assertEquals(null, loaded.copy(custom = LucentGlass(blur = 4f)).activePreset)
        assertEquals(null, loaded.copy(presets = items.take(1)).activePreset)
    }

    @Test fun brokenPresetDoesNotDiscardValidEntriesFromBackups() {
        val items = listOf(GlassPreset("one", LucentGlass()), GlassPreset("two", LucentGlass(blur = 2f)))
        val json = org.json.JSONObject(GlassAppearance(presets = items).encode())
        val entries = json.getJSONArray("glassPresets")
        entries.getJSONObject(0).put("extra", true)
        entries.put(entries.getJSONObject(1))
        entries.put(1, org.json.JSONObject().put("name", "two").put("glassRefraction", 155))
        assertEquals(items, GlassAppearance.decode(json.toString()).presets)
    }

    @Test fun restoresOptionsAndNamedPresets() {
        val optics = LucentGlass(145, 250, 21.5f, 200)
        val saved = GlassAppearance(GlassMode.CUSTOM, 0x158767, optics, listOf(GlassPreset("青", optics)))
        assertEquals(saved, GlassAppearance.decode(saved.encode()))
        assertEquals(GlassAppearance(), GlassAppearance.decode(null))
        assertEquals(GlassAppearance(), GlassAppearance.decode("{"))
        assertEquals(GlassAppearance(), GlassAppearance.decode("""{"mode":"UNKNOWN","accent":-1}"""))
        assertTrue(runCatching { optics.copy(blur = 3.25f) }.isFailure)
        assertTrue(runCatching { saved.copy(presets = saved.presets + saved.presets) }.isFailure)
    }

    @Test fun classicAndFrostedReachDifferentWindowSettings() {
        val base = KeyboardGlassConfig()
        val normal = KeyboardGlass.resolve(CRYSTAL_GLASS_ID, base, 65).background
        val classic = KeyboardGlass.resolve(CRYSTAL_GLASS_ID, base, 65, GlassAppearance(GlassMode.CLASSIC)).background
        assertTrue(normal.alpha > classic.alpha && normal.alphaDark > classic.alphaDark)
        assertTrue(classic.blurRadius in 1 until normal.blurRadius)
        assertEquals(0, KeyboardGlass.resolve(CRYSTAL_GLASS_ID, base, 0).background.blurRadius)
        assertEquals(base, KeyboardGlass.resolve("ocean_blue", base, 65, GlassAppearance(GlassMode.CLASSIC)))
    }

    @Test fun extremeAccentsKeepLabelsReadable() {
        val theme = KeyboardColorScheme(CRYSTAL_GLASS_ID, "Test", Color.Gray, Color.Gray, Color.Blue, Color.Blue)
        fun contrast(a: Color, b: Color): Float {
            val x = a.luminance() + 0.05f
            val y = b.luminance() + 0.05f
            return maxOf(x, y) / minOf(x, y)
        }
        listOf(0, 0xFFFFFF, 0x00FFFF, 0x7F8080, 0xF50000, 0x158767, 0xCC3F54).forEach { seed ->
            val choice = theme.withGlassAccent(seed)
            assertNotEquals(theme, choice)
            val key = glassActionColor(seed, false)
            assertTrue(contrast(key, glassActionText(key)) >= 4.5f)
            assertTrue(contrast(choice.candidateSelectedBgColorLight, choice.candidateSelectedTextColorLight) >= 4.5f)
            assertTrue(contrast(choice.candidateSelectedBgColorDark, choice.candidateSelectedTextColorDark) >= 4.5f)
        }
    }
}

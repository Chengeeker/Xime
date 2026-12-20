package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardOpticsTest {
    @Test
    fun neutralLensNeedsNoShader() {
        assertTrue(!LucentGlass(0, 250, 3f, 0).hasLensEffect)
        assertTrue(LucentGlass(1, 0, 0f, 0).hasLensEffect)
        assertTrue(LucentGlass(0, 0, 0f, 1).hasLensEffect)
    }

    @Test
    fun modesKeepFrostedPaletteAndIsolateCustomParameters() {
        val frosted = GlassAppearance()
        val classic = frosted.copy(mode = GlassMode.CLASSIC)
        val custom = frosted.copy(mode = GlassMode.CUSTOM, custom = LucentGlass(145, 250, 24f, 200))
        assertNull(frosted.keyboardLens())
        assertEquals(classic.keyboardLens(), classic.copy(custom = custom.custom).keyboardLens())
        assertEquals(custom.custom, custom.keyboardLens())
        for (dark in listOf(false, true)) {
            assertEquals(crystalPalette(dark, 65), lensPalette(dark, 65, frosted))
            assertNotEquals(lensPalette(dark, 65, classic), lensPalette(dark, 65, custom))
            assertNotEquals(lensPalette(dark, 65, classic), lensPalette(dark, 65, frosted))
        }
    }

    @Test
    fun lucentUnitsMatchTheOriginalLensAndFallback() {
        val off = LucentGlass(0, 250, 0f, 0)
        assertEquals(0f, off.edgeShift * off.colorSeparation, 0f)
        assertEquals(0f, off.rimIntensity, 0f)
        val max = LucentGlass(145, 250, 24f, 200)
        assertEquals(1.45f, max.edgeShift, 0.00001f)
        assertEquals(0.08f, max.colorSeparation, 0.00001f)
        assertEquals(2f, max.rimIntensity, 0f)
        assertTrue(max.edgeShift * max.colorSeparation * 3.6f in 0f..1f)
    }

    @Test
    fun extremeCustomAccentsPreserveOpaqueFallbackAndBlurChangesSpread() {
        for (dark in listOf(false, true)) {
            for (rgb in listOf(0, 0xFFFFFF, 0xFF0000, 0x00FF00, GlassAppearance.BLUE)) {
                val clear = GlassAppearance(GlassMode.CUSTOM, rgb, LucentGlass(blur = 0f))
                val blurred = clear.copy(custom = LucentGlass(blur = 24f))
                for (strength in listOf(0, 1, 65, 100)) {
                    val original = lensPalette(dark, strength, clear)
                    val soft = lensPalette(dark, strength, blurred)
                    assertTrue(soft.radius > original.radius)
                    for (palette in listOf(original, soft)) {
                        assertEquals(1f, palette.base.alpha, 0f)
                        assertEquals(1f, palette.sky.alpha, 0f)
                        assertEquals(dark, palette.sky.luminance() < 0.2f)
                    }
                }
            }
        }
    }
}

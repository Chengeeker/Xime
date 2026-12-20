package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardSurfaceTest {
    @Test
    fun defaultSampleUsesFrostedLightPalette() {
        val sample = crystalPalette(false, 65)
        assertEquals(Color(0xFFE6E9ED), sample.base)
        assertEquals(Color(0xFFDACDCA), sample.rose)
        assertEquals(Color(0xFFDCEAF5), sample.sky)
        assertEquals(Color(0xFFC7D4D0), sample.mint)
    }

    @Test
    fun strengthChangesSpreadAndContrastWithoutMakingFallbackTransparent() {
        for (dark in listOf(false, true)) {
            val soft = crystalPalette(dark, 65)
            val rich = crystalPalette(dark, 1)
            val diffuse = crystalPalette(dark, 100)
            assertEquals(soft, crystalPalette(dark, 0))
            assertEquals(soft, crystalPalette(dark, -1))
            assertEquals(diffuse, crystalPalette(dark, 101))
            assertTrue(rich.radius < soft.radius && soft.radius < diffuse.radius)
            fun contrast(p: CrystalPalette): Float =
                kotlin.math.abs(p.rose.luminance() - p.base.luminance())
            assertTrue(contrast(rich) > contrast(soft))
            assertTrue(contrast(soft) > contrast(diffuse))
            for (palette in listOf(rich, soft, diffuse)) {
                assertEquals(1f, palette.base.alpha, 0f)
                for (color in listOf(palette.base, palette.rose, palette.sky, palette.mint)) {
                    assertEquals(dark, color.luminance() < 0.2f)
                }
            }
        }
    }
}

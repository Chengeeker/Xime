package com.kingzcheung.xime.ui.theme

import com.kingzcheung.xime.settings.GlassBackgroundConfig
import com.kingzcheung.xime.settings.GlassKeyConfig
import com.kingzcheung.xime.settings.KeyboardGlassConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardGlassWindowTest {
    private val yaml = KeyboardGlassConfig(
        GlassBackgroundConfig(alpha = 72, alphaDark = 82, blurRadius = 54, cornerRadius = 6),
        GlassKeyConfig(alpha = 86, alphaDark = 81, rim = 0.3f),
    )

    private fun crystal(strength: Int = 65) = KeyboardGlass.resolve("crystal_glass", yaml, strength)

    private fun plan(
        background: GlassBackgroundConfig = crystal().background,
        dark: Boolean = false,
        allowed: Boolean = true,
        visible: Boolean = true,
        floating: Boolean = false,
        compact: Boolean = false,
        resizing: Boolean = false,
        constrained: Boolean = false,
        insetSides: Boolean = false,
        height: Int = 901,
    ) = planGlassWindow(
        background, dark, allowed, visible, floating, compact, resizing, constrained, insetSides,
        heightPx = height, screenHeightPx = 2400,
    )

    @Test
    fun crystalIsOptInAndDoesNotAlterOtherThemesOrYaml() {
        assertSame(yaml, KeyboardGlass.resolve("dynamic", yaml, 0))
        assertSame(yaml, KeyboardGlass.resolve("pine_ink", yaml, 100))
        assertEquals(GlassWindowPlan(901, 54, 6, 0.72f), plan(yaml.background))
        assertEquals(GlassWindowPlan(901, 54, 6, 0.82f), plan(yaml.background, dark = true))
        assertEquals(GlassKeyConfig(), crystal().key)
        assertEquals(GlassWindowPlan(901, 95, 18, 0.56f), plan())
        assertEquals(GlassWindowPlan(901, 95, 18, 0.68f), plan(dark = true))
        assertEquals(0, crystal(-10).background.blurRadius)
        assertEquals(130, crystal(150).background.blurRadius)
        assertTrue((0..100).map { crystal(it).background.blurRadius }.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun disabledUnsupportedAndUnsafeWindowsAreOpaque() {
        listOf(
            plan(crystal(0).background),
            plan(GlassBackgroundConfig(alpha = 33, blurRadius = 0)),
            plan(GlassBackgroundConfig(alpha = 100, blurRadius = 60)),
            plan(allowed = false),
            plan(visible = false),
            plan(floating = true),
            plan(compact = true),
            plan(resizing = true),
            plan(constrained = true),
            plan(insetSides = true),
            plan(height = 0),
            plan(height = -1),
            plan(height = 2400),
            plan(height = 2410),
        ).forEach { assertEquals(GlassWindowPlan(), it) }
    }

    @Test
    fun noBlurBeforeActualAndRequestedWindowMatchTheDockedContent() {
        val normal = plan()
        assertFalse(normal.fits(2400, -1))
        assertFalse(normal.fits(2400, 901))
        assertFalse(normal.fits(901, -1))
        assertTrue(normal.fits(901, 901))
        val toolPanel = plan(height = 1240)
        assertFalse(toolPanel.fits(901, 1240))
        assertTrue(toolPanel.fits(1240, 1240))
        assertFalse(normal.fits(1240, 901))
        assertFalse(plan(visible = false).fits(901, 901))
        assertFalse(GlassWindowPlan().fits(0, 0))
    }
}

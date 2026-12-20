package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.KeycapAppearance
import com.kingzcheung.xime.settings.KeycapStyle
import com.kingzcheung.xime.settings.KeyboardKeyConfig
import com.kingzcheung.xime.settings.KeyboardRow
import com.kingzcheung.xime.settings.KeyboardRowsLayout
import com.kingzcheung.xime.settings.KeyboardShadowConfig
import com.kingzcheung.xime.settings.KeyboardSpacingConfig
import com.kingzcheung.xime.ui.theme.GboardStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeycapVisualsTest {
    private val config = KeyboardKeyConfig(cornerRadius = 7, spacingOverrides = mapOf(
        "number" to KeyboardSpacingConfig(spacingX = 2f, cornerRadius = 5),
    ))

    @Test
    fun storedChoicesAreIndependentOfColorAndAcceptLegacyIds() {
        val old = KeycapAppearance.fromPrefs(null, -1)
        assertEquals(old, KeycapAppearance.fromPrefs("unknown", 200))
        assertTrue(resolveKeycapVisuals(old, GboardStyle.LEGACY_DYNAMIC_THEME_ID, false).rounded)
        assertTrue(resolveKeycapVisuals(old, GboardStyle.THEME_ID, false).rounded)
        val classic = resolveKeycapVisuals(old, "slate_gray", false)
        assertFalse(classic.rounded)
        assertEquals(7.dp, classic.radiusFor(config, "qwerty", false))
        assertEquals(14.dp, classic.radiusFor(config, "t9", true))
        KeycapStyle.entries.forEach { style ->
            assertEquals(style, KeycapAppearance.fromPrefs(style.id, 10).style)
        }
        val lockedClassic = KeycapAppearance(KeycapStyle.CLASSIC)
        assertFalse(resolveKeycapVisuals(lockedClassic, "dynamic", false).rounded)
        val round = resolveKeycapVisuals(KeycapAppearance(KeycapStyle.ROUND), "slate_gray", false)
        assertTrue(round.rounded)
        assertEquals(12.dp, round.radiusFor(config, "qwerty", false))
        assertEquals(5.dp, round.radiusFor(config, "number", false))
    }

    @Test
    fun styleAndRadiusOnlyChangeDrawing() {
        val shadows = KeyboardShadowConfig()
        val appearance = KeycapAppearance.fromPrefs("raised", 0)
        val raised = resolveKeycapVisuals(appearance, "pine_ink", true)
        assertEquals(0.dp, raised.radiusFor(config, "qwerty", true))
        assertTrue(raised.shadow(shadows).enabled)
        assertEquals(0, raised.shadow(shadows).shapeRadius)
        assertEquals(2f, config.spacingFor("number").first)
        val bare = resolveKeycapVisuals(KeycapAppearance(KeycapStyle.BARE), "pine_ink", false, Color.Black)
        assertFalse(bare.shadow(shadows.copy(enabled = true)).enabled)
        assertEquals(Color.Transparent, bare.letterFill(Color.Gray, Color.White))
        assertEquals(Color.Gray, bare.letterFill(Color.Gray, Color.DarkGray))
        assertEquals(Color.Gray, bare.letterFill(Color.Gray, Color.White.copy(alpha = 0.4f)))
        assertEquals(Color.Gray, bare.copy(backdrop = Color.Black.copy(alpha = 0.3f)).letterFill(Color.Gray, Color.White))
        assertEquals(Color.Gray, bare.copy(backdrop = Color.Unspecified).letterFill(Color.Gray, Color.White))
    }

    @Test
    fun crystalAutoOnlyChangesDefaultLetterFacesAndShadow() {
        val auto = resolveKeycapVisuals(KeycapAppearance(), "crystal_glass", false)
        assertTrue(auto.crystal)
        assertEquals(12.dp, auto.radiusFor(config, "qwerty", false))
        assertEquals(5.dp, auto.radiusFor(config, "number", false))
        val shadow = auto.shadow(KeyboardShadowConfig(enabled = false, elevation = 3))
        assertTrue(shadow.enabled)
        assertEquals(1, shadow.elevation)
        assertEquals(12, shadow.shapeRadius)
        assertEquals("q", auto.letterLabel("q", "Q", false, false))
        assertEquals("Q", auto.letterLabel("q", "Q", false, true))
        assertEquals("Q", auto.letterLabel("q", "Q", true, false))
        assertEquals("QW", auto.letterLabel("qw", "QW", false, false))
        assertEquals("X", auto.letterLabel("q", "X", false, false))
        assertEquals("符", auto.letterLabel("q", "符", false, false))
        val classic = resolveKeycapVisuals(KeycapAppearance(), "slate_gray", false)
        assertEquals("Q", classic.letterLabel("q", "Q", false, false))
        assertEquals(KeyStyleOverride(), classic.enterStyle(KeyStyleOverride()))
    }

    @Test
    fun crystalEnterColorsFollowThemeButNeverOverrideExplicitKeyColors() {
        val radiusOnly = KeyStyleOverride(cornerRadius = 7.dp)
        val custom = KeyStyleOverride(background = Color.Yellow, textColor = Color.Black)
        KeycapStyle.entries.forEach { style ->
            val appearance = KeycapAppearance(style, radius = 3)
            val light = resolveKeycapVisuals(appearance, "crystal_glass", false)
            val dark = resolveKeycapVisuals(appearance, "crystal_glass", true, isDark = true)
            assertEquals(style == KeycapStyle.AUTO, light.crystal)
            assertEquals(3.dp, dark.radiusFor(config, "qwerty", true))
            assertEquals(7.dp, light.enterStyle(radiusOnly).cornerRadius)
            assertEquals(Color(0xFF3578F6), light.enterStyle(radiusOnly).background)
            assertEquals(Color(0xFF2864DA), dark.enterStyle(radiusOnly).background)
            assertEquals(Color.White, light.enterStyle(radiusOnly).textColor)
            assertEquals(Color.White, dark.enterStyle(radiusOnly).textColor)
            assertEquals(custom, dark.enterStyle(custom))
        }
    }

    @Test
    fun previewAndKeyboardKeepUserRowsAndEmojiVisibility() {
        val layout = KeyboardRowsLayout(
            listOf(KeyboardRow(listOf("u", "i", "o"), width = 0.6f), KeyboardRow(listOf("emoji", "space"))),
        )
        assertEquals(layout.rows, visibleQwertyRows(layout, true))
        val filtered = visibleQwertyRows(layout, false)
        assertEquals(layout.rows.first(), filtered.first())
        assertEquals(listOf("space"), filtered.last().keys)
        assertEquals(listOf("emoji", "space"), layout.rows.last().keys)
    }
}

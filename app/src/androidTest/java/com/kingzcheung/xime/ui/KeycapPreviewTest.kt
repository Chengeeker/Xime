package com.kingzcheung.xime.ui

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.settings.KeycapAppearance
import com.kingzcheung.xime.settings.KeycapStyle
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.settings.ThemePreviewSheet
import com.kingzcheung.xime.ui.settings.ThemeSettingsContent
import com.kingzcheung.xime.ui.theme.CRYSTAL_GLASS_ID
import com.kingzcheung.xime.ui.theme.GboardStyle
import com.kingzcheung.xime.ui.theme.GlassMode
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeycapPreviewTest {
    @get:Rule val compose = createComposeRule()

    private fun captureSheet(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureKeyboard") != "true") return
        compose.waitForIdle()
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        val automation = test.uiAutomation
        compose.waitUntil(timeoutMillis = 5_000) {
            automation.rootInActiveWindow?.packageName?.toString() == context.packageName
        }
        automation.waitForIdle(120, 3_000)
        val bitmap = checkNotNull(automation.takeScreenshot())
        context.openFileOutput("$name.png", 0).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun settingsPersistOnlyTheAppliedStyleAndRadius() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val keys = listOf("keyboard_theme", SettingsPreferences.KEY_KEYCAP_STYLE, SettingsPreferences.KEY_KEYCAP_RADIUS, SettingsPreferences.KEY_GLASS_APPEARANCE, SettingsPreferences.KEY_GLASS_STRENGTH)
        val original = keys.associateWith { prefs.all[it] }
        val theme = GboardStyle.canonicalThemeId(SettingsPreferences.getKeyboardTheme(context))
        val before = SettingsPreferences.getKeycaps(context)
        val target = if (before.radius == 17) 16 else 17
        var updates = 0
        try {
            compose.setContent { XimeTheme { ThemeSettingsContent(onBack = {}, onThemeChanged = { updates++ }) } }
            compose.onNodeWithText(tr(R.string.keycaps_title)).performScrollTo().performClick()
            compose.onNodeWithText(tr(R.string.keycaps_round)).performScrollTo().performClick()
            compose.onNodeWithContentDescription(tr(R.string.keycaps_radius)).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(target.toFloat()) }
            compose.onNodeWithText("$target dp").assertIsDisplayed()
            captureSheet("keycap-settings")
            assertEquals(before, SettingsPreferences.getKeycaps(context))
            compose.onNodeWithText(tr(R.string.s_yingyong)).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(1, updates)
            val saved = KeycapAppearance(KeycapStyle.ROUND, target)
            assertEquals(saved, SettingsPreferences.getKeycaps(context))
            assertEquals(theme, SettingsPreferences.getKeyboardTheme(context))

            compose.onNodeWithText(tr(R.string.keycaps_title)).performScrollTo().performClick()
            compose.onNodeWithText(tr(R.string.keycaps_round)).performScrollTo().assertIsSelected()
            compose.onNodeWithText("$target dp").performScrollTo().assertIsDisplayed()
            compose.onAllNodes(hasText(tr(R.string.keycaps_reset))).let { nodes ->
                nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().performClick()
            }
            compose.onNodeWithText(tr(R.string.s_quxiao)).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(1, updates)
            assertEquals(saved, SettingsPreferences.getKeycaps(context))
        } finally {
            val editor = prefs.edit()
            original.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    null -> editor.remove(key)
                }
            }
            editor.commit()
        }
    }

    @Test
    fun glassPreviewChangesStrengthAndKeepsTheOldThemeUntilApply() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val keys = listOf(
            "keyboard_theme", SettingsPreferences.KEY_KEYCAP_STYLE,
            SettingsPreferences.KEY_KEYCAP_RADIUS, SettingsPreferences.KEY_GLASS_APPEARANCE, SettingsPreferences.KEY_GLASS_STRENGTH,
        )
        val original = keys.associateWith { prefs.all[it] }
        val theme = KeyboardThemes.getThemeById(CRYSTAL_GLASS_ID)
        assertEquals(CRYSTAL_GLASS_ID, theme.id)
        try {
            prefs.edit().remove(SettingsPreferences.KEY_GLASS_APPEARANCE)
                .remove(SettingsPreferences.KEY_GLASS_STRENGTH).commit()
            val baseline = keys.associateWith { prefs.all[it] }
            compose.setContent { XimeTheme { ThemeSettingsContent(onBack = {}) } }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription(theme.name))
            compose.onNodeWithContentDescription(theme.name).performScrollTo().performClick()
            compose.onNodeWithText(tr(R.string.glass_options_frosted)).performScrollTo().assertIsSelected()
            captureSheet("glass-frosted")
            compose.onNodeWithContentDescription("#158767").performScrollTo().performClick()
            compose.onNodeWithText(tr(R.string.glass_options_classic)).performScrollTo().performClick()
            captureSheet("glass-classic")
            compose.onNodeWithText(tr(R.string.glass_mix)).performScrollTo().performClick()
            compose.onNodeWithContentDescription(tr(R.string.glass_red)).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(34f) }
            compose.onNodeWithText("#228767").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(tr(R.string.glass_collapse)).performScrollTo().performClick()
            compose.onNodeWithText(tr(R.string.glass_options_custom)).performScrollTo().performClick()
            compose.onNodeWithContentDescription(tr(R.string.glass_options_refraction)).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(126f) }
            compose.onNodeWithText("126%").performScrollTo().assertIsDisplayed()
            captureSheet("glass-optics")
            compose.onNodeWithContentDescription(tr(R.string.glass_strength)).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
            compose.onAllNodes(hasText("80%")).let { nodes -> nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().assertIsDisplayed() }
            captureSheet("glass-light")
            compose.onNode(hasText(tr(R.string.s_shense)) and androidx.compose.ui.test.isSelectable()).apply {
                if (!isDisplayed()) performScrollTo()
                performClick()
            }
            compose.waitForIdle()
            captureSheet("glass-dark")
            assertEquals(baseline, keys.associateWith { prefs.all[it] })
            compose.onNodeWithText(tr(R.string.s_yingyong)).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(CRYSTAL_GLASS_ID, SettingsPreferences.getKeyboardTheme(context))
            assertEquals(80, SettingsPreferences.getGlassStrength(context))
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(tr(R.string.keycaps_title)))
            compose.onNodeWithText(tr(R.string.keycaps_title)).performScrollTo().performClick()
            val saved = SettingsPreferences.getGlassAppearance(context)
            assertEquals(GlassMode.CUSTOM, saved.mode)
            assertEquals(0x228767, saved.accent)
            assertEquals(126, saved.custom.refraction)
            assertEquals(saved, KeyboardThemes.glassAppearance)
            compose.onNodeWithText("#228767").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(tr(R.string.glass_options_custom)).performScrollTo().assertIsSelected()
            compose.onNodeWithText(tr(R.string.glass_options_classic)).performScrollTo().performClick()
            compose.onNodeWithContentDescription(tr(R.string.glass_strength)).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
            compose.onNodeWithText(tr(R.string.glass_local)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(tr(R.string.s_quxiao)).performClick()
            compose.waitForIdle()
            assertEquals(80, SettingsPreferences.getGlassStrength(context))
            assertEquals(saved, SettingsPreferences.getGlassAppearance(context))
        } finally {
            val editor = prefs.edit()
            original.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    null -> editor.remove(key)
                }
            }
            editor.commit()
        }
    }

    @Test
    fun darkPageAndStyleArePreviewOnlyUntilApply() {
        var applied: KeycapAppearance? = null
        compose.setContent {
            XimeTheme {
                ThemePreviewSheet(
                    theme = KeyboardThemes.getThemeById("frost_mist"),
                    initialKeycaps = KeycapAppearance(),
                    darkMode = 0,
                    onApply = { choice, _, _ -> applied = choice },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText(tr(R.string.s_qianse)).assertIsSelected()
        compose.onNodeWithContentDescription(tr(R.string.keycaps_qwerty)).assertIsDisplayed()
            .performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText(tr(R.string.s_shense)).assertIsSelected()
        compose.onNodeWithText(tr(R.string.keycaps_raised)).performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertNull(applied) }
        captureSheet("keycap-sheet")
        compose.onNodeWithText(tr(R.string.s_yingyong)).performClick()
        compose.runOnIdle { assertEquals(KeycapAppearance(KeycapStyle.RAISED), applied) }
    }

    @Test
    fun cancelLeavesTheStoredChoiceAlone() {
        var applied: KeycapAppearance? = null
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            XimeTheme {
                if (open) ThemePreviewSheet(
                    theme = KeyboardThemes.getThemeById("pine_ink"),
                    initialKeycaps = KeycapAppearance(KeycapStyle.ROUND, 18),
                    darkMode = 1,
                    onApply = { choice, _, _ -> applied = choice },
                    onDismiss = { open = false },
                )
            }
        }
        compose.onNodeWithText(tr(R.string.s_shense)).assertIsSelected()
        compose.onNodeWithText(tr(R.string.keycaps_round)).performScrollTo().assertIsSelected()
        compose.onNodeWithText(tr(R.string.keycaps_bare)).performScrollTo().performClick()
        compose.onNodeWithText(tr(R.string.s_quxiao)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr(R.string.keycaps_title)).assertDoesNotExist()
        compose.runOnIdle { assertNull(applied) }
    }
}

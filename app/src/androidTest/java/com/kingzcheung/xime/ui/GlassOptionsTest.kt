package com.kingzcheung.xime.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.ui.settings.GlassOptions
import com.kingzcheung.xime.ui.theme.GlassAppearance
import com.kingzcheung.xime.ui.theme.GlassMode
import com.kingzcheung.xime.ui.theme.GlassPreset
import com.kingzcheung.xime.ui.theme.LucentGlass
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlassOptionsTest {
    @get:Rule val compose = createComposeRule()
    private var draft by mutableStateOf(GlassAppearance())

    private fun show(initial: GlassAppearance = GlassAppearance()) {
        draft = initial
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GlassOptions(draft) { draft = it }
                }
            }
        }
    }

    private fun button(id: Int) = compose.onNodeWithText(tr(id))

    private fun adjust(label: Int, amount: Float) {
        compose.onNodeWithContentDescription(tr(label)).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(amount) }
    }

    private fun namePreset(name: String) {
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.SetText) {
            it(AnnotatedString(name))
        }
    }

    @Test
    fun modesHideOpticsButRetainTheCustomDraft() {
        show()
        button(R.string.glass_options_frosted).assertIsSelected()
        compose.onNodeWithContentDescription(tr(R.string.glass_options_blur)).assertDoesNotExist()
        button(R.string.glass_options_classic).performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(GlassMode.CLASSIC, draft.mode) }
        button(R.string.glass_options_custom).performScrollTo().performClick().assertIsSelected()
        adjust(R.string.glass_options_refraction, 122f)
        adjust(R.string.glass_options_dispersion, 175f)
        adjust(R.string.glass_options_blur, 7.5f)
        adjust(R.string.glass_options_highlight, 130f)
        val custom = LucentGlass(122, 175, 7.5f, 130)
        compose.runOnIdle { assertEquals(custom, draft.custom) }
        button(R.string.glass_options_frosted).performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription(tr(R.string.glass_options_blur)).assertDoesNotExist()
        button(R.string.glass_options_custom).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(custom, draft.custom) }
        button(R.string.glass_options_reset).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(LucentGlass(), draft.custom) }
    }

    @Test
    fun saveSelectOverwriteAndDeleteRequireExplicitConfirmation() {
        show(GlassAppearance(mode = GlassMode.CUSTOM))
        val name = "test-1"
        val saved = LucentGlass(blur = 4.5f)
        adjust(R.string.glass_options_blur, saved.blur)
        button(R.string.glass_options_save).performScrollTo().performClick()
        button(R.string.s_baocun).assertIsNotEnabled()
        namePreset(" $name ")
        button(R.string.s_baocun).performClick()
        compose.runOnIdle { assertEquals(listOf(GlassPreset(name, saved)), draft.presets) }
        button(R.string.glass_options_reset).performScrollTo().performClick()
        button(R.string.glass_options_presets).performScrollTo().performClick()
        compose.onNodeWithText(name).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(saved, draft.custom) }

        val changed = saved.copy(highlight = 51)
        adjust(R.string.glass_options_highlight, 51f)
        button(R.string.glass_options_save).performScrollTo().performClick()
        namePreset(name)
        button(R.string.glass_options_replace).performClick()
        button(R.string.glass_options_overwrite).assertExists()
        button(R.string.s_quxiao).performClick()
        compose.runOnIdle { assertEquals(saved, draft.presets.single().glass) }
        button(R.string.glass_options_replace).performClick()
        button(R.string.glass_options_overwrite).assertExists()
        button(R.string.glass_options_replace).performClick()
        compose.runOnIdle { assertEquals(listOf(GlassPreset(name, changed)), draft.presets) }

        button(R.string.glass_options_presets).performScrollTo().performClick()
        val remove = compose.onNodeWithContentDescription(tr(R.string.glass_options_remove_name, name))
        remove.performScrollTo().performClick()
        button(R.string.s_quxiao).performClick()
        compose.runOnIdle { assertEquals(1, draft.presets.size) }
        remove.performScrollTo().performClick()
        button(R.string.s_shanchu).performClick()
        compose.runOnIdle {
            assertEquals(0, draft.presets.size)
            assertEquals(changed, draft.custom)
        }
    }

    @Test
    fun fullPresetListCanReplaceButCannotAppend() {
        val presets = List(GlassPreset.MAX_COUNT) { GlassPreset("test-$it", LucentGlass(blur = 4f)) }
        show(GlassAppearance(mode = GlassMode.CUSTOM, presets = presets))
        button(R.string.glass_options_save).performScrollTo().performClick()
        namePreset("new")
        button(R.string.s_baocun).assertIsNotEnabled()
        namePreset(presets.first().name)
        button(R.string.glass_options_replace).performClick()
        button(R.string.glass_options_overwrite).assertExists()
        button(R.string.glass_options_replace).performClick()
        compose.runOnIdle {
            assertEquals(GlassPreset.MAX_COUNT, draft.presets.size)
            assertEquals(LucentGlass(), draft.presets.first().glass)
            assertEquals(presets.drop(1), draft.presets.drop(1))
        }
    }
}

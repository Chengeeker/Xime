package com.kingzcheung.xime.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.settings.KeycapAppearance
import com.kingzcheung.xime.settings.KeycapStyle
import com.kingzcheung.xime.ui.isTablet
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardLayout
import com.kingzcheung.xime.ui.keyboard.ProvideKeycaps
import com.kingzcheung.xime.ui.theme.CRYSTAL_GLASS_ID
import com.kingzcheung.xime.ui.theme.GlassAppearance
import com.kingzcheung.xime.ui.theme.GlassMode
import com.kingzcheung.xime.ui.theme.LucentGlass
import com.kingzcheung.xime.ui.theme.keyboardSurface
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeycapRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun customOpticsChangePixelsInBothLocalAndTranslucentLayers() {
        var lens by mutableStateOf(LucentGlass(0, 0, 0f, 0))
        var opacity by mutableStateOf(1f)
        compose.setContent {
            Box(
                Modifier.fillMaxWidth().height(184.dp).testTag("surface")
                    .keyboardSurface(CRYSTAL_GLASS_ID, false, opacity, 18,
                        appearance = GlassAppearance(mode = GlassMode.CUSTOM, custom = lens)),
            )
        }
        val surface = compose.onNodeWithTag("surface")
        fun snapshot(config: LucentGlass): Bitmap {
            compose.runOnIdle { lens = config }
            compose.waitForIdle()
            return surface.captureToImage().asAndroidBitmap()
        }
        val base = LucentGlass(refraction = 120, dispersion = 0, blur = 0f, highlight = 0)
        for (alpha in listOf(1f, 0.56f)) {
            compose.runOnIdle { opacity = alpha }
            val reference = snapshot(base)
            for (setting in listOf(
                base.copy(refraction = 0),
                base.copy(dispersion = 220),
                base.copy(blur = 16f),
                base.copy(highlight = 175),
            )) {
                assertFalse("$alpha $setting", reference.sameAs(snapshot(setting)))
            }
        }
    }

    @Test
    fun letterOnlyCommitsToItsOriginalEditorAndNeverAfterCursorDrag() {
        val presses = mutableListOf<String>()
        var owner = 0L
        var qPosition = 0.055f
        compose.setContent {
            qPosition = if (isTablet()) 0.14f else 0.055f
            XimeTheme {
                KeyboardLayout(
                    onKeyPress = { presses.add(it) },
                    viewModel = viewModel(),
                    callbacks = KeyboardCallbacks(
                        onKeyPress = { key, _ -> presses.add(key) },
                        onCandidateSelect = {},
                        currentEditorId = { owner },
                    ),
                    uiState = KeyboardUiState(currentSchemaId = "rime_frost", schemaName = "拼音"),
                    isAsciiMode = false,
                    modifier = Modifier.fillMaxWidth().height(230.dp).testTag("keys"),
                )
            }
        }
        val keys = compose.onNodeWithTag("keys")
        keys.performTouchInput { down(percentOffset(qPosition, 0.13f)) }
        compose.runOnIdle { owner++ }
        keys.performTouchInput { up() }
        compose.runOnIdle { assertEquals(emptyList<String>(), presses) }
        keys.performTouchInput {
            val start = percentOffset(qPosition, 0.13f)
            down(start)
            moveTo(start + Offset(72.dp.toPx(), 0f))
            moveTo(start + Offset(98.dp.toPx(), 0f))
            moveTo(start + Offset(4.dp.toPx(), 0f))
            up()
        }
        compose.runOnIdle { assertEquals(emptyList<String>(), presses) }
        keys.performTouchInput { click(percentOffset(qPosition, 0.13f)) }
        compose.runOnIdle { assertEquals(1, presses.size) }
    }

    @Test
    fun stylesChangeRealKeysWithoutMovingTheirTouchTargets() {
        val presses = mutableListOf<String>()
        var current by mutableStateOf(KeycapAppearance())
        var themeId by mutableStateOf("frost_mist")
        var dark by mutableStateOf(false)
        var glass by mutableStateOf(GlassAppearance())
        var qPosition = 0.055f
        val test = InstrumentationRegistry.getInstrumentation()
        val saveEvidence = InstrumentationRegistry.getArguments().getString("captureKeyboard") == "true"
        compose.setContent {
            qPosition = if (isTablet()) 0.14f else 0.055f
            XimeTheme(darkTheme = dark, themeId = themeId) {
                ProvideKeycaps(themeId, dark, current, glass = themeId == CRYSTAL_GLASS_ID, accent = glass.accent) {
                    Box(
                        Modifier.fillMaxWidth().height(244.dp).testTag("keyboard")
                            .keyboardSurface(themeId, dark, 1f, 0, appearance = glass),
                    ) {
                        KeyboardLayout(
                            onKeyPress = { presses.add(it) },
                            viewModel = viewModel(),
                            callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                            uiState = KeyboardUiState(
                                themeId = themeId, isDarkTheme = dark, schemaName = "白霜拼音",
                                enterKeyText = "搜索", isSttEnabled = true,
                            ),
                            isAsciiMode = false,
                        )
                    }
                }
            }
        }
        val keyboard = compose.onNodeWithTag("keyboard")
        var reference: Bitmap? = null
        listOf(
            Triple("frost_mist", false, KeycapAppearance(KeycapStyle.CLASSIC)),
            Triple("frost_mist", false, KeycapAppearance(KeycapStyle.RAISED)),
            Triple("frost_mist", false, KeycapAppearance(KeycapStyle.ROUND)),
            Triple("frost_mist", false, KeycapAppearance(KeycapStyle.BARE)),
            Triple("frost_mist", false, KeycapAppearance(KeycapStyle.CLASSIC, 20)),
            Triple("pine_ink", true, KeycapAppearance(KeycapStyle.BARE)),
            Triple("amber_paper", false, KeycapAppearance(KeycapStyle.RAISED)),
            Triple("frost_mist", true, KeycapAppearance(KeycapStyle.ROUND)),
            Triple(CRYSTAL_GLASS_ID, false, KeycapAppearance()),
            Triple(CRYSTAL_GLASS_ID, true, KeycapAppearance()),
            Triple(CRYSTAL_GLASS_ID, false, KeycapAppearance()),
            Triple(CRYSTAL_GLASS_ID, true, KeycapAppearance()),
        ).forEachIndexed { index, (id, night, keycaps) ->
            val next = when (index) {
                10 -> GlassAppearance(mode = GlassMode.CLASSIC, accent = 0x158767)
                11 -> GlassAppearance(mode = GlassMode.CUSTOM, accent = 0xA25BE8, custom = LucentGlass(140, 195, 4f, 160))
                else -> GlassAppearance()
            }
            compose.runOnIdle {
                current = keycaps
                dark = night
                glass = next
                themeId = id
            }
            val bitmap = keyboard.captureToImage().asAndroidBitmap()
            if (saveEvidence) {
                test.targetContext.openFileOutput("keycaps-$index.png", 0).use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            if (index == 0) reference = bitmap else assertFalse("$id $keycaps", bitmap.sameAs(reference))
            keyboard.performTouchInput { click(percentOffset(qPosition, 0.13f)) }
            compose.runOnIdle {
                assertEquals(index + 1, presses.size)
                assertEquals(presses.first(), presses.last())
            }
        }
    }
}

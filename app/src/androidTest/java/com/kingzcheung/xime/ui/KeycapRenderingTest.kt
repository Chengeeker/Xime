package com.kingzcheung.xime.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardLayout
import com.kingzcheung.xime.ui.keyboard.ProvideKeycaps
import com.kingzcheung.xime.ui.theme.CRYSTAL_GLASS_ID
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
    fun stylesChangeRealKeysWithoutMovingTheirTouchTargets() {
        val presses = mutableListOf<String>()
        var current by mutableStateOf(KeycapAppearance())
        var themeId by mutableStateOf("frost_mist")
        var dark by mutableStateOf(false)
        val test = InstrumentationRegistry.getInstrumentation()
        val saveEvidence = InstrumentationRegistry.getArguments().getString("captureKeyboard") == "true"
        compose.setContent {
            XimeTheme(darkTheme = dark, themeId = themeId) {
                ProvideKeycaps(themeId, dark, current, glass = themeId == CRYSTAL_GLASS_ID) {
                    Box(
                        Modifier.fillMaxWidth().height(244.dp).testTag("keyboard")
                            .keyboardSurface(themeId, dark, 1f, 0),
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
        ).forEachIndexed { index, (id, night, keycaps) ->
            compose.runOnIdle {
                current = keycaps
                dark = night
                themeId = id
            }
            val bitmap = keyboard.captureToImage().asAndroidBitmap()
            if (saveEvidence) {
                test.targetContext.openFileOutput("keycaps-$index.png", 0).use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            if (index == 0) reference = bitmap else assertFalse("$id $keycaps", bitmap.sameAs(reference))
            keyboard.performTouchInput { click(percentOffset(0.055f, 0.13f)) }
            compose.runOnIdle {
                assertEquals(index + 1, presses.size)
                assertEquals(presses.first(), presses.last())
            }
        }
    }
}

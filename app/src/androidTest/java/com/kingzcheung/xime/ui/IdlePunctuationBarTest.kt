package com.kingzcheung.xime.ui

import android.graphics.Bitmap
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.keyboard.ToolbarButtonItem
import com.kingzcheung.xime.ui.keyboard.CandidateBar
import com.kingzcheung.xime.ui.keyboard.CandidateBarCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidateBarState
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.pairedPunctuation
import com.kingzcheung.xime.ui.keyboard.positionInsidePunctuation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IdlePunctuationBarTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun onlyFreeSpaceIsUsedAndScrollingDoesNotCommit() {
        val enabled = mutableStateOf(false)
        val crowded = mutableStateOf(false)
        val session = mutableStateOf(1L)
        val state = mutableStateOf<CandidateBarState>(CandidateBarState.Idle)
        val commits = mutableListOf<String>()
        val password = ToolbarAction(ToolbarButtonItem.Builtin(ToolbarButton.PASSWORDS)) {}
        compose.setContent {
            CandidateBar(
                modifier = Modifier.width(320.dp),
                state = state.value,
                toolbarActions = if (crowded.value) {
                    listOf(password) + ToolbarButton.entries.take(6).map {
                        ToolbarAction(ToolbarButtonItem.Builtin(it)) {}
                    }
                } else listOf(password),
                visuals = CandidateBarVisuals(Color.White, Color.Black, Color.Gray),
                callbacks = CandidateBarCallbacks(
                    onCandidateSelect = {},
                    idlePunctuationSession = session.value,
                    onHideKeyboard = {},
                    onIdlePunctuation = if (enabled.value) ({ text -> commits.add(text) }) else null,
                ),
            )
        }
        val button = compose.onNodeWithContentDescription(ToolbarButton.PASSWORDS.label)
        val bounds = button.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("，").assertDoesNotExist()
        compose.runOnIdle { enabled.value = true }
        val comma = compose.onNodeWithText("，")
        comma.assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("captureKeyboard") == "true") {
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            InstrumentationRegistry.getInstrumentation().targetContext.openFileOutput("punctuation.png", 0).use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        comma.performTouchInput { down(center) }
        compose.runOnIdle { session.value++ }
        compose.waitForIdle()
        comma.performTouchInput { up() }
        compose.runOnIdle { assertEquals(emptyList<String>(), commits) }
        comma.performTouchInput { click() }
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("，")))
            .performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(bounds, button.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle {
            assertEquals(listOf("，"), commits)
            crowded.value = true
        }
        compose.onNodeWithText("，").assertDoesNotExist()
        button.assertIsDisplayed()
        compose.runOnIdle {
            crowded.value = false
            state.value = CandidateBarState.ChineseCandidates(listOf("标点"), inputText = "bd")
        }
        compose.onNodeWithText("标点").assertIsDisplayed()
        compose.onNodeWithText("，").assertDoesNotExist()
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun pairedSymbolsOnlyMoveInsideTheVerifiedPair() {
        compose.runOnIdle {
            val field = EditText(InstrumentationRegistry.getInstrumentation().targetContext)
            val input = requireNotNull(field.onCreateInputConnection(EditorInfo()))
            for (pair in pairedPunctuation) {
                field.setText("之前选中之后")
                field.setSelection(2, 4)
                assertTrue(input.commitText(pair, 1))
                assertTrue(input.positionInsidePunctuation(pair))
                assertEquals(3, field.selectionStart)
                assertTrue(input.commitText("中", 1))
                assertEquals("之前" + pair[0] + "中" + pair[1] + "之后", field.text.toString())
                assertTrue(!input.positionInsidePunctuation(pair))
                assertEquals(4, field.selectionStart)
            }
            input.closeConnection()
        }
    }
}

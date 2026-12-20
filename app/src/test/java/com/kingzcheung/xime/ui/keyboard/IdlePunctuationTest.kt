package com.kingzcheung.xime.ui.keyboard

import android.text.InputType
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import com.kingzcheung.xime.service.CandidateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdlePunctuationTest {
    private val main = KeyboardPage.Main(MainType.FULL)

    private fun visible(
        page: KeyboardPage = main,
        layout: KeyboardLayoutState = KeyboardLayoutState.Chinese,
        candidates: CandidateState = CandidateState(),
        ascii: Boolean = false,
        occupied: Boolean = false,
    ) = canUseIdlePunctuation(page, layout, candidates, ascii, occupied)

    @Test
    fun onlyIdleChineseFullKeyboardUsesFreeSpace() {
        assertTrue(visible())
        assertFalse(visible(ascii = true))
        assertFalse(visible(occupied = true))
        assertFalse(visible(KeyboardPage.Main(MainType.HANDWRITING)))
        assertFalse(visible(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL)))
        assertFalse(visible(KeyboardPage.Overlay(OverlayRoute.Passwords, emptyList(), main)))
        assertFalse(visible(layout = KeyboardLayoutState.English))
        assertFalse(visible(layout = KeyboardLayoutState.T9Pinyin))
    }

    @Test
    fun emptyCandidateListDoesNotAlwaysMeanIdle() {
        listOf(
            CandidateState(isComposing = true),
            CandidateState(inputText = "u"),
            CandidateState(preeditText = "ul"),
            CandidateState(candidates = listOf("双")),
            CandidateState(associationCandidates = listOf("拼")),
            CandidateState(isShowingRecentClipboard = true),
            CandidateState(pendingEnglishText = "u"),
        ).forEach { assertFalse(visible(candidates = it)) }
    }

    @Test
    fun onlyRegularNonPrivateTextFieldsAreEligible() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(isPunctuationEditor(text, restricted = false, sensitive = false))
        assertTrue(isPunctuationEditor(text or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, false, false))
        assertFalse(isPunctuationEditor(null, false, false))
        assertFalse(isPunctuationEditor(text, true, false))
        assertFalse(isPunctuationEditor(text, false, true))
        assertFalse(isPunctuationEditor(InputType.TYPE_CLASS_NUMBER, false, false))
        assertFalse(isPunctuationEditor(text or InputType.TYPE_TEXT_VARIATION_PASSWORD, false, false))
        assertFalse(isPunctuationEditor(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, false, false))
    }

    @Test
    fun eachPairHasASingleClosingCharacter() {
        assertEquals(idlePunctuation.size, idlePunctuation.distinct().size)
        assertTrue(idlePunctuation.containsAll(listOf("，", "。", "？", "！", "、", "：", "；", "…", "～", "@")))
        assertTrue(idlePunctuation.containsAll(pairedPunctuation))
        assertTrue(pairedPunctuation.all { it.length == 2 && it.none { ch -> ch.code in 0xd800..0xdfff } })
    }
}

package com.kingzcheung.xime.ui.keyboard

import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.service.CandidateState

internal val pairedPunctuation = setOf("（）", "《》", "“”", "【】")
internal val idlePunctuation = listOf("，", "。", "？", "！", "、", "：", "；", "…", "～", "@") + pairedPunctuation

internal fun isPunctuationEditor(inputType: Int?, restricted: Boolean, sensitive: Boolean): Boolean {
    if (inputType == null || restricted || sensitive ||
        (inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT
    ) return false
    return when (inputType and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
        InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        InputType.TYPE_TEXT_VARIATION_FILTER -> true
        else -> false
    }
}

internal fun canUseIdlePunctuation(
    page: KeyboardPage,
    layout: KeyboardLayoutState,
    candidates: CandidateState,
    ascii: Boolean,
    occupied: Boolean,
): Boolean = !ascii && !occupied &&
    page is KeyboardPage.Main && page.type == MainType.FULL && layout == KeyboardLayoutState.Chinese &&
    !candidates.isComposing && candidates.preeditText.isEmpty() && candidates.inputText.isEmpty() &&
    candidates.candidates.isEmpty() && candidates.associationCandidates.isEmpty() &&
    candidates.pendingEnglishText.isEmpty() && !candidates.isShowingRecentClipboard

/** 只检查紧邻光标的一对，并且始终操作落字时的连接。 */
internal fun InputConnection.positionInsidePunctuation(text: String): Boolean {
    if (text !in pairedPunctuation) return false
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val around = getSurroundingText(text.length, 0, 0) ?: return false
            val end = around.selectionStart
            if (end != around.selectionEnd || end !in text.length..around.text.length ||
                around.text.subSequence(end - text.length, end).toString() != text
            ) return false
            if (around.offset >= 0) {
                val target = around.offset + end - 1
                if (setSelection(target, target)) return true
            }
        } else if (getTextBeforeCursor(text.length, 0)?.toString() != text) {
            return false
        }
        val sent = sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT)) && sent
    }.getOrDefault(false)
}

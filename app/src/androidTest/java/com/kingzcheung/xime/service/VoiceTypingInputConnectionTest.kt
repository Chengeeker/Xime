package com.kingzcheung.xime.service

import android.content.Context
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.annotation.UiThreadTest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.speech.RecognitionState
import com.kingzcheung.xime.speech.SpeechRecognitionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 真实 EditText 与 InputConnection。仅注入识别回调，不启动录音或加载语音后端。 */
@RunWith(AndroidJUnit4::class)
class VoiceTypingInputConnectionTest {
    private class Session {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private var state = InputUIState(isVoiceMode = true, voiceSticky = true)
        var editor = newEditor("开头")
        var connection = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
        var completions = 0
        var composing = false
        val handler = VoiceRecognitionHandler(
            context = InstrumentationRegistry.getInstrumentation().context,
            getState = { state },
            onStateChanged = { state = it },
            getInputConnection = { connection },
            onVoiceComplete = { completions++ },
            onComposingWritten = { composing = true },
            onComposingFinished = { composing = false },
        )

        // Android 测试没有 Mockito。只建立已开启会话的初始条件，收尾和接管均调用生产方法。
        private val type = VoiceRecognitionHandler::class.java
        init {
            type.getDeclaredField("speechRecognitionManager").apply {
                isAccessible = true
                set(handler, SpeechRecognitionManager(context))
            }
            type.getDeclaredField("sessionAbandoned").apply {
                isAccessible = true
                setBoolean(handler, false)
            }
        }

        fun newEditor(prefix: String) = EditText(context).apply {
            setText(prefix)
            setSelection(prefix.length)
        }

        fun partial(text: String) = deliver("handlePartialResult", text)
        fun finalText(text: String) = deliver("handleSpeechResult", text)

        private fun deliver(name: String, value: Any) {
            type.getDeclaredMethod(name, value.javaClass).apply {
                isAccessible = true
                invoke(handler, value)
            }
        }

        fun lateResults() {
            repeat(2) {
                deliver("handleSpeechStateChange", RecognitionState.LISTENING)
                partial("迟到的中间结果")
                finalText("迟到的改写。")
            }
        }

        fun assertText(expected: String) {
            assertEquals(expected, editor.text.toString())
            assertEquals(expected.length, editor.selectionStart)
            assertEquals(expected.length, editor.selectionEnd)
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.editableText))
            assertTrue(!composing)
        }
    }

    private fun withSession(block: Session.() -> Unit) {
        val session = Session()
        try {
            session.block()
        } finally {
            session.handler.release()
        }
    }

    @Test
    @UiThreadTest
    fun typingTakesOverListeningAndFinishing() {
        for (released in listOf(false, true)) withSession {
            partial("你好。")
            assertTrue(composing)
            assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.editableText))
            if (released) handler.finishRecognition()
            handler.takeOverForTyping()
            assertText("开头你好。")
            assertTrue(connection.commitText("abc", 1))
            lateResults()
            assertText("开头你好。abc")
            assertEquals(1, completions)
        }
    }

    @Test
    @UiThreadTest
    fun shortUtteranceCannotAppendAfterTyping() = withSession {
        handler.finishRecognition()
        handler.takeOverForTyping()
        assertTrue(connection.commitText("abc", 1))
        lateResults()
        assertText("开头abc")
        assertEquals(1, completions)
    }

    @Test
    @UiThreadTest
    fun shortUtteranceCannotWriteIntoNextEditor() = withSession {
        handler.finishRecognition()
        val old = editor
        handler.abandonSession()
        editor = newEditor("另一框")
        connection = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
        lateResults()
        assertText("另一框")
        assertEquals("开头", old.text.toString())
        assertEquals(1, completions)
    }

    @Test
    @UiThreadTest
    fun releaseWithoutTypingKeepsTheCompleteSentenceOnce() = withSession {
        partial("今天")
        handler.finishRecognition()
        finalText("今天天气好。")
        lateResults()
        assertText("开头今天天气好。")
        assertEquals(1, completions)
    }
}

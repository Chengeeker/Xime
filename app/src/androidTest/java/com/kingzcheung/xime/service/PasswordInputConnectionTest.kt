package com.kingzcheung.xime.service

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Process
import android.text.InputType
import android.view.Display
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputBinding
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.correction.KeyTapLogger
import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.rime.RimeComposition
import com.kingzcheung.xime.settings.DictionaryPackManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在隔离测试进程内绑定真实编辑连接，不启动系统 IME 窗口、切换默认输入法或录音。 */
@RunWith(AndroidJUnit4::class)
class PasswordInputConnectionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private class Field(context: Context, type: Int) {
        val info = EditorInfo().apply { packageName = context.packageName }
        val view = EditText(context).apply {
            inputType = type
            showSoftInputOnFocus = false
            setText("")
        }
        val connection = requireNotNull(view.onCreateInputConnection(info))

        fun assertValue(value: String) {
            assertEquals(value, view.text.toString())
            assertEquals(value.length, view.selectionStart)
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(view.editableText))
        }
    }

    private class Fixture(val context: Context) {
        val service = XimeInputMethodService()
        private val previousCapture = KeyTapLogger.editorAllowsCapture
        private val verbose = SettingsPreferences.isVerboseLoggingEnabled(context)
        private val binder = service.onCreateInputMethodInterface()
        private var bound = false

        fun attach() {
            val display = requireNotNull(context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY))
            // 仅调用应用声明的 protected 方法。组件未由系统启动，不调用 onCreate。
            XimeInputMethodService::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }
                .invoke(service, context.createDisplayContext(display))
        }

        fun connect(field: Field) {
            if (bound) binder.unbindInput()
            binder.bindInput(InputBinding(field.connection, Binder(), Process.myUid(), Process.myPid()))
            bound = true
            assertSame(field.connection, service.currentInputConnection)
            service.onStartInput(field.info, false)
        }

        fun bind(field: Field) {
            connect(field)
            assertTrue(service.passwordEditor)
            assertTrue(service.isSecretEditor())
            assertTrue(service.uiState.value.isAsciiMode)
            assertFalse(service.isVoiceInputEnabled(field.info))
            assertFalse(service.uiState.value.isSttEnabled)
            assertFalse(KeyTapLogger.editorAllowsCapture)
        }

        fun assertPrivate() = with(service) {
            assertTrue(uiState.value.isAsciiMode)
            assertFalse(uiState.value.isVoiceMode)
            assertFalse(voiceRecognitionHandler.hasPendingSpeech)
            assertEquals("", predictionManager.lastCommittedText)
            assertEquals("", calculatorEngine.getExpression())
            assertEquals("", lastClearedText)
            assertEquals(0L, pluginEvents.sessionCommittedCharsForTest)
            assertTrue(recentClipboardItemsState.value.isEmpty())
            val state = candidateState.value
            assertFalse(state.isComposing)
            assertFalse(state.isShowingRecentClipboard)
            assertEquals("", state.inputText)
            assertEquals("", state.preeditText)
            assertEquals("", state.pendingEnglishText)
            assertTrue(state.associationCandidates.isEmpty())
            assertTrue(state.candidates.isEmpty())
        }

        fun close() {
            if (bound) binder.unbindInput()
            service.voiceRecognitionHandler.release()
            service.serviceScope.cancel()
            service.keyProcessingDispatcher.close()
            service.viewModelStore.clear()
            KeyTapLogger.changeEditor(previousCapture)
            DictionaryPackManager.setInputActive(false)
            FileLogger.setVerboseLoggingEnabled(verbose)
            service.rimeEngine.setPrivateInput(false)
            service.rimeEngine.setVerboseLogging(verbose)
        }
    }

    // 等待生产队列中前序按键（含切到主线程的提交）完成，不在主线程上等锁。
    private fun drain(fixture: Fixture) {
        val gate = CountDownLatch(1)
        onMain { fixture.service.keyRouter.postRimeJob { gate.countDown() } }
        assertTrue("按键队列未完成", gate.await(30, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
    }

    @Test
    fun privateSearchCannotCommitAfterMovingToAnotherEditor() {
        val fixture = onMain { Fixture(instrumentation.targetContext) }
        val service = fixture.service
        try {
            val search = onMain {
                fixture.attach()
                val field = Field(fixture.context, InputType.TYPE_CLASS_TEXT)
                field.info.imeOptions = field.info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                fixture.connect(field)
                assertFalse(service.passwordEditor)
                assertTrue(service.isSecretEditor())
                assertFalse(service.canUpdateUserDictionary(service.keySessionId))
                assertFalse(KeyTapLogger.editorAllowsCapture)
                field
            }
            drain(fixture)
            val next = onMain {
                val owner = service.keySessionId
                val field = Field(fixture.context, InputType.TYPE_CLASS_TEXT)
                service.dispatchKey("space")
                service.dispatchKey("newline")
                service.keyRouter.selectCandidateOrSpace(0)
                service.keyRouter.selectCandidateGlobal(0)
                service.keyRouter.postRimeJob { service.sessionController.commitFirstCandidateAndClearT9(owner) }
                fixture.connect(field)
                assertNotEquals(owner, service.keySessionId)
                assertFalse(service.isSecretEditor())
                assertFalse(service.canUpdateUserDictionary(owner))
                assertTrue(service.canUpdateUserDictionary(service.keySessionId))
                service.dispatchKey("commit_literal_digit:4")
                field
            }
            drain(fixture)
            onMain {
                search.assertValue("")
                next.assertValue("4")
                search.connection.closeConnection()
                next.connection.closeConnection()
            }
        } finally {
            onMain { fixture.close() }
        }
    }

    @Test
    fun passwordAndNumberPasswordUseOnlyTheirOwnConnection() {
        val fixture = onMain { Fixture(instrumentation.targetContext) }
        try {
            val service = fixture.service
            val text = onMain {
                fixture.attach()
                val field = Field(fixture.context, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                // 模拟上一编辑框仍有语音尾帧在途，切入密码框后必须丢弃。
                VoiceRecognitionHandler::class.java.getDeclaredField("sessionAbandoned")
                    .apply { isAccessible = true }.setBoolean(service.voiceRecognitionHandler, false)
                assertTrue(service.voiceRecognitionHandler.hasPendingSpeech)
                fixture.bind(field)
                assertFalse(service.voiceRecognitionHandler.hasPendingSpeech)
                service.keyRouter.handleKeyPress("a", true)
                service.dispatchKey("b")
                service.dispatchKey("space")
                service.dispatchKey("ime_switch")
                service.dispatchKey("7")
                field
            }
            drain(fixture)
            onMain {
                text.assertValue("Ab 7")
                fixture.assertPrivate()
            }

            val number = onMain {
                val field = Field(fixture.context, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
                // 同一主线程帧内换框，前一框排队的数字绝不能写入后一框。
                service.dispatchKey("8")
                fixture.bind(field)
                service.dispatchKey("ime_switch_panel")
                service.dispatchKey("2")
                service.dispatchKey("commit_literal_digit:5")
                assertTrue(service.onKeyDown(KeyEvent.KEYCODE_3, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_3)))
                field
            }
            drain(fixture)
            onMain {
                text.assertValue("Ab 7")
                number.assertValue("253")
                fixture.assertPrivate()
                // 模拟切框前的候选结果、语音尾帧已到主线程；不启动实际识别器。
                service.sessionController.applyComposition(
                    RimeComposition("ni", "ni", "", arrayOf(RimeCandidate("你", "")), false, false, false)
                )
                for (name in listOf("handlePartialResult", "handleSpeechResult")) {
                    VoiceRecognitionHandler::class.java.getDeclaredMethod(name, String::class.java)
                        .apply { isAccessible = true }.invoke(service.voiceRecognitionHandler, "9")
                }
                number.assertValue("253")
                fixture.assertPrivate()
                service.dispatchKey("clear_all")
                service.dispatchKey("undo_clear")
            }
            drain(fixture)
            onMain {
                number.assertValue("")
                fixture.assertPrivate()
                text.connection.closeConnection()
                number.connection.closeConnection()
            }
        } finally {
            onMain { fixture.close() }
        }
    }
}

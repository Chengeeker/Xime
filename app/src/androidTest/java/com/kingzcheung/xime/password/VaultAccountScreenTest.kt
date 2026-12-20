package com.kingzcheung.xime.password

import android.graphics.Bitmap
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.kingzcheung.xime.ui.settings.PasswordSettingsContent
import com.kingzcheung.xime.ui.settings.VaultAccountSummary
import com.kingzcheung.xime.ui.theme.XimeTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultAccountScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun preview(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureKeyboard") != "true") return
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        instrumentation.targetContext.openFileOutput("vault-$name.png", 0).use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun generatorIsAccessibleFromSettingsBeforeSignIn() {
        assumeFalse(BitwardenVaultRepository.status(instrumentation.targetContext).configured)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent { XimeTheme(darkTheme = false, themeId = "lavender_purple") { PasswordSettingsContent {} } }
        compose.onNodeWithText("打开密码库").assertIsDisplayed()
        compose.onNodeWithText("验证码").assertIsDisplayed()
        compose.runOnIdle {
            val window = compose.activity.window
            assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, window.decorView.importantForAutofill)
        }
        try {
            compose.onNodeWithText("密码生成器").performTouchInput { click() }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("重新生成")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithText("用于新增登录条目").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText("重新生成").performScrollTo().performClick()
            assertFalse(BitwardenVaultRepository.status(instrumentation.targetContext).configured)
        } finally {
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<BitwardenVaultActivity>().forEach { it.finish() }
            }
        }
    }

    @Test fun doneAndButtonSubmitOnceAndClearTheUnlockField() {
        val attempts = mutableListOf<String>()
        var cancelled = false
        compose.setContent {
            XimeTheme(darkTheme = true, themeId = "lavender_purple") {
                Surface(color = MaterialTheme.colorScheme.background) {
                    LockedVault(true, false, PaddingValues(16.dp), { attempts.add(it) }, { cancelled = true },
                        credentialRequest = true, account = "example@example.test")
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        val button = compose.onNodeWithText("解锁并继续")
        button.performScrollTo().assertIsNotEnabled()
        preview("provider")
        field.performTextInput("first")
        field.performImeAction()
        button.performScrollTo().assertIsNotEnabled()
        field.performTextInput("second")
        button.performScrollTo().performClick()
        button.assertIsNotEnabled()
        compose.onNodeWithText("取消").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(cancelled)
            assertEquals(listOf("first", "second"), attempts)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun systemUnlockRequestsNoLearningAndPasswordInput() {
        var info: EditorInfo? = null
        compose.setContent {
            InterceptPlatformTextInput(interceptor = { request, _ ->
                info = EditorInfo().also { request.createInputConnection(it) }
                awaitCancellation()
            }) { LockedVault(true, false, PaddingValues(16.dp), {}, {}, credentialRequest = true) }
        }
        compose.onNode(hasSetTextAction()).performScrollTo().performClick()
        compose.waitUntil(5000) { info != null }
        compose.runOnIdle {
            assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, info!!.inputType and InputType.TYPE_MASK_VARIATION)
            assertTrue(info!!.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
            assertEquals(EditorInfo.IME_ACTION_DONE, info!!.imeOptions and EditorInfo.IME_MASK_ACTION)
        }
    }

    @Test fun largeFontKeepsSyncAndCountsSeparate() {
        compose.setContent {
            XimeTheme(darkTheme = false, themeId = "lavender_purple") {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                    VaultCard {
                        VaultAccountSummary(BitwardenVaultStatus(
                            email = "long-example-account@example.test", itemCount = 2048,
                            loginCount = 1024, autofillCount = 87, lastSyncAt = 1_700_000_000_000,
                            configured = true, unlocked = true,
                        ))
                    }
                }
            }
        }
        compose.onNodeWithText("上次同步", substring = true).assertIsDisplayed()
        val rectangles = listOf("全部 2048", "登录 1024", "可填充 87").map {
            compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        rectangles.forEachIndexed { i, rect -> rectangles.drop(i + 1).forEach { assertFalse(rect.overlaps(it)) } }
        preview("account")
    }
}

package com.kingzcheung.xime.password

import android.content.Intent
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.kingzcheung.xime.settings.SettingsPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultEntryPointTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun activeSettings() = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<BitwardenProviderSettingsActivity>()

    @Test fun providerSettingsOpenIndependentlyAndVaultReturnsToTheSameScreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse(BitwardenVaultRepository.status(context).configured)
        val before = SettingsPreferences.isSetupCompleted(context)
        val intent = Intent(context, BitwardenProviderSettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<BitwardenProviderSettingsActivity>(intent).use { scenario ->
            waitForText("打开密码库")
            scenario.onActivity {
                assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, it.window.decorView.importantForAutofill)
            }
            compose.onNodeWithText("打开密码库").performTouchInput { click() }
            waitForText("前往密码管理")
            compose.onNodeWithText("前往密码管理").performTouchInput { click() }
            waitForText("打开密码库")
            scenario.onActivity { assertSame(it, activeSettings().single()) }
            for ((shortcut, target) in listOf("验证码" to "前往密码管理", "密码生成器" to "重新生成")) {
                compose.onNodeWithText(shortcut).performScrollTo().performTouchInput { click() }
                waitForText(target)
                compose.onNodeWithContentDescription("返回").performTouchInput { click() }
                waitForText("打开密码库")
                scenario.onActivity { assertSame(it, activeSettings().single()) }
            }
            assertEquals(before, SettingsPreferences.isSetupCompleted(context))
        }
    }

    @Test fun keyboardVaultCanReachAccountWithoutChangingImeSetup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse(BitwardenVaultRepository.status(context).configured)
        val before = SettingsPreferences.isSetupCompleted(context)
        val intent = Intent(context, BitwardenVaultActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<BitwardenVaultActivity>(intent).use {
            try {
                waitForText("前往密码管理")
                compose.onNodeWithText("前往密码管理").performTouchInput { click() }
                waitForText("打开密码库")
                compose.runOnIdle { assertEquals(1, activeSettings().size) }
                assertEquals(before, SettingsPreferences.isSetupCompleted(context))
            } finally {
                compose.runOnUiThread { activeSettings().forEach { it.finish() } }
            }
        }
    }

    @Test fun unconfiguredVaultUsesSecureWindowAndOpensOnlyRequestedTab() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse(BitwardenVaultRepository.status(context).configured)
        val screens = mapOf(0 to "我的密码库", 1 to "验证码", 2 to "密码生成器", -7 to "我的密码库")
        for ((tab, title) in screens) {
            val intent = Intent(context, BitwardenVaultActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(BitwardenVaultActivity.EXTRA_TAB, tab)
            ActivityScenario.launch<BitwardenVaultActivity>(intent).use { scenario ->
                scenario.onActivity {
                    val window = it.window
                    assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, window.decorView.importantForAutofill)
                }
                compose.waitUntil(5000) {
                    compose.onAllNodesWithText(if (tab == 2) "重新生成" else "前往密码管理")
                        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                compose.onNode(hasText(title) and hasClickAction().not()).assertIsDisplayed()
                if (tab == 2) {
                    compose.onNodeWithText("用于新增登录条目").performScrollTo().assertIsNotEnabled()
                } else {
                    compose.onNodeWithText("前往密码管理").assertIsDisplayed()
                }
                compose.onNodeWithText("设置").assertDoesNotExist()
            }
        }
    }
}

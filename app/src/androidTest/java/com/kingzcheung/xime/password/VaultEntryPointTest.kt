package com.kingzcheung.xime.password

import android.content.Intent
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultEntryPointTest {
    @get:Rule val compose = createEmptyComposeRule()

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

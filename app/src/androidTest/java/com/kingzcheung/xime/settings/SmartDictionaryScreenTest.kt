package com.kingzcheung.xime.settings

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.scheme.SchemeStore
import com.kingzcheung.xime.ui.settings.SmartDictionaryContent
import com.kingzcheung.xime.ui.theme.XimeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** 只在已有专用测试数据的一次性模拟器上切换应用内方案。 */
class SmartDictionaryScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val args = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun pendingSurvivesMissingSchemaAndResumesWithoutNetwork() {
        assumeTrue(args.getString("ximeDictionaryLab") == "ui" && Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(File(context.filesDir, "xime-dictionary-lab").isFile)
        assertTrue(RimeConfigHelper.ensureDeployment(context))
        val original = SchemeStore.state(context)
        val before = runBlocking { DictionaryPackManager.snapshot(context, true) }
        val lastCheck = runBlocking { DictionaryCloudUpdates.state(context).lastCheck }
        assertNull(before.pending)
        assertTrue(before.installed.any { it.id == "hotwords" && it.enabled })
        assertTrue(before.needsRepair.isEmpty())
        val dark = mutableStateOf(false)
        var openedSchemas = false
        try {
            SchemaManager.setEnabledSchemas(context, listOf("wubi86"))
            runBlocking {
                DictionaryPackManager.setEnabled(context, "hotwords", false)
                DictionaryPackManager.applyPending(context)
                val waiting = DictionaryPackManager.snapshot(context, true)
                assertTrue(waiting.needsSchema)
                assertTrue(waiting.hasPendingChange("hotwords"))
                assertEquals(before.installed, waiting.installed)
            }
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            compose.setContent {
                XimeTheme(darkTheme = dark.value) {
                    SmartDictionaryContent(onBack = {}, onOpenSchemas = { openedSchemas = true })
                }
            }
            val action = "选择白霜方案"
            compose.waitUntil(20_000) { compose.onAllNodes(hasText(action) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("请先启用白霜方案").assertIsDisplayed()
            capture("pending-light")
            compose.runOnIdle { dark.value = true }
            capture("pending-dark")
            compose.onNodeWithText(action).performClick()
            compose.runOnIdle { assertTrue(openedSchemas) }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            SchemaManager.setEnabledSchemas(context, original.enabled)
            SchemeStore.setCurrent(context, original.current)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(60_000) {
                compose.onAllNodesWithText("词库已编译并部署").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(hasText("检查更新") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("请先启用白霜方案").assertDoesNotExist()
            capture("deployed-dark")
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("恢复上一版本"))
            capture("installed-dark")
            runBlocking {
                val after = DictionaryPackManager.snapshot(context, true)
                assertFalse(after.installed.single { it.id == "hotwords" }.enabled)
                assertNull(after.pending)
                assertTrue(after.needsRepair.isEmpty())
                assertEquals(lastCheck, DictionaryCloudUpdates.state(context).lastCheck)
            }
        } finally {
            SchemaManager.setEnabledSchemas(context, original.enabled)
            SchemeStore.setCurrent(context, original.current)
            runBlocking {
                val state = DictionaryPackManager.snapshot(context)
                if (state.pending != null || state.installed != before.installed) {
                    DictionaryPackManager.setEnabled(context, "hotwords", true)
                    DictionaryPackManager.applyPending(context)
                }
                assertEquals(before.installed, DictionaryPackManager.snapshot(context).installed)
            }
        }
    }

    private fun capture(label: String) {
        if (args.getString("capture") != "true") return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(context.cacheDir, "dict-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

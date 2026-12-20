package com.kingzcheung.xime.settings

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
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

    @Test fun spreadsheetSavePreviewCancelAndInstall() {
        assumeTrue(args.getString("ximeDictionaryLab") == "excelUi" && Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(File(context.filesDir, "xime-dictionary-lab").isFile)
        assertTrue(RimeConfigHelper.ensureDeployment(context))
        val before = runBlocking { DictionaryPackManager.snapshot(context, true) }
        assertNull(before.pending)
        val sample = File(context.cacheDir, "校验词条.xlsx")
        val template = File(context.cacheDir, "保存模板.xlsx")
        val damaged = File(context.cacheDir, "损坏样本.xlsx")
        val invalidCode = File(context.cacheDir, "拼音样本.tsv").apply {
            writeText("词条\t拼音\t权重\t审核状态\t更新时间\n原神\txyz qqq\t500\tapproved\t\n")
        }
        InstrumentationRegistry.getInstrumentation().context.assets.open("template-filled.xlsx").use { input ->
            sample.outputStream().use { input.copyTo(it) }
        }
        val pack = runBlocking { DictionaryPackManager.preview(context, Uri.fromFile(sample)) }
        damaged.writeBytes(sample.readBytes().copyOf(sample.length().toInt() - 1))
        var selection = damaged
        check(before.installed.none { it.id == pack.id })
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    val file = when (contract) {
                        is ActivityResultContracts.CreateDocument -> template
                        is ActivityResultContracts.OpenDocument -> {
                            assertTrue((input as Array<*>).contains(DictionaryXlsx.MIME))
                            selection
                        }
                        else -> error("unexpected activity result")
                    }
                    dispatchResult(requestCode, Uri.fromFile(file))
                }
            }
        }
        val dark = mutableStateOf(false)
        fun waitFor(text: String) = compose.waitUntil(60_000) {
            compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        fun openFiles() {
            compose.waitUntil(15_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasScrollAction() and !hasAnyAncestor(isDialog())).performScrollToNode(hasText("保存 Excel 模板"))
            compose.waitUntil(20_000) { compose.onAllNodes(hasText("从本地导入") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    XimeTheme(darkTheme = dark.value) {
                        SmartDictionaryContent(onBack = {}, onOpenSchemas = {})
                    }
                }
            }
            openFiles()
            compose.onNodeWithText("保存 Excel 模板").assertIsDisplayed().performClick()
            compose.waitUntil(15_000) { template.length() == context.assets.open(DictionaryXlsx.ASSET).use { it.available().toLong() } }
            assertArrayEquals(context.assets.open(DictionaryXlsx.ASSET).use { it.readBytes() }, template.readBytes())
            compose.waitUntil(15_000) { compose.onNodeWithText("Excel 模板已保存", substring = true).isDisplayed() }
            compose.onNodeWithText("Excel 模板已保存", substring = true).assertIsDisplayed()
            openFiles()
            capture("excel-entry")
            compose.onNodeWithText("从本地导入").performClick()
            compose.waitUntil(15_000) { compose.onNodeWithText("压缩文件不完整", substring = true).isDisplayed() }
            compose.onNodeWithText("压缩文件不完整", substring = true).assertIsDisplayed()
            assertEquals(before.installed, runBlocking { DictionaryPackManager.snapshot(context).installed })
            selection = invalidCode
            openFiles()
            compose.onNodeWithText("从本地导入").performClick()
            waitFor("导入预览")
            waitFor("拼音不在本机白霜")
            compose.onNodeWithText("安装词库").assertIsNotEnabled()
            compose.onNode(hasText("拼音不在本机白霜", substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            capture("excel-invalid", dialog = true)
            compose.onNodeWithText("取消").performClick()
            assertEquals(before.installed, runBlocking { DictionaryPackManager.snapshot(context).installed })
            selection = sample
            openFiles()
            compose.onNodeWithText("从本地导入").performClick()
            waitFor("导入预览")
            compose.onNodeWithText("已跳过 2 条", substring = true).assertIsDisplayed()
            compose.onNodeWithText("补全 1 行拼音", substring = true).assertIsDisplayed()
            compose.onNodeWithText("安装词库").assertIsEnabled()
            capture("excel-light", dialog = true)
            compose.runOnIdle { dark.value = true }
            capture("excel-dark", dialog = true)
            compose.onNodeWithText("取消").performClick()
            assertEquals(before.installed, runBlocking { DictionaryPackManager.snapshot(context).installed })
            openFiles()
            compose.onNodeWithText("从本地导入").performClick()
            waitFor("导入预览")
            compose.onNodeWithText("安装词库").performClick()
            compose.waitUntil(60_000) {
                val state = runBlocking { DictionaryPackManager.snapshot(context) }
                state.pending == null && state.installed.any { it.id == pack.id && it.entryCount == 2 }
            }
            openFiles()
            compose.onNodeWithText("从本地导入").performClick()
            waitFor("无需重复安装")
            compose.onNodeWithText("内容相同").assertIsNotEnabled()
            compose.onNodeWithText("取消").performClick()
            assertNull(runBlocking { DictionaryPackManager.snapshot(context).pending })
            // 修改同名表格中的一条权重，确认真正不同的内容才需要替换。
            val bytes = sample.readBytes()
            java.util.zip.ZipInputStream(bytes.inputStream()).use { source ->
                java.util.zip.ZipOutputStream(sample.outputStream()).use { output ->
                    while (true) {
                        val name = source.nextEntry?.name ?: break
                        output.putNextEntry(java.util.zip.ZipEntry(name))
                        if (name == "xl/worksheets/sheet1.xml") {
                            output.write(source.readBytes().decodeToString().replace(">99000<", ">99001<").toByteArray())
                        } else source.copyTo(output)
                        output.closeEntry()
                    }
                }
            }
            openFiles()
            compose.onNodeWithText("从本地导入").performClick()
            waitFor("原有的 2 条")
            compose.onNodeWithText("替换词库").assertIsEnabled()
            capture("excel-replace", dialog = true)
            compose.onNodeWithText("取消").performClick()
        } finally {
            runBlocking {
                val state = DictionaryPackManager.snapshot(context)
                if ((state.pending ?: state.installed).any { it.id == pack.id }) {
                    DictionaryPackManager.uninstall(context, pack.id)
                    DictionaryPackManager.applyPending(context)
                }
                assertEquals(before.installed, DictionaryPackManager.snapshot(context).installed)
            }
        }
    }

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

    private fun capture(label: String, dialog: Boolean = false) {
        if (args.getString("capture") != "true") return
        compose.waitForIdle()
        val bitmap = (if (dialog) compose.onNode(isDialog()) else compose.onRoot()).captureToImage().asAndroidBitmap()
        File(context.cacheDir, "dict-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

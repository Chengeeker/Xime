package com.kingzcheung.xime.password

import android.graphics.Bitmap
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.ui.keyboard.PasswordManagerPanel
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// Only this isolated test activity contains fixtures. It never opens a repository or an account.
@RunWith(AndroidJUnit4::class)
class VaultWorkspaceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private var syncCount = 0
    private var saved: BitwardenVaultEntry? = null
    private var trashed: BitwardenVaultEntry? = null
    private val recycled = mutableListOf<Pair<String, Boolean>>()
    private val state = VaultEditorState()
    private val example = BitwardenVaultEntry(
        "a", title = "Aurora", favorite = true, folderId = "f1",
        values = mapOf("username" to "user@example.test", "password" to "test-only-secret", "totp" to "JBSWY3DPEHPK3PXP"),
        uris = listOf("https://aurora.example.test", "https://example.test/link?test=fixture"),
    )
    private val items = listOf(
        example,
        BitwardenVaultEntry("b", title = "青山阅读", values = mapOf("username" to "云朵", "totp" to "JBSWY3DPEHPK3PXP")),
        BitwardenVaultEntry("c", title = "Music Studio", folderId = "f2", values = mapOf("username" to "audio@example.test")),
        BitwardenVaultEntry("d", 2, "旅行清单", favorite = true),
        BitwardenVaultEntry("e", 3, "日常支付卡"),
        BitwardenVaultEntry("f", 4, "工作身份"),
        BitwardenVaultEntry("g", 5, "密钥", unavailableReason = "该类型暂不可读"),
        BitwardenVaultEntry("h", title = "隐藏的归档", archived = true),
        BitwardenVaultEntry("i", title = "已删除", deleted = true, canDelete = true, canRestore = true, unavailableReason = "回收站条目"),
    ) + List(15) { BitwardenVaultEntry("item$it", title = "工作空间 ${it + 1}", folderId = "f2") }

    private fun present(narrow: Boolean = false) {
        state.contents = VaultContents(1, items, mapOf("f1" to "日常", "f2" to "工作"))
        state.status = BitwardenVaultStatus("tester@example.test", loginCount = 18, autofillCount = 3,
            configured = true, unlocked = true)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font.floatValue)) {
                Box(if (narrow) Modifier.width(320.dp) else Modifier) {
                    XimeTheme(darkTheme = dark.value, themeId = "lavender_purple") {
                        VaultWorkspace(state, onExit = {}, onSettings = {}, onUnlock = {}, onSync = { syncCount++ }, onLock = { state.clear() },
                            onSave = { saved = it }, onTrash = { trashed = it },
                            onRecycle = { entry, erase -> recycled.add(entry.id to erase) })
                    }
                }
            }
        }
    }

    private fun shot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureKeyboard") != "true") return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        InstrumentationRegistry.getInstrumentation().targetContext.openFileOutput("vault-$name.png", 0).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun icon(label: String) = compose.onNodeWithContentDescription(label)
    private fun tab(label: String) = compose.onNode(hasText(label) and hasClickAction() and isSelectable())

    @Test fun biometricUnlockIsExplicitAndClearsPendingMasterPassword() {
        val available = mutableStateOf(false)
        var attempts = 0
        compose.setContent {
            XimeTheme(darkTheme = false, themeId = "lavender_purple") {
                LockedVault(true, false, androidx.compose.foundation.layout.PaddingValues(16.dp),
                    onUnlock = { fail("Unexpected master password submission") }, onSettings = {},
                    onBiometric = if (available.value) ({ attempts++ }) else null)
            }
        }
        text("使用生物识别解锁").assertDoesNotExist()
        compose.runOnIdle { available.value = true }
        compose.onNode(hasSetTextAction()).performTextInput("draft")
        assertEquals(0, attempts)
        text("使用生物识别解锁").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, attempts) }
        text("解锁").assertIsNotEnabled()
    }

    @Test fun narrowHeaderLeavesContentClearAndKeepsSyncAvailable() {
        font.floatValue = 1.35f
        present(narrow = true)
        val add = icon("新增条目").assertIsDisplayed().getUnclippedBoundsInRoot()
        val title = text("我的密码库").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(add.top <= title.top && add.bottom >= title.bottom && add.left >= title.right)
        icon("同步密码库").assertDoesNotExist()
        shot("narrow")
        icon("账户和锁定").performClick()
        text("同步密码库").performClick()
        compose.runOnIdle { assertEquals(1, syncCount) }
        icon("新增条目").performTouchInput { click() }
        icon("保存到 Bitwarden").assertIsNotEnabled()
    }

    @Test fun headerSaveRequiresCurrentEditableDraftAndHidesRevealedPassword() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performTouchInput { doubleClick() }
        icon("保存到 Bitwarden").assertIsNotEnabled()
        compose.runOnIdle { assertNull(saved) }
        text("收藏").performClick()
        icon("保存到 Bitwarden").assertIsEnabled()
        text("收藏").performClick()
        icon("保存到 Bitwarden").assertIsNotEnabled()
        text("收藏").performClick()
        val save = icon("保存到 Bitwarden").assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        text("生成 20 位随机密码").performScrollTo().performClick()
        icon("保存到 Bitwarden").assertIsNotEnabled()
        compose.runOnIdle { save(); assertNull(saved) }
        text("取消").performScrollTo().performClick()
        icon("显示密码").performScrollTo().performClick()
        icon("隐藏密码").assertExists()
        compose.runOnIdle { state.busy = true }
        icon("保存到 Bitwarden").assertIsNotEnabled()
        compose.runOnIdle { save(); assertNull(saved); state.busy = false }
        icon("保存到 Bitwarden").performTouchInput { click() }
        icon("显示密码").assertExists()
        compose.runOnIdle { assertEquals(state.draft, saved); saved = null }
        compose.runOnIdle {
            state.clear()
            save()
            assertNull(saved)
            assertNull(state.draft)
        }
    }

    @Test fun pausedEditorCannotSave() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performClick()
        text("收藏").performClick()
        val save = icon("保存到 Bitwarden").assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val scenario = compose.activityRule.scenario
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        try {
            compose.runOnUiThread { save(); assertNull(saved) }
        } finally {
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        icon("保存到 Bitwarden").assertIsEnabled()
    }

    @Test fun previewAndBrowse() {
        present()
        text("我的密码库").assertIsDisplayed()
        shot("home")
        compose.runOnIdle { dark.value = true }
        shot("dark")
        text("登录").performClick()
        text("Aurora").assertIsDisplayed()
        shot("list")
        text("Aurora").performClick()
        text("条目详情").assertIsDisplayed()
        text("test-only-secret").assertDoesNotExist()
        text("保存到 Bitwarden").assertDoesNotExist()
        shot("detail")
        icon("显示密码").performClick()
        text("test-only-secret").assertExists()
        icon("隐藏密码").performClick()
        icon("编辑条目").performClick()
        text("编辑条目").assertIsDisplayed()
        shot("edit")
        icon("返回").performClick()
        compose.waitForIdle()
        text("放弃更改").performClick()
        text("条目详情").assertIsDisplayed()
        icon("返回").performClick()
        icon("返回").performClick()
        tab("验证码").performClick()
        text("2 个条目").assertIsDisplayed()
        shot("codes")
        tab("生成器").performClick()
        text("重新生成").assertIsDisplayed()
        shot("generator")
        tab("密码库").performClick()
        compose.runOnIdle { font.floatValue = 1.5f }
        text("全部条目").assertIsDisplayed()
        shot("large")
    }

    @Test fun searchAndLockNeverLeaveThePreviousFolderVisible() {
        present()
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("aurora.example")
        text("Aurora").assertIsDisplayed()
        text("青山阅读").assertDoesNotExist()
        search.performTextReplacement("test-only-secret")
        text("没有匹配的条目").assertIsDisplayed()
        icon("清空搜索").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("工作"))
        shot("folders")
        text("工作").assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals("f2", state.filter?.folderId) }
        text("Music Studio").assertIsDisplayed()
        icon("账户和锁定").performClick()
        text("锁定密码库").performClick()
        text("密码库已锁定").assertExists()
        text("工作").assertDoesNotExist()
        text("Music Studio").assertDoesNotExist()
        shot("locked")
        tab("生成器").performClick()
        text("用于新增登录条目").performScrollTo().assertIsNotEnabled()
        assertNull(state.draft)
    }

    @Test fun chineseSearchAndEditingKeepTheLatestInputAndMaskSecretsOnReturn() {
        present()
        compose.onNode(hasSetTextAction()).performTextReplacement("青山")
        text("青山阅读").assertIsDisplayed()
        icon("清空搜索").performClick()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("显示密码").performClick()
        icon("编辑条目").performClick()
        val action = compose.onNode(hasText("Aurora") and hasSetTextAction())
            .fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        compose.runOnIdle {
            action(AnnotatedString("深"))
            action(AnnotatedString("深夜工作"))
            assertEquals("深夜工作", state.draft?.title)
        }
        icon("返回").performClick()
        text("放弃更改").performClick()
        text("条目详情").assertIsDisplayed()
        text("test-only-secret").assertDoesNotExist()
        icon("显示密码").assertExists()
        compose.runOnIdle {
            action(AnnotatedString("过期"))
            assertNull(state.draft)
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun vaultSearchAllowsChineseAndRequestsNoLearning() {
        var info: EditorInfo? = null
        compose.setContent {
            androidx.compose.ui.platform.InterceptPlatformTextInput(
                interceptor = { request, _ ->
                    info = EditorInfo().also { request.createInputConnection(it) }
                    kotlinx.coroutines.awaitCancellation()
                },
            ) {
                VaultSearch("", {}, "搜索密码库")
            }
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitUntil(4_000) { info != null }
        compose.runOnIdle {
            assertEquals(InputType.TYPE_CLASS_TEXT, info!!.inputType and InputType.TYPE_MASK_CLASS)
            assertEquals(InputType.TYPE_TEXT_VARIATION_NORMAL, info!!.inputType and InputType.TYPE_MASK_VARIATION)
            assertTrue(info!!.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
            assertEquals(EditorInfo.IME_ACTION_SEARCH, info!!.imeOptions and EditorInfo.IME_MASK_ACTION)
        }
    }

    @Test fun pendingCloudWriteKeepsBrowsingAndSyncButBlocksAnotherEdit() {
        present()
        compose.runOnIdle { state.status = state.status.copy(needsSync = true) }
        icon("新增条目").assertDoesNotExist()
        text(PendingVaultWrite.MESSAGE).assertIsDisplayed()
        text("同步").performClick()
        compose.runOnIdle { assertEquals(1, syncCount) }
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").assertIsNotEnabled()
        compose.runOnIdle { state.status = state.status.copy(needsSync = false) }
        icon("编辑条目").assertIsEnabled()
    }

    @Test fun uncertainUploadFreezesDraftUntilReviewAndSync() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performClick()
        compose.runOnIdle {
            state.message = "保存结果未确认"
            state.checkBeforeRetry = true
        }
        text("知道了").performClick()
        icon("保存到 Bitwarden").assertIsNotEnabled()
        text("核对云端条目").performScrollTo().performClick()
        text("查看草稿").performClick()
        text("Aurora").assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        assertEquals(0, syncCount)
        icon("返回").performClick()
        text("返回并同步").performClick()
        compose.runOnIdle {
            assertEquals(1, syncCount)
            assertFalse(state.checkBeforeRetry)
            assertNull(state.draft)
            assertNull(state.viewingEntry)
            assertNull(saved)
        }
        text("Aurora").assertIsDisplayed()
    }

    @Test fun staleGeneratorCannotReplaceDraftOrBypassConfirmation() {
        present()
        tab("生成器").performClick()
        val use = text("用于新增登录条目").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        tab("密码库").performClick()
        compose.runOnIdle { use(); assertNull(state.draft) }
        icon("新增条目").performClick()
        val generate = text("生成 20 位随机密码").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            val entry = state.draft!!.copy(values = mapOf("password" to "newly-entered"))
            state.draft = entry
            use()
            generate()
            assertEquals(entry, state.draft)
        }
        val confirm = text("确认替换").performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val cancel = text("取消").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            cancel()
            confirm()
            assertEquals("newly-entered", state.draft?.values?.get("password"))
        }
    }

    @Test fun restoreOnlyItemCannotRequestPermanentDeletion() {
        present()
        compose.runOnIdle {
            val current = requireNotNull(state.contents)
            state.contents = VaultContents(current.sessionId, items.map {
                if (it.deleted) it.copy(canDelete = false) else it
            }, current.folders)
            state.filter = trash
        }
        text("已删除").performClick()
        text("永久删除").assertDoesNotExist()
        text("恢复条目").performClick()
        text("确认恢复").performClick()
        compose.runOnIdle { assertEquals(listOf("i" to false), recycled) }
    }

    @Test fun recycleIsExplicitAndConfinedToDeletedItem() {
        present()
        compose.runOnIdle { state.filter = trash }
        text("已删除").performClick()
        icon("编辑条目").assertDoesNotExist()
        text("永久删除").performClick()
        val stale = text("确认永久删除").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val dismiss = text("取消").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            dismiss()
            stale()
            assertTrue(recycled.isEmpty())
        }
        text("恢复条目").performClick()
        text("确认恢复").performClick()
        compose.runOnIdle { assertEquals(listOf("i" to false), recycled) }
        text("永久删除").performClick()
        text("确认永久删除").performClick()
        compose.runOnIdle { assertEquals(listOf("i" to false, "i" to true), recycled) }
    }

    private fun openTrash() {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("移入 Bitwarden 回收站"))
        text("移入 Bitwarden 回收站").assertIsDisplayed().performClick()
        text("移入回收站").assertIsDisplayed()
    }

    @Test fun cancelledTrashCannotAffectReopenedConfirmationOrEditorForSameEntry() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performClick()
        openTrash()
        val old = compose.runOnIdle { requireNotNull(state.confirmation) }
        text("继续编辑").performClick()
        openTrash()
        compose.runOnIdle {
            val current = requireNotNull(state.confirmation)
            state.dismiss(old)
            assertNull(state.confirm(old, current.editor))
            assertTrue(current === state.confirmation)
            assertNull(trashed)
        }
        text("移入回收站").assertIsDisplayed()
        text("继续编辑").performClick()
        icon("返回").performClick()
        text("放弃更改").performClick()
        icon("编辑条目").performClick()
        openTrash()
        compose.runOnIdle {
            val current = requireNotNull(state.confirmation)
            assertNull(state.confirm(old, current.editor))
            assertTrue(current === state.confirmation)
            assertNull(trashed)
            assertEquals(example.id, state.draft?.id)
        }
        text("移入回收站").performClick()
        compose.runOnIdle { assertEquals(example, trashed) }
    }

    @Test fun cancelledTrashCannotRemoveAnotherEntryOrDismissItsConfirmation() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performClick()
        openTrash()
        val stale = compose.runOnIdle { requireNotNull(state.confirmation) }
        text("继续编辑").performClick()
        icon("返回").performClick()
        text("放弃更改").performClick()
        icon("返回").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("青山阅读"))
        text("青山阅读").performClick()
        icon("编辑条目").performClick()
        openTrash()
        compose.runOnIdle {
            val current = requireNotNull(state.confirmation)
            assertNull(state.confirm(stale, current.editor))
            assertTrue(current === state.confirmation)
            assertNull(trashed)
            assertEquals("b", state.draft?.id)
        }
        text("移入回收站").performClick()
        compose.runOnIdle { assertEquals("b", trashed?.id) }
    }

    @Test fun editorNeverWritesWithoutExplicitConfirmation() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performClick()
        text("生成 20 位随机密码").performScrollTo().performClick()
        assertEquals("test-only-secret", state.draft?.values?.get("password"))
        text("确认替换").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(20, state.draft?.values?.get("password")?.length) }
        assertNull(saved)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("保存到 Bitwarden"))
        text("保存到 Bitwarden").performClick()
        compose.runOnIdle { assertEquals(state.draft, saved) }
        openTrash()
        text("继续编辑").performClick()
        assertNull(trashed)
        text("移入 Bitwarden 回收站").performClick()
        text("移入回收站").performClick()
        compose.runOnIdle { assertEquals(state.draft, trashed) }
    }

    @Test fun generatedPasswordGoesIntoAnUnsavedLogin() {
        present()
        tab("生成器").performTouchInput { click() }
        text("随机密码").assertIsDisplayed()
        text("用于新增登录条目").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(20, state.draft?.values?.get("password")?.length)
            assertNull(saved)
        }
        icon("返回").performClick()
        text("继续编辑").performClick()
        text("新增条目").assertIsDisplayed()
    }

    @Test fun keyboardShortcutsFitAndHaveNoDuplicateTitle() {
        var count = 0
        compose.setContent {
            XimeTheme(darkTheme = true) {
                Box(Modifier.width(352.dp).height(246.dp)) {
                    PasswordManagerPanel(emptyList<Any>(), MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.onSurface) { count++ }
                }
            }
        }
        text("密码管理").assertDoesNotExist()
        icon("返回").assertDoesNotExist()
        listOf("保险库", "验证码", "生成器").forEach { text(it).assertIsDisplayed() }
        text("系统密码服务设置").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, count) }
        shot("shortcuts")
    }

    @Test fun filterDraftAndFocusedPasswordAreScopedToTheCurrentScreen() {
        present()
        text("收藏").performClick()
        icon("新增条目").performClick()
        compose.runOnIdle { assertTrue(state.draft!!.favorite) }
        icon("返回").performClick()
        text("放弃更改").performClick()
        icon("返回").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("工作"))
        text("工作").assertIsDisplayed().performTouchInput { click() }
        icon("新增条目").performClick()
        compose.runOnIdle { assertEquals("f2", state.draft?.folderId); state.clear() }
        repeat(3) {
            compose.onNode(hasSetTextAction()).performTextReplacement("offline-fixture")
            text("解锁").assertIsEnabled()
            tab("生成器").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            tab("生成器").assertIsSelected()
            tab("密码库").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            tab("密码库").assertIsSelected()
            text("解锁").assertIsNotEnabled()
        }
    }

    @Test fun statusAndEditorCallbacksCannotReturnAfterStop() {
        present()
        text("登录").performClick()
        text("Aurora").performClick()
        icon("编辑条目").performClick()
        val field = compose.onAllNodes(hasSetTextAction())[0]
        val old = field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.SetText].action!!
        compose.runOnIdle {
            state.stop()
            old(androidx.compose.ui.text.AnnotatedString("delayed"))
            assertNull(state.draft)
            assertNull(state.contents)
        }
        text("密码库已锁定").assertExists()
        text("编辑条目").assertDoesNotExist()
    }

    @Test fun generatedPasswordSurvivesTabSwitchAndIsConsumedByNewDraft() {
        present()
        tab("生成器").performClick()
        icon("显示随机密码").performClick()
        val first = compose.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Password)).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        assertEquals(20, first.length)
        val stale = text("用于新增登录条目").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        tab("密码库").performClick()
        tab("密码库").assertIsSelected()
        compose.runOnIdle { stale(); assertNull(state.draft) }
        tab("生成器").performClick()
        icon("显示随机密码").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertNull(state.draft) }
        text("用于新增登录条目").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(first == state.draft?.values?.get("password")) }
    }
}

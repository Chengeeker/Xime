package com.kingzcheung.xime.password

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.theme.XimeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class VaultContents(
    val sessionId: Long,
    val entries: List<BitwardenVaultEntry>,
    val folders: Map<String, String>,
)

// 每次确认独立，取消后再打开同一条目也不能重用先前请求。
internal class EditorConfirmation(val editor: Int, val id: String, val trash: Boolean, val uncertain: Boolean)

internal class VaultEditorState : ViewModel() {
    var confirmation by mutableStateOf<EditorConfirmation?>(null)
        private set

    fun requestConfirmation(editor: Int, trash: Boolean) {
        val current = draft ?: return
        if (confirmation == null && !busy && unlocked && !(trash && checkBeforeRetry)) {
            confirmation = EditorConfirmation(editor, current.id, trash, checkBeforeRetry)
        }
    }

    fun dismiss(request: EditorConfirmation) {
        if (confirmation === request) confirmation = null
    }

    fun confirm(request: EditorConfirmation, editor: Int): BitwardenVaultEntry? {
        if (confirmation !== request) return null
        confirmation = null
        return draft?.takeIf {
            request.editor == editor && !busy && unlocked && it.id == request.id &&
                checkBeforeRetry == request.uncertain
        }
    }

    var status by mutableStateOf(BitwardenVaultStatus())
    var contents by mutableStateOf<VaultContents?>(null)
    var draft by mutableStateOf<BitwardenVaultEntry?>(null)
    var viewingEntry by mutableStateOf<BitwardenVaultEntry?>(null)
    var filter by mutableStateOf<VaultBrowseFilter?>(null)
    var query by mutableStateOf("")
    var codeQuery by mutableStateOf("")
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var checkBeforeRetry by mutableStateOf(false)
    var tab by mutableIntStateOf(0)
    var directTab by mutableIntStateOf(0)
    var generation by mutableIntStateOf(0)
        private set
    val unlocked get() = contents != null && status.unlocked
    private var foreground = false

    fun clear() {
        confirmation = null
        generation++
        contents = null
        draft = null
        viewingEntry = null
        filter = null
        checkBeforeRetry = false
        query = ""
        codeQuery = ""
        tab = 0
        directTab = 0
        message = ""
        status = BitwardenVaultStatus(configured = status.configured, biometric = status.biometric)
        busy = false
    }

    fun stop() {
        foreground = false
        clear()
    }

    fun start(context: Context, initialTab: Int) {
        if (foreground) return
        foreground = true
        tab = initialTab.takeIf { it in 0..2 } ?: 0
        directTab = tab
        operate(context) {
            BitwardenVaultRepository.resumeSession(context)
            null
        }
    }

    fun lock(context: Context) {
        clear()
        BitwardenVaultRepository.lock(context)
    }

    fun invalidate(id: Long) {
        if (contents?.sessionId?.let { it != id } == true) clear()
    }

    fun operate(
        context: Context,
        success: String = "",
        close: Boolean = false,
        action: suspend () -> BitwardenOperation?,
    ) {
        if (busy || !foreground) return
        val ticket = generation
        busy = true
        message = ""
        viewModelScope.launch {
            try {
                val result = action()
                if (ticket != generation) return@launch
                val repository = BitwardenVaultRepository
                checkBeforeRetry = result is BitwardenOperation.Failure && result.uncertain
                if (close && (result is BitwardenOperation.Success || result is BitwardenOperation.Failure && result.applied)) {
                    query = ""
                    codeQuery = ""
                    draft = null
                    viewingEntry = null
                }
                if (!repository.hasSession()) {
                    if (contents != null) clear()
                    status = repository.status(context)
                } else if (result !is BitwardenOperation.Failure || contents == null || repository.status(context).needsSync) {
                    val updated = repository.vaultContents()
                    if (ticket != generation) return@launch
                    if (updated == null || updated.sessionId != repository.sessionId.value) {
                        clear()
                        return@launch
                    }
                    contents = updated
                    status = repository.status(context)
                }
                message = when (result) {
                    is BitwardenOperation.Success -> success
                    is BitwardenOperation.Failure -> result.message
                    is BitwardenOperation.TwoFactorRequired -> "请在密码管理中完成二步验证"
                    null -> ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == generation) {
                    if (contents == null) status = BitwardenVaultStatus(configured = true)
                    message = "未能读取密码库。请检查账户状态并重新同步。"
                }
            } finally {
                if (ticket == generation) busy = false
            }
        }
    }

    override fun onCleared() = stop()
}

internal fun ComponentActivity.setVaultContent(content: @Composable () -> Unit) {
    enableEdgeToEdge()
    window.navigationBarColor = android.graphics.Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    setContent {
        val dark = when (SettingsPreferences.getDarkMode(this)) {
            2 -> isSystemInDarkTheme()
            1 -> true
            else -> false
        }
        XimeTheme(darkTheme = dark, themeId = SettingsPreferences.getKeyboardTheme(this)) {
            ObserveVaultVisibility()
            content()
        }
    }
}

class BitwardenVaultActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TAB = "vault_tab"
        internal const val EXTRA_FROM_SETTINGS = "from_password_settings"
    }

    private val state by viewModels<VaultEditorState>()
    private var initialTab = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initialTab = intent.getIntExtra(EXTRA_TAB, 0)
        val app = applicationContext
        val repo = BitwardenVaultRepository
        setVaultContent {
            val session by repo.sessionId.collectAsState()
            if (state.contents?.sessionId?.let { it != session } == true) {
                SideEffect { state.invalidate(repo.sessionId.value) }
            } else {
                VaultWorkspace(
                    state = state,
                    onExit = { finish() },
                    onSettings = {
                        if (!intent.getBooleanExtra(EXTRA_FROM_SETTINGS, false)) {
                            startActivity(Intent(this, BitwardenProviderSettingsActivity::class.java))
                        }
                        finish()
                    },
                    onBiometric = { state.operate(app) { repo.unlockBiometric(this, session) } },
                    onUnlock = { pass -> state.operate(app) { repo.unlock(app, pass) } },
                    onSync = { state.operate(app, "已同步密码库") { repo.sync(app) } },
                    onLock = { state.lock(app) },
                    onSave = { entry -> state.operate(app, "已保存到 Bitwarden", true) { repo.saveEntry(app, entry, session) } },
                    onTrash = { entry -> state.operate(app, "已移入回收站", true) { repo.trashEntry(app, entry, session) } },
                    onRemoveKey = { entry, key ->
                        state.operate(app, "已移除通行密钥", true) {
                            repo.removePasskey(app, session, entry.id, key.id, entry.revision)
                        }
                    },
                    onRecycle = { entry, erase ->
                        state.operate(app, if (erase) "已永久删除" else "已恢复条目", true) {
                            if (erase) repo.deletePermanently(app, entry, session)
                            else repo.restoreEntry(app, entry, session)
                        }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        state.start(applicationContext, initialTab)
        initialTab = 0
    }

    override fun onStop() {
        if (!isChangingConfigurations) state.stop()
        super.onStop()
    }
}

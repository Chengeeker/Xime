package com.kingzcheung.xime.password

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun VaultCredentialGate(
    onCancel: () -> Unit,
    onAuthenticated: (Long) -> Unit = {},
    content: @Composable (sessionId: Long) -> Unit,
) {
    val repo = BitwardenVaultRepository
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val session by repo.sessionId.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val account = remember { repo.status(context) }
    LaunchedEffect(Unit) {
        try { repo.resumeSession(context) } finally { busy = false }
    }
    if (lifecycle < Lifecycle.State.STARTED) return
    val observedSession = session
    val status = remember(observedSession, busy) { repo.status(context) }
    if (!account.configured || account.email != status.email || account.serverUrl != status.serverUrl) {
        LaunchedEffect(Unit) { onCancel() }
        return
    }
    fun authenticate(operation: suspend () -> BitwardenOperation) {
        if (busy || session != repo.sessionId.value || lifecycle != Lifecycle.State.RESUMED) return
        val initialSession = session
        busy = true
        error = ""
        scope.launch {
            try {
                val result = operation()
                if (result is BitwardenOperation.Success && repo.hasSession() && repo.sessionId.value == initialSession + 1L) {
                    onAuthenticated(repo.sessionId.value)
                }
                error = (result as? BitwardenOperation.Failure)?.message.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法解锁密码库，请重试"
            } finally { busy = false }
        }
    }
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        if (status.unlocked && observedSession == repo.sessionId.value && !busy) {
            key(observedSession) { content(observedSession) }
        } else {
            Scaffold { insets ->
                Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(), Alignment.TopCenter) {
                    LockedVault(
                        configured = true, busy = busy, padding = PaddingValues(16.dp),
                        onUnlock = { password -> authenticate { repo.unlock(context, password) } },
                        onBiometric = if (status.biometric && activity != null) {
                            { authenticate { repo.unlockBiometric(activity, session) } }
                        } else null,
                        onSettings = onCancel, credentialRequest = true, account = status.email, error = error,
                    )
                }
            }
        }
    }
}

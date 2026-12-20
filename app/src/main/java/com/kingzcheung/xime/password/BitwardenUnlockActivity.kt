package com.kingzcheung.xime.password

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.credentials.provider.BeginGetPasswordOption
import androidx.credentials.provider.PendingIntentHandler
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.theme.XimeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class BitwardenUnlockActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val darkMode = SettingsPreferences.getDarkMode(this)
        setContent {
            XimeTheme(
                darkTheme = when (darkMode) {
                    2 -> isSystemInDarkTheme()
                    1 -> true
                    else -> false
                },
                themeId = SettingsPreferences.getKeyboardTheme(this),
            ) {
                BitwardenUnlockScreen(
                    onUnlocked = { unlockAndReturn() },
                    onCancel = { setResult(Activity.RESULT_CANCELED); finish() },
                )
            }
        }
    }

    private fun unlockAndReturn() {
        val beginRequest = PendingIntentHandler.retrieveBeginGetCredentialRequest(intent)
        if (beginRequest == null) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val response = BitwardenCredentialEntries.build(
            this,
            beginRequest.beginGetCredentialOptions.filterIsInstance<BeginGetPasswordOption>(),
            BitwardenVaultRepository.unlockedItems(),
        )
        if (response.credentialEntries.isEmpty()) {
            setResult(Activity.RESULT_CANCELED)
        } else {
            val resultIntent = Intent(intent)
            PendingIntentHandler.setBeginGetCredentialResponse(resultIntent, response)
            setResult(Activity.RESULT_OK, resultIntent)
        }
        finish()
    }
}

@Composable
private fun BitwardenUnlockScreen(onUnlocked: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    val account = remember { BitwardenVaultRepository.status(context).email }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        ready = BitwardenVaultRepository.resumeSession(context)
        busy = ready
    }
    LaunchedEffect(ready) {
        if (ready) {
            lifecycle.withResumed {
                if (BitwardenVaultRepository.status(context).unlocked) onUnlocked()
                else { ready = false; busy = false }
            }
        }
    }
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { insets ->
        Box(
            modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LockedVault(
                configured = true,
                busy = busy,
                padding = PaddingValues(16.dp),
                onUnlock = { value ->
                    if (!busy) {
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                when (val result = BitwardenVaultRepository.unlock(context, value)) {
                                    is BitwardenOperation.Success -> ready = true
                                    is BitwardenOperation.Failure -> error = result.message
                                    is BitwardenOperation.TwoFactorRequired -> error = "请在 Xime 密码管理中完成账户验证"
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "解锁失败，请重试"
                            } finally {
                                busy = ready
                            }
                        }
                    }
                },
                onSettings = onCancel,
                credentialRequest = true,
                account = account,
                error = error,
            )
        }
    }
}

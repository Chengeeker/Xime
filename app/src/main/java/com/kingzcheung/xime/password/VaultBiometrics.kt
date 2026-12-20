package com.kingzcheung.xime.password

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Only the individually authenticated device key can unwrap this account's key. */
internal object VaultBiometrics {
    const val ENABLED = "biometric_enabled"
    const val REBIND = "biometric_rebind"
    const val WRAPPED = "biometric_vault_key"
    private const val ALIAS = "xime.vault.biometric.1"
    private const val MODE = "AES/GCM/NoPadding"

    fun enabled(context: Context) = context.getSharedPreferences(BitwardenVaultRepository.PREFS, Context.MODE_PRIVATE)
        .getBoolean(ENABLED, false)

    fun requiresLock(context: Context): Boolean {
        val prefs = context.getSharedPreferences(BitwardenVaultRepository.PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean(ENABLED, false) || prefs.getBoolean(REBIND, false)
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun forgetKey() {
        runCatching { store().deleteEntry(ALIAS) }
    }

    @Suppress("DEPRECATION")
    private fun newKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                else setUserAuthenticationValidityDurationSeconds(-1)
            }.build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private fun account(prefs: SharedPreferences): ByteArray = MessageDigest.getInstance("SHA-256")
        .digest(listOf("email", "server", "key_cipher").joinToString("\u0000") {
            requireNotNull(prefs.getString(it, null))
        }.toByteArray())

    suspend fun enroll(activity: Activity, prefs: SharedPreferences, value: ByteArray): String {
        require(value.size in 64..1024)
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, newKey()) }
        require(cipher.iv.size == 12)
        val associated = account(prefs)
        confirm(activity, cipher, "启用生物识别")
        cipher.updateAAD(associated)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(value))
    }

    suspend fun open(activity: Activity, prefs: SharedPreferences, reason: String): ByteArray {
        check(prefs.getBoolean(ENABLED, false))
        val sealed = Base64.getDecoder().decode(requireNotNull(prefs.getString(WRAPPED, null)))
        require(sealed.size - 12 - 16 in 64..1024)
        val cipher = Cipher.getInstance(MODE).apply {
            init(Cipher.DECRYPT_MODE, store().getKey(ALIAS, null) as SecretKey, GCMParameterSpec(128, sealed, 0, 12))
        }
        val associated = account(prefs)
        confirm(activity, cipher, reason)
        cipher.updateAAD(associated)
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    class Cancelled : Exception()

    private suspend fun confirm(activity: Activity, cipher: Cipher, reason: String) = withContext(Dispatchers.Main.immediate) {
        check(!activity.isFinishing && !activity.isDestroyed)
        val granted = suspendCancellableCoroutine<Boolean> { continuation ->
            val cancel = CancellationSignal()
            continuation.invokeOnCancellation { cancel.cancel() }
            val prompt = BiometricPrompt.Builder(activity)
                .setTitle(reason)
                .setSubtitle("验证本机已录入的生物特征")
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                }
                .setNegativeButton("取消", activity.mainExecutor) { _, _ ->
                    if (continuation.isActive) continuation.resume(false)
                }.build()
            prompt.authenticate(BiometricPrompt.CryptoObject(cipher), cancel, activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (continuation.isActive) continuation.resume(result.cryptoObject?.cipher === cipher)
                    }

                    override fun onAuthenticationError(code: Int, message: CharSequence) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                })
        }
        if (!granted || activity.isFinishing || activity.isDestroyed) throw Cancelled()
    }
}

@Composable
internal fun ObserveVaultVisibility() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val app = LocalContext.current.applicationContext
    DisposableEffect(lifecycle, app) {
        var visible = false
        fun changed(now: Boolean) {
            if (visible == now) return
            visible = now
            BitwardenVaultRepository.visibility(app, now)
        }
        val listener = LifecycleEventObserver { _, _ -> changed(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        lifecycle.addObserver(listener)
        onDispose {
            lifecycle.removeObserver(listener)
            changed(false)
        }
    }
}

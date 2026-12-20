package com.kingzcheung.xime.password

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.kingzcheung.xime.password.BitwardenCrypto.Key
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.kingzcheung.xime.password.BitwardenLogin.Endpoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class BitwardenLoginItem(
    val id: String,
    val title: String,
    val username: String,
    val password: String,
    val uris: List<String>,
)

data class BitwardenVaultStatus(
    val email: String = "",
    val serverUrl: String = "https://vault.bitwarden.com",
    val itemCount: Int = 0,
    val loginCount: Int = 0,
    val autofillCount: Int = 0,
    val lastSyncAt: Long = 0,
    val configured: Boolean = false,
    val unlocked: Boolean = false,
    val biometric: Boolean = false,
    val biometricRebind: Boolean = false,
    val needsSync: Boolean = false,
)

internal object BitwardenHostMatcher {
    fun matches(requested: String, saved: String, packageName: String? = null): Boolean {
        if (saved.isBlank()) return false
        if (saved == packageName) return true
        if (requested.isBlank()) return false
        return saved.count { it == '.' } >= 1 &&
            (requested == saved || requested.endsWith(".$saved"))
    }
}

sealed interface BitwardenOperation {
    data class Success(val itemCount: Int) : BitwardenOperation
    data class TwoFactorRequired(
        val methods: List<BitwardenVerification>,
        val message: String,
    ) : BitwardenOperation
    data class Failure(
        val message: String,
        val applied: Boolean = false,
        val uncertain: Boolean = false,
    ) : BitwardenOperation
}

internal enum class VaultMutation { Save, Trash, Restore, DeletePermanently }

internal class VaultChange(
    val method: String,
    val path: String,
    val body: JSONObject? = null,
)

internal object VaultWrite {
    fun validId(id: String): Boolean =
        id.length == 36 && runCatching { UUID.fromString(id).toString().equals(id, ignoreCase = true) }.getOrDefault(false)

    private fun sameRevision(first: String, second: String): Boolean =
        first.isNotBlank() && second.isNotBlank() && (first == second || runCatching {
            Instant.parse(first) == Instant.parse(second)
        }.getOrDefault(false))

    fun validateRemote(entry: BitwardenVaultEntry, action: VaultMutation, remote: JSONObject) {
        if (!validId(entry.id) || remote.stringOrEmpty("id") != entry.id ||
            entry.type != remote.optInt("type") || !sameRevision(entry.revision, remote.stringOrEmpty("revisionDate")) ||
            remote.isTrashed() != entry.deleted || !remote.isNull("archivedDate") || entry.archived) throw StaleVaultItem()
        require(remote.isNull("organizationId") && remote.optInt("reprompt", 0) == 0)
        require(remote.optBoolean("edit", true) && remote.optBoolean("viewPassword", true))
        require(remote.isNull("partialData") && !remote.optBoolean("partial", false))
        when (action) {
            VaultMutation.Save -> require(!entry.deleted && entry.unavailableReason.isBlank())
            VaultMutation.Trash -> require(!entry.deleted && entry.unavailableReason.isBlank() &&
                entry.canDelete && remote.permitsVaultAction("delete"))
            VaultMutation.Restore -> require(entry.deleted && entry.canRestore && remote.permitsVaultAction("restore"))
            VaultMutation.DeletePermanently -> require(entry.deleted && entry.canDelete && remote.permitsVaultAction("delete"))
        }
    }

    fun prepare(
        action: VaultMutation,
        entry: BitwardenVaultEntry,
        original: JSONObject?,
        key: BitwardenCrypto.Key,
        accountId: String,
        keyId: String?,
        modifyLogin: ((JSONObject, BitwardenCrypto.Key) -> Unit)? = null,
    ): VaultChange {
        require(validId(accountId) && entry.type in BitwardenEntryCodec.fields)
        if (entry.id.isBlank()) {
            require(entry.id.isEmpty() && action == VaultMutation.Save && original == null && entry.revision.isBlank())
            require(!entry.deleted && !entry.archived && entry.unavailableReason.isBlank())
        } else {
            validateRemote(entry, action, requireNotNull(original))
        }
        val path = "/ciphers/${entry.id}"
        return when (action) {
            VaultMutation.Trash -> VaultChange("PUT", "$path/delete")
            VaultMutation.Restore -> VaultChange("PUT", "$path/restore")
            VaultMutation.DeletePermanently -> VaultChange("DELETE", path)
            VaultMutation.Save -> {
                val body = BitwardenEntryCodec.encodeForWrite(entry, original, key).put("encryptedFor", accountId)
                if (!keyId.isNullOrBlank()) {
                    require(keyId.matches(Regex("[0-9a-f]{32}")))
                    body.put("encryptedByKeyId", keyId)
                }
                if (modifyLogin != null) {
                    require(entry.type == 1)
                    if (original != null) {
                        val source = BitwardenEntryCodec.structured(original)
                        val latest = requireNotNull(BitwardenEntryCodec.decode(source, key))
                        require(latest.copy(revision = entry.revision) == entry)
                        body.put("login", JSONObject(source.getJSONObject("login").toString()))
                        for (field in listOf("name", "notes", "favorite", "folderId", "passwordHistory")) {
                            if (source.has(field)) body.put(field, source.get(field)) else body.remove(field)
                        }
                    }
                    modifyLogin(body, key)
                }
                if (original == null) VaultChange("POST", "/ciphers", body) else VaultChange("PUT", path, body)
            }
        }
    }

    fun validateSync(
        action: VaultMutation,
        entry: BitwardenVaultEntry,
        change: VaultChange,
        receipt: JSONObject,
        sync: JSONObject,
        key: BitwardenCrypto.Key,
    ) {
        val responseId = receipt.stringOrEmpty("id")
        if (responseId.isNotEmpty()) require(validId(responseId) && (entry.id.isEmpty() || responseId == entry.id))
        val id = entry.id.ifEmpty { responseId }
        val ciphers = sync.getJSONArray("ciphers")
        // 空响应的新建条目只按本次随机生成的标题密文查找，不能拿同名旧条目充数。
        val found = (0 until ciphers.length()).asSequence().map { ciphers.getJSONObject(it) }.filter {
            if (id.isNotEmpty()) it.stringOrEmpty("id") == id
            else it.stringOrEmpty("name") == change.body?.getString("name")
        }.toList()
        if (action == VaultMutation.DeletePermanently) {
            require(id.isNotBlank() && found.isEmpty())
            return
        }
        val result = found.single()
        require(validId(result.getString("id")) && result.isNull("organizationId") && result.getInt("type") == entry.type)
        require(result.isTrashed() == (action == VaultMutation.Trash))
        if (action != VaultMutation.Save) return
        val cipher = BitwardenEntryCodec.structured(result)
        val sent = requireNotNull(change.body)
        require(cipher.getString("name") == sent.getString("name"))
        val readBack = requireNotNull(BitwardenEntryCodec.decode(cipher, key))
        require(readBack.unavailableReason.isEmpty() && readBack.title == entry.title && readBack.notes == entry.notes)
        require(entry.favorite == readBack.favorite && entry.folderId.equals(readBack.folderId, ignoreCase = true))
        require(entry.values.all { (field, value) -> readBack.values[field] == value })
        require(entry.uris.filter(String::isNotBlank).distinct() == readBack.uris)
        val expected = sent.optJSONObject("login")?.optJSONArray("fido2Credentials")
        val actual = cipher.optJSONObject("login")?.optJSONArray("fido2Credentials")
        require((expected?.length() ?: 0) == (actual?.length() ?: 0))
        if (expected != null && expected.length() > 0) {
            requireNotNull(actual)
            for (i in 0 until expected.length()) {
                val before = expected.getJSONObject(i)
                val after = actual.getJSONObject(i)
                for (name in listOf(
                    "credentialId", "keyType", "keyAlgorithm", "keyCurve", "keyValue",
                    "rpId", "rpName", "userHandle", "userName", "userDisplayName", "counter", "discoverable",
                )) {
                    require(before.stringOrEmpty(name) == after.stringOrEmpty(name))
                }
            }
        }
    }
}

private class StaleVaultItem : Exception()


object BitwardenVaultRepository {
    internal const val PREFS = "xime_bitwarden_vault"
    private const val SYNC_FILE = "bitwarden-sync.enc"
    private const val ALTERNATE_SYNC = "alternate_sync"
    private const val CIPHER_ALIAS = "xime_bitwarden_vault_data"
    private const val MAX_SYNC_BYTES = 32 * 1024 * 1024
    private const val KDF_PBKDF2 = 0

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val mutationHttp by lazy {
        http.newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    }

    @Volatile private var sessionKey: Key? = null
    @Volatile private var sessionItems: List<BitwardenLoginItem> = emptyList()
    @Volatile private var sessionSync: String? = null
    private var sessionWire: String? = null
    @Volatile private var pendingWrite: PendingVaultWrite? = null
    @Volatile private var sessionGeneration = 0L
    private val operationMutex = Mutex()
    private val sessionChanges = MutableStateFlow(0L)
    internal val sessionId = sessionChanges.asStateFlow()

    private suspend fun <T> vaultOperation(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        operationMutex.withLock { block() }
    }

    fun status(context: Context): BitwardenVaultStatus {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return BitwardenVaultStatus(
            email = prefs.getString("email", "").orEmpty(),
            serverUrl = prefs.getString("server", "https://vault.bitwarden.com").orEmpty(),
            itemCount = prefs.getInt("item_count", 0),
            loginCount = prefs.getInt("login_count", 0),
            autofillCount = if (sessionKey != null) availableItems().size else prefs.getInt("autofill_count", 0),
            lastSyncAt = prefs.getLong("last_sync", 0),
            configured = prefs.contains("email") && prefs.contains("key_cipher"),
            unlocked = sessionKey != null,
            biometric = prefs.getBoolean(VaultBiometrics.ENABLED, false),
            needsSync = prefs.contains(PendingVaultWrite.PREF),
            biometricRebind = prefs.getBoolean(VaultBiometrics.REBIND, false),
        )
    }

    suspend fun connect(
        context: Context,
        email: String,
        password: String,
        serverUrl: String,
        twoFactorCode: String = "",
        method: BitwardenVerification = BitwardenVerification.Authenticator,
        requestEmail: Boolean = false,
    ): BitwardenOperation = vaultOperation {
        val generation = sessionGeneration
        if (email.isBlank() || password.isEmpty()) return@vaultOperation BitwardenOperation.Failure("请输入 Bitwarden 邮箱和主密码")
        var masterBytes: ByteArray? = null
        var masterKey: Key? = null
        var vaultKey: Key? = null
        try {
            val normalizedEmail = email.trim().lowercase(Locale.ENGLISH)
            val endpoints = runCatching { endpoints(serverUrl) }.getOrNull()
                ?: return@vaultOperation BitwardenOperation.Failure("请使用正确的 Bitwarden HTTPS 服务地址。")
            val existing = status(context)
            if (existing.configured &&
                !BitwardenLogin.sameAccount(existing.email, existing.serverUrl, normalizedEmail, endpoints)) {
                return@vaultOperation BitwardenOperation.Failure("重新登录必须使用原账户和原服务器。")
            }
            val params = try {
                BitwardenLogin.kdf(prelogin(endpoints.identity, normalizedEmail))
            } catch (error: IOException) {
                throw error
            } catch (_: IllegalArgumentException) {
                return@vaultOperation BitwardenOperation.Failure("服务器未提供可用的密码派生参数，请检查地址和服务版本。")
            }
            ensureKdfMemory(context, params.type, params.memory)
            masterBytes = BitwardenCrypto.deriveMasterKey(
                password, normalizedEmail, params.type, params.iterations, params.memory, params.parallelism, params.salt,
            )
            val hash = BitwardenCrypto.derivePasswordHash(masterBytes, password)
            val device = deviceId(context)
            currentCoroutineContext().ensureActive()
            if (requestEmail) {
                val request = BitwardenLogin.sendCode(endpoints, device, normalizedEmail, hash, method)
                val (code, _) = post(request)
                if (code !in 200..299) return@vaultOperation BitwardenOperation.Failure(
                    if (code == 429) "验证码请求过于频繁，请稍后再试。"
                    else "未能发送验证码（HTTP $code），请核对登录信息或重新登录。",
                )
                return@vaultOperation BitwardenOperation.TwoFactorRequired(emptyList(), "已请求发送验证码，请查收邮件。")
            }
            val (code, body) = post(BitwardenLogin.signIn(endpoints, device, normalizedEmail, hash, twoFactorCode, method))
            if (code != 200) return@vaultOperation BitwardenLogin.rejected(
                code, body, method.takeIf { twoFactorCode.isNotBlank() },
            )
            val token = JSONObject(body)
            if (token.optBoolean("ForcePasswordReset") || token.optBoolean("forcePasswordReset")) {
                return@vaultOperation BitwardenOperation.Failure("账户要求重置主密码，请先在 Bitwarden 网页保险库完成重置。")
            }
            masterKey = BitwardenCrypto.stretch(masterBytes)
            val encryptedKey = encryptedAccountKey(token)
            if (encryptedKey.isBlank()) return@vaultOperation BitwardenOperation.Failure("Bitwarden 登录响应缺少保险库密钥")
            vaultKey = BitwardenCrypto.decryptAccountKey(encryptedKey, masterKey)
            val syncJson = requestSync(endpoints, token.stringOrEmpty("access_token"))
            val previousId = if (existing.configured) {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("profile_id", null)
                    ?: JSONObject(readSync(context)).getJSONObject("profile").getString("id")
            } else null
            if (!BitwardenLogin.matchesProfile(syncJson, previousId, normalizedEmail, encryptedKey)) {
                return@vaultOperation BitwardenOperation.Failure("同步账户或密钥与登录结果不一致，未替换本机密码库。")
            }
            val projected = BitwardenV2.project(syncJson, vaultKey)
            val items = decodeItems(projected, vaultKey)
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                check(generation == sessionGeneration) { "Vault was locked" }
                persist(context, normalizedEmail, endpoints.server, params, encryptedKey, token, syncJson, items.size, vaultKey)
                replaceSession(vaultKey, items, projected, syncJson)
            }
            vaultKey = null
            BitwardenOperation.Success(countVaultItems(syncJson))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: InsufficientMemory) {
            error.failure
        } catch (error: BitwardenHttpException) {
            BitwardenOperation.Failure("Bitwarden ${error.stage}请求失败（HTTP ${error.statusCode}），请检查服务器地址和服务版本。")
        } catch (_: UnknownHostException) {
            BitwardenOperation.Failure("无法解析 Bitwarden 服务器地址，请检查网络和服务器 URL。")
        } catch (_: SocketTimeoutException) {
            BitwardenOperation.Failure("连接 Bitwarden 服务器超时，请检查网络或服务器状态。")
        } catch (_: SSLException) {
            BitwardenOperation.Failure("Bitwarden 服务器 HTTPS 证书校验失败。")
        } catch (_: IOException) {
            BitwardenOperation.Failure("Bitwarden 网络请求失败，请检查网络和服务器地址。")
        } catch (_: Exception) {
            BitwardenOperation.Failure("无法连接或解锁 Bitwarden。请检查网络、服务器地址、主密码和二步验证码。")
        } finally {
            masterBytes?.fill(0)
            masterKey?.clear()
            vaultKey?.clear()
        }
    }

    internal fun encryptedAccountKey(token: JSONObject): String {
        val legacy = token.stringOrEmpty("Key", token.stringOrEmpty("key"))
        if (legacy.isNotBlank()) return legacy
        val options = token.optJSONObject("UserDecryptionOptions") ?: token.optJSONObject("userDecryptionOptions")
        val unlock = options?.optJSONObject("MasterPasswordUnlock") ?: options?.optJSONObject("masterPasswordUnlock")
            ?: return ""
        return unlock.stringOrEmpty("MasterKeyEncryptedUserKey", unlock.stringOrEmpty("masterKeyEncryptedUserKey"))
            .ifBlank { unlock.stringOrEmpty("masterKeyWrappedUserKey") }
    }

    suspend fun unlock(context: Context, password: String): BitwardenOperation = vaultOperation {
        val generation = sessionGeneration
        if (password.isEmpty()) return@vaultOperation BitwardenOperation.Failure("请输入 Bitwarden 主密码")
        var vaultKey: Key? = null
        try {
            vaultKey = masterUnlock(context, password)
            val syncJson = readCheckedSync(context)
            val projected = BitwardenV2.project(syncJson, vaultKey)
            val items = decodeItems(projected, vaultKey)
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                check(generation == sessionGeneration) { "Vault was locked" }
                rememberSession(context, vaultKey)
                saveCounts(context, syncJson, items.size)
                replaceSession(vaultKey, items, projected, syncJson, readPending(context))
            }
            vaultKey = null
            BitwardenOperation.Success(countVaultItems(syncJson))
        } catch (e: CancellationException) {
            throw e
        } catch (error: InsufficientMemory) {
            error.failure
        } catch (_: CacheMismatch) {
            BitwardenOperation.Failure("本机缓存与账户密钥不一致，请重新登录当前账户。")
        } catch (_: Exception) {
            BitwardenOperation.Failure("主密码不正确，或本地保险库无法解密")
        } finally {
            vaultKey?.clear()
        }
    }

    suspend fun sync(context: Context): BitwardenOperation = vaultOperation {
        val originalKey = sessionKey ?: return@vaultOperation BitwardenOperation.Failure("请先解锁保险库")
        val key = synchronized(this) { originalKey.duplicate() }
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val server = prefs.getString("server", null) ?: return@vaultOperation BitwardenOperation.Failure("Bitwarden 账户未配置")
            val endpoints = endpoints(server)
            val accessToken = accessToken(context, endpoints)
            val syncJson = requestSync(endpoints, accessToken)
            val previous = sessionSync ?: return@vaultOperation BitwardenOperation.Failure("请先解锁密码库")
            val previousId = JSONObject(previous).getJSONObject("profile").getString("id")
            if (!BitwardenLogin.matchesProfile(syncJson, previousId, prefs.getString("email", "").orEmpty(),
                    prefs.getString("key_cipher", "").orEmpty())) {
                return@vaultOperation BitwardenOperation.Failure("账户信息或密钥已变化，请重新登录。原本地密码库已保留。")
            }
            val projected = BitwardenV2.project(syncJson, key)
            val items = decodeItems(projected, key)
            synchronized(this) {
                check(sessionKey === originalKey) { "Vault was locked" }
                writeSync(context, syncJson)
                check(prefs.edit().remove(PendingVaultWrite.PREF)
                    .putLong("last_sync", System.currentTimeMillis())
                    .putInt("item_count", countVaultItems(syncJson))
                    .commit())
                saveCounts(context, syncJson, items.size)
                replaceSession(originalKey, items, projected, syncJson)
            }
            BitwardenOperation.Success(countVaultItems(syncJson))
        } catch (error: BitwardenHttpException) {
            BitwardenOperation.Failure(if (error.statusCode == 401) "登录已过期，请在密码管理中重新登录。"
                else "Bitwarden 同步失败（HTTP ${error.statusCode}），请稍后重试。")
        } catch (_: Exception) {
            BitwardenOperation.Failure("Bitwarden 同步失败。请检查网络或重新登录账户。")
        } finally { key.clear() }
    }

    @Synchronized
    fun lock(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("remembered_key").commit()
        sessionGeneration++
        sessionKey?.clear()
        sessionKey = null
        sessionItems = emptyList()
        sessionSync = null
        sessionWire = null
        pendingWrite = null
        sessionChanges.value++
    }

    @Synchronized
    fun disconnect(context: Context) {
        lock(context)
        VaultBiometrics.forgetKey()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        syncFile(context, false).delete()
        syncFile(context, true).delete()
    }

    @Synchronized
    private fun availableItems(): List<BitwardenLoginItem> {
        val items = sessionItems
        if (sessionKey == null) return emptyList()
        val pending = pendingWrite ?: return items
        return items.filterNot { pending.hides(it.id) }
    }

    internal fun matchingItems(context: Context, host: String, packageName: String? = null): List<BitwardenLoginItem> {
        if (sessionKey == null) return emptyList()
        val normalizedHost = normalizeHost(host)
        val normalizedPackage = packageName?.lowercase(Locale.ROOT)
        return availableItems().filter { item ->
            item.uris.any { saved ->
                val savedHost = normalizeHost(saved)
                BitwardenHostMatcher.matches(normalizedHost, savedHost, normalizedPackage)
            }
        }
    }

    internal fun item(context: Context, id: String): BitwardenLoginItem? =
        availableItems().firstOrNull { it.id == id }

    internal fun hasSession(): Boolean = sessionKey != null

    internal fun unlockedItems(): List<BitwardenLoginItem> =
        availableItems().toList()

    suspend fun resumeSession(context: Context): Boolean = vaultOperation {
        if (sessionKey != null) return@vaultOperation true
        val generation = sessionGeneration
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (VaultBiometrics.requiresLock(context)) return@vaultOperation false
        val encoded = decryptPref(prefs.getString("remembered_key", null)) ?: return@vaultOperation false
        var key: Key? = null
        var raw: ByteArray? = null
        try {
            raw = java.util.Base64.getDecoder().decode(encoded)
            key = BitwardenCrypto.accountKey(raw)
            val syncJson = readCheckedSync(context)
            val projected = BitwardenV2.project(syncJson, key)
            val items = decodeItems(projected, key)
            synchronized(this) {
                if (generation != sessionGeneration) return@vaultOperation false
                replaceSession(key, items, projected, syncJson, readPending(context))
                saveCounts(context, syncJson, items.size)
                key = null
            }
            true
        } catch (_: Exception) {
            prefs.edit().remove("remembered_key").apply()
            false
        } finally { raw?.fill(0); key?.clear() }
    }

    private fun wrappedSession(key: Key): String {
        val raw = key.forStorage()
        return try {
            encryptPref(java.util.Base64.getEncoder().encodeToString(raw))
        } finally { raw.fill(0) }
    }

    private fun rememberSession(context: Context, key: Key) {
        if (VaultBiometrics.requiresLock(context)) return
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("remembered_key", wrappedSession(key)).commit())
    }

    private class InsufficientMemory(memory: Int) : Exception() {
        val failure = BitwardenOperation.Failure("账户的 Argon2id 设置需要 $memory MiB 内存。请释放内存后重试。")
    }

    private fun ensureKdfMemory(context: Context, type: Int, memory: Int) {
        if (type != 1) return
        val manager = context.getSystemService(android.app.ActivityManager::class.java) ?: return
        val info = android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        if (info.availMem - info.threshold < memory * 1024L * 1024L) throw InsufficientMemory(memory)
    }

    private fun masterUnlock(context: Context, password: String): Key {
        require(password.isNotEmpty())
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val type = prefs.getInt("kdf", KDF_PBKDF2)
        val memory = prefs.getInt("memory", 64)
        ensureKdfMemory(context, type, memory)
        val bytes = BitwardenCrypto.deriveMasterKey(
            password, requireNotNull(prefs.getString("email", null)),
            type, prefs.getInt("iterations", 600_000),
            memory, prefs.getInt("parallelism", 4), prefs.getString("kdf_salt", null),
        )
        try {
            val master = BitwardenCrypto.stretch(bytes)
            try {
                return BitwardenCrypto.decryptAccountKey(requireNotNull(prefs.getString("key_cipher", null)), master)
            } finally { master.clear() }
        } finally { bytes.fill(0) }
    }

    private fun sameKey(key: Key, expected: Key) = key.sameAccountKey(expected)

    internal suspend fun verifyMaster(context: Context, password: String, expectedSession: Long): Boolean =
        vaultOperation {
            if (sessionId.value != expectedSession || sessionKey == null) return@vaultOperation false
            val proof = runCatching { masterUnlock(context, password) }.getOrNull() ?: return@vaultOperation false
            try {
                synchronized(this) {
                    val current = sessionKey
                    sessionId.value == expectedSession && current != null && sameKey(current, proof)
                }
            } finally { proof.clear() }
        }

    private var visibleVaults = 0
    private var pendingLock: Runnable? = null
    private val lockHandler by lazy { Handler(Looper.getMainLooper()) }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF && VaultBiometrics.requiresLock(context)) lock(context)
        }
    }

    // A short grace period keeps the vault open during the settings → vault activity transition.
    internal fun visibility(context: Context, visible: Boolean) {
        val app = context.applicationContext
        pendingLock?.let(lockHandler::removeCallbacks)
        if (visible) {
            if (visibleVaults++ == 0 && pendingLock == null) {
                app.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
            }
            pendingLock = null
        } else if (--visibleVaults == 0) {
            val task = Runnable {
                pendingLock = null
                app.unregisterReceiver(screenOff)
                if (VaultBiometrics.requiresLock(app)) lock(app)
            }
            pendingLock = task
            lockHandler.postDelayed(task, 1000)
        }
    }

    internal suspend fun setBiometric(
        activity: Activity, enable: Boolean, password: String, expectedSession: Long,
    ): BitwardenOperation {
        if (!verifyMaster(activity, password, expectedSession)) {
            return BitwardenOperation.Failure("主密码不正确或密码库已锁定")
        }
        return vaultOperation {
            val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val original = sessionKey
            if (sessionId.value != expectedSession || original == null ||
                (prefs.getBoolean(VaultBiometrics.ENABLED, false) == enable && !prefs.getBoolean(VaultBiometrics.REBIND, false))
            ) return@vaultOperation BitwardenOperation.Failure("密码库状态已变化，请重试")
            val raw = original.forStorage()
            try {
                val sealed = if (enable) VaultBiometrics.enroll(activity, prefs, raw) else null
                currentCoroutineContext().ensureActive()
                synchronized(this) {
                    check(sessionKey === original && sessionId.value == expectedSession)
                    check(prefs.edit()
                        .remove("remembered_key")
                        .putBoolean(VaultBiometrics.ENABLED, enable)
                        .remove(VaultBiometrics.REBIND)
                        .putString(VaultBiometrics.WRAPPED, sealed)
                        .commit())
                    if (!enable) VaultBiometrics.forgetKey()
                }
                BitwardenOperation.Success(status(activity).itemCount)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: VaultBiometrics.Cancelled) {
                BitwardenOperation.Failure("生物识别未通过，未更改设置")
            } catch (_: Exception) {
                BitwardenOperation.Failure("无法更改生物识别设置。请先设置屏幕锁并录入支持强认证的指纹或面容。")
            } finally { raw.fill(0) }
        }
    }

    internal suspend fun unlockBiometric(
        activity: Activity, expectedSession: Long, reason: String = "解锁 Xime 密码库",
    ): BitwardenOperation = withContext(Dispatchers.IO) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = sessionKey
        if (expectedSession != sessionId.value || !VaultBiometrics.enabled(activity)) {
            return@withContext BitwardenOperation.Failure("密码库状态已变化，请重试")
        }
        val wrapped = prefs.getString(VaultBiometrics.WRAPPED, null)
        try {
            val raw = VaultBiometrics.open(activity, prefs, reason)
            try {
                vaultOperation {
                    val key = BitwardenCrypto.accountKey(raw)
                    var accepted = false
                    try {
                        val sync = if (existing == null) readCheckedSync(activity) else null
                        val projected = sync?.let { BitwardenV2.project(it, key) }
                        val items = projected?.let { decodeItems(it, key) }
                        currentCoroutineContext().ensureActive()
                        synchronized(this) {
                            check(expectedSession == sessionId.value && sessionKey === existing)
                            check(VaultBiometrics.enabled(activity) && wrapped == prefs.getString(VaultBiometrics.WRAPPED, null))
                            if (existing != null) {
                                check(sameKey(key, existing))
                            } else {
                                replaceSession(key, requireNotNull(items), requireNotNull(projected), requireNotNull(sync),
                                    readPending(activity))
                                accepted = true
                            }
                        }
                        BitwardenOperation.Success(status(activity).itemCount)
                    } finally { if (!accepted) key.clear() }
                }
            } finally { raw.fill(0) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CacheMismatch) {
            BitwardenOperation.Failure("本机缓存与账户密钥不一致，请重新登录当前账户。")
        } catch (_: VaultBiometrics.Cancelled) {
            BitwardenOperation.Failure("生物识别未通过，可重试或输入主密码")
        } catch (_: Exception) {
            BitwardenOperation.Failure("生物识别已不可用，请使用主密码解锁并重新开启生物识别")
        }
    }

    internal fun countVaultItems(syncJson: String, type: Int? = null): Int {
        val ciphers = JSONObject(syncJson).getJSONArray("ciphers")
        return (0 until ciphers.length()).count { index ->
            val cipher = ciphers.optJSONObject(index)
            cipher != null && !cipher.optBoolean("deleted") && cipher.isNull("deletedDate") &&
                (type == null || cipher.optInt("type") == type)
        }
    }

    private fun saveCounts(context: Context, syncJson: String, autofillCount: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("item_count", countVaultItems(syncJson)).putInt("login_count", countVaultItems(syncJson, 1))
            .putInt("autofill_count", autofillCount).apply()
    }

    // Decrypt both lists from the same account and revision. A lock invalidates the whole result.
    internal suspend fun vaultContents(): VaultContents? = vaultOperation {
        val snapshot = synchronized(this) {
            val key = sessionKey ?: return@vaultOperation null
            val raw = sessionSync ?: return@vaultOperation null
            Triple(sessionId.value, key.duplicate(), raw)
        }
        try {
            val sync = JSONObject(snapshot.third)
            pendingWrite?.excludeFrom(sync)
            val entries = BitwardenEntryCodec.inventory(sync, snapshot.second, includeHidden = true)
            val folders = sync.optJSONArray("folders")
            val names = buildMap {
                for (index in 0 until (folders?.length() ?: 0)) {
                    val folder = folders?.optJSONObject(index) ?: continue
                    val id = folder.stringOrEmpty("id").takeIf(String::isNotBlank) ?: continue
                    put(id, runCatching { BitwardenCrypto.decryptString(folder.stringOrEmpty("name"), snapshot.second) }
                        .getOrDefault("无法解密的文件夹"))
                }
            }
            if (sessionId.value == snapshot.first) VaultContents(snapshot.first, entries, names) else null
        } finally { snapshot.second.clear() }
    }

    internal class PasskeyItem(
        val itemId: String,
        val revision: String,
        val info: BitwardenPasskeys.Info,
    )

    internal class PasskeyResult(
        val operation: BitwardenOperation,
        val responseJson: String? = null,
        val excluded: Boolean = false,
    )

    private suspend fun <T : Any> readPasskeySnapshot(
        expectedSessionId: Long,
        read: (JSONObject, Key) -> T,
    ): T? = vaultOperation {
        val (key, raw) = synchronized(this) {
            val active = sessionKey ?: return@vaultOperation null
            val snapshot = sessionSync ?: return@vaultOperation null
            if (sessionId.value != expectedSessionId) return@vaultOperation null
            active.duplicate() to snapshot
        }
        try {
            currentCoroutineContext().ensureActive()
            val snapshot = JSONObject(raw)
            pendingWrite?.excludeFrom(snapshot)
            val value = read(snapshot, key)
            currentCoroutineContext().ensureActive()
            value.takeIf { hasSession() && sessionId.value == expectedSessionId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            key.clear()
        }
    }

    private fun syncedPasskeys(
        sync: JSONObject,
        key: Key,
        itemId: String? = null,
        includeArchived: Boolean = false,
    ): Sequence<PasskeyItem> = sequence {
        val ciphers = sync.getJSONArray("ciphers")
        for (index in 0 until ciphers.length()) {
            val raw = ciphers.optJSONObject(index) ?: continue
            if (raw.optInt("type") != 1 || !raw.isNull("organizationId") || raw.isTrashed()) continue
            val id = raw.stringOrEmpty("id")
            if ((itemId != null && id != itemId) || !VaultWrite.validId(id)) continue
            val revision = raw.stringOrEmpty("revisionDate")
            val records = try {
                BitwardenPasskeys.metadata(BitwardenEntryCodec.structured(raw), key, includeArchived)
            } catch (_: Exception) {
                continue
            }
            for (info in records) {
                if (!includeArchived && info.counter > 0 &&
                    (revision.isEmpty() || !raw.optBoolean("edit", true))) continue
                yield(PasskeyItem(id, revision, info))
            }
        }
    }

    internal suspend fun passkeys(
        expectedSessionId: Long,
        request: BitwardenPasskeys.Assertion? = null,
        itemId: String? = null,
    ): List<PasskeyItem> = readPasskeySnapshot(expectedSessionId) { sync, key ->
        syncedPasskeys(sync, key, itemId).filter { request == null || request.matches(it.info) }.toList()
    }.orEmpty()

    private fun syncedLogin(sync: JSONObject, itemId: String, revision: String?): JSONObject {
        require(VaultWrite.validId(itemId))
        val ciphers = sync.getJSONArray("ciphers")
        val raw = (0 until ciphers.length()).asSequence().mapNotNull { ciphers.optJSONObject(it) }
            .single { it.stringOrEmpty("id") == itemId }
        require(raw.optInt("type") == 1 && raw.isNull("organizationId") && !raw.isTrashed())
        require(revision == null || revision == raw.stringOrEmpty("revisionDate"))
        return BitwardenEntryCodec.structured(raw)
    }

    private fun editableLogin(cipher: JSONObject, key: Key): BitwardenVaultEntry {
        val entry = requireNotNull(BitwardenEntryCodec.decode(cipher, key))
        require(entry.type == 1 && entry.revision.isNotBlank() && entry.unavailableReason.isEmpty())
        VaultWrite.validateRemote(entry, VaultMutation.Save, cipher)
        return entry
    }

    private fun stalePasskey() =
        BitwardenOperation.Failure("通行密钥不可用或密码库已变化，请解锁、同步后重新选择。")

    private suspend fun finishPasskey(
        expectedSessionId: Long,
        operation: BitwardenOperation,
        response: String?,
    ): PasskeyResult {
        currentCoroutineContext().ensureActive()
        if (operation !is BitwardenOperation.Success) return PasskeyResult(operation)
        if (response == null || sessionId.value != expectedSessionId || !hasSession()) {
            return PasskeyResult(BitwardenOperation.Failure("密码库状态已变化，请先同步检查。", applied = true))
        }
        return PasskeyResult(operation, response)
    }

    internal suspend fun createPasskey(
        context: Context,
        expectedSessionId: Long,
        request: BitwardenPasskeys.Creation,
        origin: String,
        clientDataHash: ByteArray?,
        userVerified: Boolean,
        androidPackageName: String? = null,
        target: BitwardenVaultEntry? = null,
    ): PasskeyResult {
        if (!userVerified) return PasskeyResult(BitwardenOperation.Failure("请先完成身份验证。"))
        if (CredentialOrigins.isVaultRegistration(request.rpId, origin.takeIf { it.startsWith("https://") }?.let { URI(it).host },
                status(context).serverUrl)
        ) return PasskeyResult(BitwardenOperation.Failure("请将登录 Bitwarden 的通行密钥存放在其他验证器中。"))
        val entry = if (target == null) {
            BitwardenVaultEntry(
                title = request.rpId,
                values = mapOf("username" to request.userName),
                uris = listOf("https://" + request.rpId),
            )
        } else {
            readPasskeySnapshot(expectedSessionId) { sync, key ->
                require(target.type == 1 && target.revision.isNotBlank())
                editableLogin(syncedLogin(sync, target.id, target.revision), key)
            } ?: return PasskeyResult(stalePasskey())
        }
        var excluded = false
        var response: String? = null
        val operation = mutateEntry(
            context, entry, VaultMutation.Save, expectedSessionId,
            modifyLogin = { body, key ->
                val login = body.getJSONObject("login")
                require(login.isNull("fido2Credentials") || login.getJSONArray("fido2Credentials").length() == 0)
                response = BitwardenPasskeys.create(
                    request, origin, clientDataHash, userVerified, body, key, androidPackageName,
                )
            },
            checkPasskeyExclusions = if (request.excludeIds.isEmpty()) null else { sync, key ->
                excluded = syncedPasskeys(sync, key, includeArchived = true).any { request.excludes(it.info) }
                excluded
            },
        )
        if (excluded) return PasskeyResult(operation, excluded = true)
        return finishPasskey(expectedSessionId, operation, response)
    }

    private class SigningPlan(
        val entry: BitwardenVaultEntry? = null,
        val counter: Long = 0L,
        val local: PasskeyResult? = null,
    )

    internal suspend fun signPasskey(
        context: Context,
        expectedSessionId: Long,
        request: BitwardenPasskeys.Assertion,
        origin: String,
        clientDataHash: ByteArray?,
        userVerified: Boolean,
        itemId: String,
        credentialId: String,
        androidPackageName: String? = null,
        expectedRevision: String? = null,
    ): PasskeyResult {
        if (!userVerified) return PasskeyResult(BitwardenOperation.Failure("请先完成身份验证。"))
        val plan = readPasskeySnapshot(expectedSessionId) { sync, key ->
            val cipher = syncedLogin(sync, itemId, expectedRevision)
            val info = BitwardenPasskeys.metadata(cipher, key).single { it.credentialId == credentialId }
            require(request.matches(info))
            if (info.counter == 0L) {
                val response = BitwardenPasskeys.sign(
                    request, origin, clientDataHash, userVerified, cipher, key, credentialId, androidPackageName,
                )
                val ciphers = sync.getJSONArray("ciphers")
                val count = (0 until ciphers.length()).count { ciphers.optJSONObject(it)?.isTrashed() == false }
                SigningPlan(local = PasskeyResult(BitwardenOperation.Success(count), response))
            } else {
                SigningPlan(entry = editableLogin(cipher, key), counter = info.counter)
            }
        } ?: return PasskeyResult(stalePasskey())
        plan.local?.let {
            return if (hasSession() && sessionId.value == expectedSessionId) it else PasskeyResult(stalePasskey())
        }
        val entry = plan.entry ?: return PasskeyResult(stalePasskey())
        var response: String? = null
        val operation = saveEntry(context, entry, expectedSessionId) { body, key ->
            val current = BitwardenPasskeys.metadata(body, key).single { it.credentialId == credentialId }
            require(plan.counter > 0 && current.counter == plan.counter && request.matches(current))
            response = BitwardenPasskeys.sign(
                request, origin, clientDataHash, userVerified, body, key, credentialId, androidPackageName,
                persistCounter = true,
            )
        }
        return finishPasskey(expectedSessionId, operation, response)
    }

    internal suspend fun removePasskey(
        context: Context,
        expectedSessionId: Long,
        itemId: String,
        credentialId: String,
        expectedRevision: String,
    ): BitwardenOperation {
        val entry = readPasskeySnapshot(expectedSessionId) { sync, key ->
            require(expectedRevision.isNotBlank())
            val cipher = syncedLogin(sync, itemId, expectedRevision)
            BitwardenPasskeys.metadata(cipher, key).single { it.credentialId == credentialId }
            editableLogin(cipher, key)
        } ?: return stalePasskey()
        return saveEntry(context, entry, expectedSessionId) { body, key ->
            BitwardenPasskeys.remove(body, key, credentialId)
        }
    }

    internal suspend fun saveEntry(
        context: Context,
        entry: BitwardenVaultEntry,
        expectedSessionId: Long = sessionId.value,
        modifyLogin: ((JSONObject, Key) -> Unit)? = null,
    ): BitwardenOperation = mutateEntry(context, entry, VaultMutation.Save, expectedSessionId, modifyLogin)

    internal suspend fun trashEntry(
        context: Context,
        entry: BitwardenVaultEntry,
        expectedSessionId: Long = sessionId.value,
    ): BitwardenOperation = mutateEntry(context, entry, VaultMutation.Trash, expectedSessionId)

    internal suspend fun restoreEntry(
        context: Context,
        entry: BitwardenVaultEntry,
        expectedSessionId: Long = sessionId.value,
    ): BitwardenOperation = mutateEntry(context, entry, VaultMutation.Restore, expectedSessionId)

    internal suspend fun deletePermanently(
        context: Context,
        entry: BitwardenVaultEntry,
        expectedSessionId: Long = sessionId.value,
    ): BitwardenOperation = mutateEntry(context, entry, VaultMutation.DeletePermanently, expectedSessionId)

    private suspend fun mutateEntry(
        context: Context,
        entry: BitwardenVaultEntry,
        action: VaultMutation,
        expectedSessionId: Long,
        modifyLogin: ((JSONObject, Key) -> Unit)? = null,
        checkPasskeyExclusions: ((JSONObject, Key) -> Boolean)? = null,
    ): BitwardenOperation = vaultOperation {
        val (originalKey, key, current) = synchronized(this) {
            val active = sessionKey
            val cached = sessionSync
            if (sessionId.value != expectedSessionId || active == null || cached == null) {
                return@vaultOperation BitwardenOperation.Failure("密码库已锁定或账户已切换，请重新打开条目。")
            }
            if (pendingWrite != null) return@vaultOperation BitwardenOperation.Failure(PendingVaultWrite.MESSAGE)
            Triple(active, active.duplicate(), cached to checkNotNull(sessionWire))
        }
        var applied = false
        var sent = false
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val endpoints = endpoints(prefs.getString("server", "").orEmpty())
            val snapshot = JSONObject(current.first)
            val wire = if (key.versioned != null) JSONObject(current.second) else snapshot
            val accountId = snapshot.getJSONObject("profile").getString("id")
            val decryption = snapshot.optJSONObject("userDecryption")
            val keyId = decryption?.stringOrEmpty("userKeyId")?.ifBlank {
                decryption.optJSONObject("masterPasswordUnlock")?.stringOrEmpty("containedKeyId")
            }
            val token = accessToken(context, endpoints)
            val profile = authorizedJson(endpoints.api + "/accounts/profile", token)
            val encryptedKey = prefs.getString("key_cipher", "")
            if (profile.stringOrEmpty("id") != accountId || profile.stringOrEmpty("key").isBlank() ||
                profile.stringOrEmpty("key") != encryptedKey) {
                return@vaultOperation BitwardenOperation.Failure("账户或加密密钥已变化，请重新连接账户。修改尚未上传。")
            }
            if (checkPasskeyExclusions != null) {
                require(action == VaultMutation.Save && entry.type == 1 && modifyLogin != null)
                currentCoroutineContext().ensureActive()
                val excluded = checkPasskeyExclusions(snapshot, key) || run {
                    val latest = JSONObject(BitwardenV2.project(requestSync(endpoints, token), key))
                    val owner = latest.getJSONObject("profile")
                    require(owner.getString("id") == accountId && owner.stringOrEmpty("key") == encryptedKey)
                    checkPasskeyExclusions(latest, key)
                }
                if (excluded) {
                    return@vaultOperation BitwardenOperation.Failure("该网站的通行密钥已存在，请使用已有通行密钥登录。")
                }
            }
            var prior: JSONObject? = null
            val original = if (entry.id.isEmpty()) null else {
                require(VaultWrite.validId(entry.id))
                val cached = snapshot.getJSONArray("ciphers")
                val previous = (0 until cached.length()).asSequence().map { cached.getJSONObject(it) }
                    .firstOrNull { it.stringOrEmpty("id") == entry.id } ?: throw StaleVaultItem()
                VaultWrite.validateRemote(entry, action, previous)
                val remote = authorizedJson(endpoints.api + "/ciphers/${entry.id}", token)
                VaultWrite.validateRemote(entry, action, remote)
                if (key.versioned != null) {
                    val rows = wire.getJSONArray("ciphers")
                    val cachedWire = (0 until rows.length()).asSequence().map { rows.getJSONObject(it) }
                        .singleOrNull { it.stringOrEmpty("id") == entry.id } ?: throw StaleVaultItem()
                    if (!BitwardenV2.sameEnvelope(cachedWire, remote)) throw StaleVaultItem()
                    prior = remote
                    previous
                } else {
                    val fresh = BitwardenEntryCodec.structured(remote)
                    if (fresh.stringOrEmpty("key") != previous.stringOrEmpty("key") ||
                        fresh.getString("name") != BitwardenEntryCodec.structured(previous).getString("name")) throw StaleVaultItem()
                    fresh
                }
            }
            val edit = VaultWrite.prepare(action, entry, original, key, accountId, keyId, modifyLogin)
            val change = BitwardenV2.seal(edit, wire, prior, key)
            val request = writeRequest(endpoints.api + change.path, token, change.method, change.body?.toString())
            currentCoroutineContext().ensureActive()
            // Keep a durable marker before dispatch. A lost response must not revive old passwords or passkeys.
            val record = PendingVaultWrite.record(accountId, entry.id)
            val sealedRecord = encryptPref(record)
            synchronized(this) {
                check(sessionKey === originalKey && sessionId.value == expectedSessionId)
                check(prefs.edit().putString(PendingVaultWrite.PREF, sealedRecord).commit())
                pendingWrite = PendingVaultWrite.read(accountId, record)
            }
            sent = true
            val receipt = executeVaultRequest(request)
            applied = true
            val syncJson = requestSync(endpoints, token)
            val sync = JSONObject(syncJson)
            val updated = sync.getJSONObject("profile")
            require(updated.getString("id") == accountId && updated.stringOrEmpty("key") == encryptedKey)
            val projected = BitwardenV2.project(syncJson, key)
            if (key.versioned != null && action == VaultMutation.Save) {
                BitwardenV2.validateSaved(entry, requireNotNull(change.body), receipt, sync, JSONObject(projected), key)
            } else {
                VaultWrite.validateSync(action, entry, change, receipt, sync, key)
            }
            val items = decodeItems(projected, key)
            synchronized(this) {
                check(sessionKey === originalKey && sessionId.value == expectedSessionId)
                writeSync(context, syncJson)
                check(prefs.edit().remove(PendingVaultWrite.PREF)
                    .putLong("last_sync", System.currentTimeMillis()).commit())
                saveCounts(context, syncJson, items.size)
                replaceSession(originalKey, items, projected, syncJson)
            }
            BitwardenOperation.Success(countVaultItems(syncJson))
        } catch (_: StaleVaultItem) {
            BitwardenOperation.Failure("条目已变更，请返回列表同步后再操作。本次修改尚未提交。")
        } catch (error: BitwardenHttpException) {
            if (sent && !applied && error.statusCode in 400..499 && error.statusCode !in setOf(404, 408, 409, 412)) {
                synchronized(this) {
                    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    if (prefs.edit().remove(PendingVaultWrite.PREF).commit()) pendingWrite = null
                }
            }
            if (applied) BitwardenOperation.Failure("云端已接受操作，但本机刷新失败。请先同步检查。", applied = true)
            else if (sent && (error.statusCode >= 500 || error.statusCode == 408)) {
                BitwardenOperation.Failure("服务器返回异常，操作结果未确认。请先同步检查，避免重复提交。", uncertain = true)
            } else BitwardenOperation.Failure(when (error.statusCode) {
                401 -> "Bitwarden 登录已过期，请重新连接账户。"
                404, 409, 412 -> "云端条目已发生变化，请同步后重新检查。"
                403 -> "当前账户无权修改此条目。"
                else -> "Bitwarden 操作失败（HTTP ${error.statusCode}），请检查服务版本和条目格式。"
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            when {
                applied -> BitwardenOperation.Failure("服务器已接受操作，但未通过同步核对。请先同步检查，避免重复提交。", applied = true)
                sent -> BitwardenOperation.Failure("操作结果未确认。请返回列表同步检查，避免重复提交。", uncertain = true)
                error is IOException -> BitwardenOperation.Failure("连接失败，尚未提交更改。请检查网络。")
                else -> BitwardenOperation.Failure("未能提交条目，请检查当前状态、数据格式和长度。")
            }
        } finally { key.clear() }
    }

    private fun accessToken(context: Context, endpoints: Endpoints): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = decryptPref(prefs.getString("access_token", null))
        if (!token.isNullOrBlank() && prefs.getLong("expires_at", 0) > System.currentTimeMillis() + 60_000) return token
        val refreshToken = decryptPref(prefs.getString("refresh_token", null)) ?: throw BitwardenHttpException("登录", 401)
        val refreshRequest = BitwardenLogin.refresh(endpoints, refreshToken, prefs.getString("client_id", null))
        val (status, body) = post(refreshRequest)
        if (status !in 200..299) throw BitwardenHttpException("登录", if (status == 400) 401 else status)
        val refreshed = JSONObject(body)
        val access = refreshed.getString("access_token")
        saveTokens(context, refreshed, access, refreshed.stringOrEmpty("refresh_token", refreshToken))
        return access
    }

    private fun authorizedJson(url: String, token: String): JSONObject =
        executeVaultRequest(writeRequest(url, token, "GET", null))

    internal fun writeRequest(url: String, token: String, method: String, json: String?): Request {
        require(token.isNotBlank())
        val body = when (method) {
            "POST", "PUT" -> object : okhttp3.RequestBody() {
                private val bytes = json.orEmpty().toByteArray()
                override fun contentType() = if (json != null) "application/json".toMediaType() else null
                override fun contentLength() = bytes.size.toLong()
                override fun writeTo(sink: okio.BufferedSink) { sink.write(bytes) }
                override fun isOneShot() = true
            }
            "DELETE", "GET" -> null
            else -> error("Unsupported vault request")
        }
        return BitwardenLogin.headers(Request.Builder()).url(url).header("Authorization", "Bearer $token")
            .method(method, body).build()
    }

    private fun executeVaultRequest(request: Request): JSONObject {
        val client = if (request.method == "GET") http else mutationHttp
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw BitwardenHttpException("条目管理", response.code)
            parseVaultResponse(limitedBody(response, MAX_SYNC_BYTES))
        }
    }

    internal fun parseVaultResponse(body: String): JSONObject =
        if (body.isBlank() || body.trim() == "null") JSONObject() else JSONObject(body)

    private fun saveTokens(context: Context, token: JSONObject, accessToken: String, refreshToken: String?) {
        synchronized(this) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (sessionKey == null || !prefs.contains("email")) return
            prefs.edit()
                .putString("access_token", encryptPref(accessToken))
                .putString("refresh_token", encryptPref(refreshToken.orEmpty()))
                .putLong("expires_at", System.currentTimeMillis() + token.optLong("expires_in", 3600) * 1000)
                .apply()
        }
    }

    private fun requestSync(endpoints: Endpoints, accessToken: String): String {
        require(accessToken.isNotBlank())
        val request = BitwardenLogin.headers(Request.Builder())
            .url(endpoints.api + "/sync?excludeDomains=true")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw BitwardenHttpException("保险库同步", response.code)
            val text = limitedBody(response, MAX_SYNC_BYTES)
            val json = JSONObject(text)
            require(json.optJSONArray("ciphers") != null) { "Invalid sync response" }
            return text
        }
    }

    private fun prelogin(identityEndpoint: String, email: String): JSONObject {
        val legacy = preloginRequest(identityEndpoint, email)
        val preferred = legacy.newBuilder().url("${legacy.url}/password").build()
        http.newCall(preferred).execute().use { response ->
            if (response.isSuccessful) return JSONObject(limitedBody(response))
            if (response.code != 404 && response.code != 405) throw BitwardenHttpException("身份预登录", response.code)
        }
        http.newCall(legacy).execute().use { response ->
            if (!response.isSuccessful) throw BitwardenHttpException("身份预登录", response.code)
            return JSONObject(limitedBody(response))
        }
    }

    internal fun preloginRequest(identityEndpoint: String, email: String): Request =
        BitwardenLogin.headers(Request.Builder())
            .url("${identityEndpoint.trimEnd('/')}/accounts/prelogin")
            .post(JSONObject().put("email", email).toString().toRequestBody("application/json".toMediaType()))
            .build()

    private fun post(request: Request): Pair<Int, String> =
        mutationHttp.newCall(request).execute().use { it.code to limitedBody(it) }

    private fun limitedBody(response: okhttp3.Response, limit: Int = 1024 * 1024): String {
        val body = response.body
        require(body.contentLength() <= limit && !body.source().request(limit + 1L))
        return body.string()
    }

    internal fun decodeItems(syncJson: String, userKey: Key): List<BitwardenLoginItem> {
        val ciphers = JSONObject(syncJson).optJSONArray("ciphers") ?: throw IllegalArgumentException("Missing ciphers")
        require(ciphers.length() <= 100_000) { "Too many vault items" }
        val items = ArrayList<BitwardenLoginItem>(ciphers.length())
        for (index in 0 until ciphers.length()) {
            val cipher = ciphers.optJSONObject(index) ?: continue
            if (cipher.optInt("type", -1) != 1 || cipher.optBoolean("deleted", false) ||
                !cipher.isNull("deletedDate") || !cipher.isNull("archivedDate") ||
                cipher.optInt("reprompt", 0) != 0 || !cipher.isNull("organizationId")) continue
            if (!cipher.optBoolean("viewPassword", true)) continue
            var itemKey: Key? = null
            try {
                val readable = BitwardenEntryCodec.structured(cipher)
                val login = readable.optJSONObject("login") ?: continue
                val encryptedItemKey = readable.stringOrEmpty("key", "")
                itemKey = if (encryptedItemKey.isNotBlank()) BitwardenCrypto.decryptUserKey(encryptedItemKey, userKey) else userKey
                val password = decryptField(login.stringOrEmpty("password", ""), itemKey)
                if (password.isEmpty()) continue
                val username = decryptField(login.stringOrEmpty("username", ""), itemKey)
                val title = decryptField(readable.stringOrEmpty("name"), itemKey).ifBlank { username.ifBlank { "登录" } }
                val uris = BitwardenEntryCodec.readUris(login, itemKey, forFill = true, requireChecksum = itemKey !== userKey)
                items += BitwardenLoginItem(cipher.stringOrEmpty("id", index.toString()), title, username, password, uris)
            } catch (_: Exception) {
                // Invalid, organization-only, or unsupported cipher entries are omitted from Autofill.
            } finally {
                if (itemKey !== userKey) itemKey?.clear()
            }
        }
        return items
    }

    private fun decryptField(value: String, key: Key): String =
        if (value.isEmpty()) "" else BitwardenCrypto.decryptString(value, key)

    private class CacheMismatch : Exception()
    private fun readCheckedSync(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wire = readSync(context)
        if (!BitwardenLogin.matchesProfile(wire, prefs.getString("profile_id", null),
                prefs.getString("email", "").orEmpty(), prefs.getString("key_cipher", "").orEmpty())
        ) throw CacheMismatch()
        return wire
    }

    private fun syncFile(context: Context, alternate: Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getBoolean(ALTERNATE_SYNC, false)): AtomicFile =
        AtomicFile(File(if (alternate) context.noBackupFilesDir else context.filesDir, SYNC_FILE))

    private fun writeSync(context: Context, syncJson: String, file: AtomicFile = syncFile(context)) {
        val plain = syncJson.toByteArray(StandardCharsets.UTF_8)
        require(plain.size <= MAX_SYNC_BYTES) { "Sync response is too large" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, localKey())
        val encrypted = cipher.doFinal(plain)
        plain.fill(0)
        val blob = cipher.iv + encrypted
        encrypted.fill(0)
        var output: java.io.FileOutputStream? = null
        try {
            output = file.startWrite()
            output.write(blob)
            file.finishWrite(output)
        } catch (error: Exception) {
            if (output != null) file.failWrite(output)
            throw error
        } finally {
            blob.fill(0)
        }
    }

    private fun readSync(context: Context): String {
        val file = syncFile(context)
        val blob = file.openRead().use { it.readBytes() }
        try {
            require(blob.size in 29..(MAX_SYNC_BYTES + 64)) { "Invalid local vault" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, localKey(), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
            val plain = cipher.doFinal(blob, 12, blob.size - 12)
            return try {
                String(plain, StandardCharsets.UTF_8)
            } finally {
                plain.fill(0)
            }
        } finally {
            blob.fill(0)
        }
    }

    private fun localKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(CIPHER_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(CIPHER_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    private fun encryptPref(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, localKey())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    private fun decryptPref(value: String?): String? = runCatching {
        val blob = Base64.decode(value ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, localKey(), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        String(cipher.doFinal(blob, 12, blob.size - 12), StandardCharsets.UTF_8)
    }.getOrNull()

    private fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
    }

    private fun persist(
        context: Context,
        email: String,
        server: String,
        params: BitwardenLogin.Kdf,
        keyCipher: String,
        token: JSONObject,
        syncJson: String,
        itemCount: Int,
        session: Key?,
    ) {
        val accessToken = token.stringOrEmpty("access_token")
        val refreshToken = token.stringOrEmpty("refresh_token")
        val expiresAt = System.currentTimeMillis() + token.optLong("expires_in", 3600) * 1000
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val invalidate = prefs.getBoolean(VaultBiometrics.ENABLED, false) && (
            prefs.getString("email", null) != email || prefs.getString("server", null) != server ||
                prefs.getString("key_cipher", null) != keyCipher
            )
        val alternate = prefs.contains("key_cipher") && !prefs.getBoolean(ALTERNATE_SYNC, false)
        val editor = prefs.edit().remove("remembered_key").remove(PendingVaultWrite.PREF)
            .putString("profile_id", JSONObject(syncJson).getJSONObject("profile").getString("id"))
            .putBoolean(ALTERNATE_SYNC, alternate)
        if (session != null && !VaultBiometrics.requiresLock(context)) {
            editor.putString("remembered_key", wrappedSession(session))
        }
        if (invalidate) {
            editor.remove(VaultBiometrics.WRAPPED).remove(VaultBiometrics.ENABLED)
                .putBoolean(VaultBiometrics.REBIND, true)
        }
        editor.putString("email", email)
            .putString("server", server)
            .putString("client_id", BitwardenLogin.MOBILE)
            .putInt("kdf", params.type)
            .putInt("iterations", params.iterations)
            .putInt("memory", params.memory)
            .putInt("parallelism", params.parallelism)
            .putString("kdf_salt", params.salt)
            .putString("key_cipher", keyCipher)
            .putString("access_token", encryptPref(accessToken))
            .putString("refresh_token", encryptPref(refreshToken))
            .putLong("expires_at", expiresAt)
            .putLong("last_sync", System.currentTimeMillis())
            .putInt("item_count", countVaultItems(syncJson))
            .putInt("login_count", countVaultItems(syncJson, 1))
            .putInt("autofill_count", itemCount)
        // Swap the encrypted cache and the account keys in one preferences commit.
        writeSync(context, syncJson, syncFile(context, alternate))
        check(editor.commit()) { "Could not save Bitwarden account state" }
        syncFile(context, !alternate).delete()
        if (invalidate) VaultBiometrics.forgetKey()
    }

    private fun endpoints(raw: String): Endpoints = BitwardenLogin.endpoints(raw)

    private fun normalizeHost(value: String): String = runCatching {
        val trimmed = value.trim().lowercase(Locale.ROOT)
        val uri = URI(if (trimmed.contains("://")) trimmed else "https://$trimmed")
        uri.host?.removePrefix("www.").orEmpty()
    }.getOrDefault("")

    private fun readPending(context: Context): PendingVaultWrite? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(PendingVaultWrite.PREF)) return null
        val record = decryptPref(prefs.getString(PendingVaultWrite.PREF, null))
        return PendingVaultWrite.read(prefs.getString("profile_id", null), record)
    }

    private fun replaceSession(
        key: Key, items: List<BitwardenLoginItem>, projected: String, wire: String,
        pending: PendingVaultWrite? = null,
    ) {
        synchronized(this) {
            val changed = sessionKey !== key
            if (changed) sessionKey?.clear()
            sessionItems = items
            pendingWrite = pending
            sessionKey = key
            sessionSync = projected
            sessionWire = wire
            if (changed) sessionChanges.value++
        }
    }

    private class BitwardenHttpException(val stage: String, val statusCode: Int) : IOException()
}

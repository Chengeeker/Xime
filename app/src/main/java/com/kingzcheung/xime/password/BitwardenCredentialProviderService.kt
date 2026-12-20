package com.kingzcheung.xime.password

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.*
import java.util.UUID
import kotlinx.coroutines.*

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class BitwardenCredentialProviderService : CredentialProviderService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        val job = scope.launch {
            try {
                val response = CredentialEntries.create(this@BitwardenCredentialProviderService, request)
                if (isActive && !cancellationSignal.isCanceled) callback.onResult(response)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!cancellationSignal.isCanceled) callback.onError(CreateCredentialUnknownException("无法处理凭据请求"))
            }
        }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        val job = scope.launch {
            try {
                val response = CredentialEntries.get(this@BitwardenCredentialProviderService, request)
                if (isActive && !cancellationSignal.isCanceled) callback.onResult(response)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!cancellationSignal.isCanceled) callback.onError(GetCredentialUnknownException("无法查询密码库"))
            }
        }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        CredentialTickets.clear()
        callback.onResult(null)
    }
}

internal enum class CredentialAction { SaveKey, SavePassword, UseKey, UsePassword }

internal class CredentialTicket(
    val action: CredentialAction,
    private val account: String,
    private val server: String,
    val source: VerifiedCaller?,
    val options: String? = null,
    val itemId: String? = null,
    val keyId: String? = null,
    val revision: String? = null,
) {
    val issuedAt = SystemClock.elapsedRealtime()
    internal var inUse = false
    @Volatile internal var active = true
    fun valid(context: Context): Boolean {
        val current = BitwardenVaultRepository.status(context)
        return active && SystemClock.elapsedRealtime() - issuedAt in 0..TTL &&
            current.configured && current.email == account && current.serverUrl == server
    }

    companion object { const val TTL = 180_000L }
}

internal object CredentialTickets {
    private val pending = LinkedHashMap<String, CredentialTicket>()

    @Synchronized fun put(context: Context, ticket: CredentialTicket): PendingIntent {
        pending.entries.removeAll { SystemClock.elapsedRealtime() - it.value.issuedAt > CredentialTicket.TTL }
        while (pending.size >= 128) pending.remove(pending.keys.first())
        val token = UUID.randomUUID().toString()
        pending[token] = ticket
        val target = when (ticket.action) {
            CredentialAction.SaveKey, CredentialAction.SavePassword -> BitwardenUnlockActivity::class.java
            else -> BitwardenCredentialSelectionActivity::class.java
        }
        val intent = Intent(context, target).setAction("com.kingzcheung.xime.CREDENTIAL")
            .setData(Uri.parse("xime-credential:$token"))
        return PendingIntent.getActivity(context, token.hashCode(), intent,
            PendingIntent.FLAG_MUTABLE)
    }

    @Synchronized fun acquire(intent: Intent): CredentialTicket? {
        val key = intent.data?.takeIf { it.scheme == "xime-credential" }?.schemeSpecificPart ?: return null
        return pending[key]?.takeUnless { it.inUse }?.also { it.inUse = true }
    }

    @Synchronized fun release(ticket: CredentialTicket, completed: Boolean) {
        ticket.inUse = false
        if (completed) {
            ticket.active = false
            pending.values.remove(ticket)
        }
    }

    @Synchronized fun clear() {
        pending.values.forEach { it.active = false }
        pending.clear()
    }
}

@RequiresApi(34)
internal object CredentialEntries {
    private val repo = BitwardenVaultRepository
    private const val MAX_ENTRIES = 32

    fun create(context: Context, request: BeginCreateCredentialRequest): BeginCreateCredentialResponse {
        val result = BeginCreateCredentialResponse.Builder()
        val status = repo.status(context)
        if (!status.configured) return result.build()
        val source = CredentialTrust.password(request.callingAppInfo)
        if (request.callingAppInfo != null && source == null) return result.build()
        val ticket = when (request) {
            is BeginCreatePublicKeyCredentialRequest -> {
                val creation = runCatching { BitwardenPasskeys.parseCreate(request.requestJson, source?.webHost) }
                    .getOrNull() ?: return result.build()
                if (CredentialOrigins.isVaultRegistration(creation.rpId, source?.webHost, status.serverUrl)) return result.build()
                if (source != null && !CredentialOrigins.accepts(source, creation.rpId, request.clientDataHash)) return result.build()
                CredentialTicket(CredentialAction.SaveKey, status.email, status.serverUrl, source, request.requestJson)
            }
            is BeginCreatePasswordCredentialRequest ->
                CredentialTicket(CredentialAction.SavePassword, status.email, status.serverUrl, source)
            else -> return result.build()
        }
        val entry = CreateEntry.Builder("Xime 密码库", CredentialTickets.put(context, ticket))
            .setDescription(if (ticket.action == CredentialAction.SaveKey) "保存通行密钥到 Bitwarden" else "保存密码到 Bitwarden")
            .setAutoSelectAllowed(false).build()
        return result.addCreateEntry(entry).build()
    }

    suspend fun get(context: Context, request: BeginGetCredentialRequest): BeginGetCredentialResponse {
        val result = BeginGetCredentialResponse.Builder()
        val source = CredentialTrust.password(request.callingAppInfo)
        if (request.callingAppInfo != null && source == null) return result.build()
        if (!repo.status(context).configured) return result.build()
        val unlocked = repo.resumeSession(context)
        val status = repo.status(context)
        if (!status.configured) return result.build()
        val session = repo.sessionId.value
        var count = 0
        val options = request.beginGetCredentialOptions.take(12)
        for ((position, option) in options.withIndex()) {
            val limit = MAX_ENTRIES - count - (options.lastIndex - position)
            when (option) {
                is BeginGetPasswordOption -> {
                    val entries = if (!unlocked || source == null) listOf(null)
                    else credentialRows(logins(source, option.allowedUserIds), limit)
                    for (item in entries) {
                        val ticket = CredentialTicket(CredentialAction.UsePassword, status.email, status.serverUrl,
                            source, itemId = item?.id)
                        val label = item?.let(::AutofillLabel)
                        val entry = PasswordCredentialEntry.Builder(context,
                            label?.suggestion(count) ?: "在 Xime 中选择密码", CredentialTickets.put(context, ticket), option)
                            .setDisplayName("Xime 密码库").setAutoSelectAllowed(false).build()
                        result.addCredentialEntry(entry)
                        count++
                    }
                }
                is BeginGetPublicKeyCredentialOption -> {
                    val key = runCatching { BitwardenPasskeys.parseGet(option.requestJson, source?.webHost) }
                        .getOrNull() ?: continue
                    if (source != null && !CredentialOrigins.accepts(source, key.rpId, option.clientDataHash)) continue
                    // Native requests need website verification before any account-specific details can be disclosed.
                    val entries = if (!unlocked || source?.webHost == null) listOf(null)
                    else credentialRows(repo.passkeys(session, key), limit)
                    for (item in entries) {
                        val ticket = CredentialTicket(CredentialAction.UseKey, status.email, status.serverUrl, source,
                            option.requestJson, item?.itemId, item?.info?.credentialId, item?.revision)
                        val name = passkeySuggestion(item?.info?.userName, count)
                        val entry = PublicKeyCredentialEntry.Builder(context, name,
                            CredentialTickets.put(context, ticket), option)
                            .setDisplayName(key.rpId).setAutoSelectAllowed(false).build()
                        result.addCredentialEntry(entry)
                        count++
                    }
                }
            }
        }
        if (session != repo.sessionId.value) return BeginGetCredentialResponse.Builder().build()
        return result.build()
    }

    fun logins(source: VerifiedCaller, allowed: Set<String>): List<BitwardenLoginItem> =
        repo.unlockedItems().filter { item ->
            item.username.isNotBlank() && item.password.isNotEmpty() && source.matches(item.uris) &&
                (allowed.isEmpty() || item.username in allowed)
        }
}

// Reserve a picker for the rest of the accounts, even when another option is also requested.
internal fun <T : Any> credentialRows(items: List<T>, limit: Int): List<T?> =
    if (items.size <= limit) items else items.take(limit - 1) + listOf<T?>(null)

// AndroidX 会按 username 分组。用本次列表的序号区分掩码相同的账户。
internal fun passkeySuggestion(username: String?, index: Int): String {
    if (username == null) return "在 Xime 中选择通行密钥"
    val label = "通行密钥 ${index + 1}"
    val masked = PasswordSavePolicy.masked(username) ?: return label
    return "$label · $masked"
}

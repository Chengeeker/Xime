package com.kingzcheung.xime.password

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.credentials.*
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.provider.BeginGetCredentialOption
import androidx.credentials.provider.PendingIntentHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class SelectionState : ViewModel() {
    var ticket: CredentialTicket? = null
    var writeStarted = false
    override fun onCleared() {
        ticket?.let { CredentialTickets.release(it, writeStarted) }
        ticket = null
    }
}

@RequiresApi(34)
class BitwardenUnlockActivity : CredentialRequestActivity(true)

@RequiresApi(34)
class BitwardenCredentialSelectionActivity : CredentialRequestActivity(false)

@RequiresApi(34)
abstract class CredentialRequestActivity(private val creating: Boolean) : ComponentActivity() {
    private val state by viewModels<SelectionState>()
    private val repo = BitwardenVaultRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val ticket = state.ticket ?: CredentialTickets.acquire(intent)?.also { state.ticket = it }
        if (ticket == null || !ticket.valid(this) || state.writeStarted ||
            creating != (ticket.action == CredentialAction.SaveKey || ticket.action == CredentialAction.SavePassword)
        ) {
            finish()
            return
        }
        lifecycleScope.launch {
            delay(CredentialTicket.TTL - (SystemClock.elapsedRealtime() - ticket.issuedAt))
            finish()
        }
        if (ticket.query != null) {
            beginAuthentication(ticket)
            return
        }
        setVaultContent {
            var proof by remember { mutableLongStateOf(-1L) }
            var verifiedAt by remember { mutableLongStateOf(0L) }
            var checked by remember { mutableStateOf(false) }
            var request by remember { mutableStateOf<CheckedCredential?>(null) }
            LaunchedEffect(ticket) {
                request = try {
                    checkedRequest(ticket)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                val key = request as? CheckedCredential.ExistingKey
                if (key != null && ticket.valid(applicationContext) && repo.hasSession()) {
                    val session = repo.sessionId.value
                    ticket.verification?.take(key.source, requireNotNull(ticket.options), key.hash,
                        session, SystemClock.elapsedRealtime())?.let {
                        proof = session
                        verifiedAt = it
                    }
                }
                checked = true
            }
            val active = request
            when {
                !checked -> Scaffold { insets ->
                    Box(Modifier.fillMaxSize().padding(insets), Alignment.Center) { CircularProgressIndicator() }
                }
                active == null -> LaunchedEffect(Unit) { rejectUnverified(ticket) }
                else -> VaultCredentialGate(
                    onCancel = ::finish, onAuthenticated = { proof = it; verifiedAt = SystemClock.elapsedRealtime() },
                ) { session ->
                    val allowed = { resumed(ticket, session) }
                    val recent = { proof == session && SystemClock.elapsedRealtime() - verifiedAt in 0..30_000L }
                    when (active) {
                        is CheckedCredential.NewPassword -> PasswordSaveScreen(
                            active.source, active.password.id, active.password.password, session,
                            onCancel = ::finish,
                            onSaved = { if (allowed()) created(CreatePasswordResponse()) else finish() },
                            onKnownFailure = { state.writeStarted = false },
                            beforeSave = {
                                (allowed() && checkedRequest(ticket)?.source == active.source && !state.writeStarted)
                                    .also { if (it) state.writeStarted = true }
                            },
                        )
                        is CheckedCredential.Password -> PasswordPicker(active, ticket.itemId, ::finish) { choice ->
                            val current = CredentialEntries.logins(active.source, active.allowed)
                                .singleOrNull { it.id == choice.id }
                            if (current == null || !choice.matches(current) || !allowed() ||
                                (ticket.itemId != null && ticket.itemId != choice.id)
                            ) {
                                finish()
                            } else {
                                selected(PasswordCredential(current.username, current.password))
                            }
                        }
                        is CheckedCredential.Key -> PasskeyConfirmation(
                            active, ticket, session, recent, onCancel = ::finish,
                        ) { choice, verified ->
                            if (state.writeStarted || !allowed()) return@PasskeyConfirmation "请求已失效，请返回后重试"
                            val source = active.source
                            if (!verified) return@PasskeyConfirmation "请重新验证身份"
                            state.writeStarted = true
                            proof = -1L
                            val app = source.packageName.takeIf { source.webHost == null }
                            val outcome = when (active) {
                                is CheckedCredential.NewKey -> repo.createPasskey(
                                    applicationContext, session, active.options, source.origin, active.hash,
                                    verified, app, target = choice.target,
                                )
                                is CheckedCredential.ExistingKey -> {
                                    val selected = requireNotNull(choice.key)
                                    repo.signPasskey(applicationContext, session, active.options, source.origin,
                                        active.hash, verified, selected.itemId, selected.info.credentialId, app, selected.revision)
                                }
                            }
                            val json = outcome.responseJson
                            when {
                                !allowed() -> finish()
                                outcome.excluded -> {
                                    val result = Intent()
                                    PendingIntentHandler.setCreateCredentialException(result,
                                        CreatePublicKeyCredentialDomException(InvalidStateError(), "该网站的通行密钥已经存在"))
                                    setResult(RESULT_OK, result)
                                    finish()
                                }
                                json != null && outcome.operation is BitwardenOperation.Success -> {
                                    if (creating) created(CreatePublicKeyCredentialResponse(json))
                                    else selected(PublicKeyCredential(json))
                                }
                                else -> return@PasskeyConfirmation (outcome.operation as? BitwardenOperation.Failure)
                                    ?.message ?: "未能完成通行密钥操作，请先同步密码库再重试"
                            }
                            null
                        }
                    }
                }
            }
        }
    }

    private fun beginAuthentication(ticket: CredentialTicket) {
        setVaultContent {
            var verified by remember { mutableStateOf<BeginGetCredentialOption?>(null) }
            LaunchedEffect(ticket) {
                val option = try {
                    PendingIntentHandler.retrieveBeginGetCredentialRequest(intent)?.let {
                        CredentialEntries.authenticate(ticket, it)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                if (option == null || !ticket.valid(applicationContext)) finish()
                else verified = option
            }
            val option = verified
            var verification by remember { mutableStateOf<QueryVerification?>(null) }
            if (option != null) VaultCredentialGate(onCancel = ::finish, onAuthenticated = { session ->
                if (ticket.action == CredentialAction.UseKey) {
                    verification = QueryVerification(requireNotNull(ticket.query), session, SystemClock.elapsedRealtime())
                }
            }) { session ->
                LaunchedEffect(option, session) {
                    lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
                    if (!resumed(ticket, session)) {
                        finish()
                        return@LaunchedEffect
                    }
                    try {
                        val updated = CredentialEntries.afterAuthentication(applicationContext, ticket, option, session, verification)
                        if (resumed(ticket, session)) {
                            val result = Intent()
                            PendingIntentHandler.setBeginGetCredentialResponse(result, updated)
                            setResult(RESULT_OK, result)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        setResult(RESULT_CANCELED)
                    }
                    finish()
                }
            } else Scaffold { insets ->
                Box(Modifier.fillMaxSize().padding(insets), Alignment.Center) { CircularProgressIndicator() }
            }
        }
    }

    private fun resumed(ticket: CredentialTicket, session: Long): Boolean =
        !isFinishing && !isDestroyed && lifecycle.currentState == Lifecycle.State.RESUMED &&
            ticket.valid(this) && repo.hasSession() && repo.sessionId.value == session

    private fun rejectUnverified(ticket: CredentialTicket) {
        state.writeStarted = true
        val result = Intent()
        val reason = "无法验证应用与网站的凭据关联"
        when (ticket.action) {
            CredentialAction.SaveKey -> PendingIntentHandler.setCreateCredentialException(
                result, CreatePublicKeyCredentialDomException(SecurityError(), reason),
            )
            CredentialAction.UseKey -> PendingIntentHandler.setGetCredentialException(
                result, GetPublicKeyCredentialDomException(SecurityError(), reason),
            )
            else -> { finish(); return }
        }
        setResult(RESULT_OK, result)
        finish()
    }

    private fun created(response: CreateCredentialResponse) {
        val result = Intent()
        PendingIntentHandler.setCreateCredentialResponse(result, response)
        setResult(RESULT_OK, result)
        finish()
    }

    private fun selected(credential: Credential) {
        state.writeStarted = true
        val result = Intent()
        PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(credential))
        setResult(RESULT_OK, result)
        finish()
    }

    private suspend fun checkedRequest(ticket: CredentialTicket): CheckedCredential? {
        if (!ticket.valid(this)) return null
        val create = if (creating) PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) else null
        val get = if (!creating) PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) else null
        val caller = create?.callingAppInfo ?: get?.callingAppInfo ?: return null
        val source = CredentialTrust.password(caller) ?: return null
        if (ticket.source != null && source != ticket.source) return null
        return when (ticket.action) {
            CredentialAction.SaveKey -> {
                val key = create?.callingRequest as? CreatePublicKeyCredentialRequest ?: return null
                if (key.requestJson != ticket.options) return null
                val options = BitwardenPasskeys.parseCreate(key.requestJson, source.webHost)
                if (CredentialOrigins.isVaultRegistration(options.rpId, source.webHost, repo.status(this).serverUrl)) return null
                val hash = key.clientDataHash?.copyOf()
                if (CredentialTrust.passkey(caller, options.rpId, hash) != source) return null
                CheckedCredential.NewKey(source, options, hash)
            }
            CredentialAction.UseKey -> {
                val key = get?.credentialOptions?.filterIsInstance<GetPublicKeyCredentialOption>()
                    ?.singleOrNull { it.requestJson == ticket.options } ?: return null
                val options = BitwardenPasskeys.parseGet(key.requestJson, source.webHost)
                val hash = key.clientDataHash?.copyOf()
                if (CredentialTrust.passkey(caller, options.rpId, hash) != source) return null
                CheckedCredential.ExistingKey(source, options, hash)
            }
            CredentialAction.SavePassword -> {
                val value = create?.callingRequest as? CreatePasswordRequest ?: return null
                CheckedCredential.NewPassword(source, value)
            }
            CredentialAction.UsePassword -> {
                val value = get?.credentialOptions?.filterIsInstance<GetPasswordOption>()?.singleOrNull() ?: return null
                CheckedCredential.Password(source, value.allowedUserIds)
            }
        }
    }
}

internal sealed class CheckedCredential(val source: VerifiedCaller) {
    class NewPassword(source: VerifiedCaller, val password: CreatePasswordRequest) : CheckedCredential(source)
    class Password(source: VerifiedCaller, val allowed: Set<String>) : CheckedCredential(source)
    sealed class Key(source: VerifiedCaller, val hash: ByteArray?, val rpId: String) : CheckedCredential(source)
    class NewKey(source: VerifiedCaller, val options: BitwardenPasskeys.Creation, hash: ByteArray?) :
        Key(source, hash, options.rpId)
    class ExistingKey(source: VerifiedCaller, val options: BitwardenPasskeys.Assertion, hash: ByteArray?) :
        Key(source, hash, options.rpId)
}

@Composable
internal fun CredentialNotice(message: String, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets).padding(20.dp), Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(message, style = MaterialTheme.typography.bodyLarge)
                Button(onClick = onCancel) { Text("返回") }
            }
        }
    }
}

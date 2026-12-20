@file:Suppress("DEPRECATION")

package com.kingzcheung.xime.password

import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.autofill.Dataset
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.kingzcheung.xime.ui.theme.hapticAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AutofillRequestState : ViewModel() {
    var ticket: AutofillTicket? = null
    val submission = AutofillSubmission()
    override fun onCleared() {
        ticket?.let(AutofillTickets::release)
        ticket = null
    }
}

class BitwardenAutofillActivity : ComponentActivity() {
    private val state by viewModels<AutofillRequestState>()
    private val repo = BitwardenVaultRepository
    private var returning by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED, Intent().putExtras(Bundle.EMPTY))
        val key = intent.data?.takeIf { it.scheme == "xime-autofill" }?.schemeSpecificPart
        val ticket = state.ticket ?: key?.let(AutofillTickets::take)?.also { state.ticket = it }
        if (ticket == null || state.submission.consumed || !ticket.valid(this)) {
            finish()
            return
        }
        lifecycleScope.launch {
            delay(AutofillTicket.TTL - (SystemClock.elapsedRealtime() - ticket.issuedAt))
            finish()
        }
        setVaultContent {
            var checked by remember { mutableStateOf(false) }
            LaunchedEffect(ticket) {
                if (validSource(ticket)) checked = true else finish()
            }
            if (checked) {
                VaultCredentialGate(onCancel = ::finish) { session ->
                    // 正在提交时保留当前 UI，重新进入或换会话则禁止重复提交。
                    val open = remember(ticket, session) { !state.submission.consumed }
                    if (!open || !ticket.valid(applicationContext)) {
                        LaunchedEffect(Unit) { finish() }
                    } else {
                        Confirm(ticket, session)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (state.ticket?.valid(this) != true) finish()
    }

    @Composable
    private fun Confirm(ticket: AutofillTicket, session: Long) {
        val values = ticket.values
        var duplicate by remember(ticket, session) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(ticket, session) {
            if (!validSource(ticket) || !repo.hasSession() || repo.sessionId.value != session) {
                finish()
                return@LaunchedEffect
            }
            val saved = withContext(Dispatchers.Default) {
                values?.alreadySaved(ticket.target.source, repo.unlockedItems()) == true
            }
            if (ticket.valid(applicationContext) && repo.hasSession() && repo.sessionId.value == session) duplicate = saved
            else finish()
        }
        when {
            duplicate == null -> Unit
            duplicate == true -> CredentialNotice("此登录信息已保存在密码库中。", ::finish)
            values != null -> PasswordSaveScreen(
                ticket.target.source, values.username, values.password, session,
                onCancel = ::finish, onSaved = ::finish,
                onKnownFailure = {
                    if (resumed(ticket, session)) state.submission.knownFailure(session) else finish()
                },
                beforeSave = {
                    resumed(ticket, session) && validSource(ticket) && resumed(ticket, session) &&
                        state.submission.start(session)
                },
            )
            else -> ChooseLogin(ticket, session, returning, onCancel = ::finish) { choice ->
                fill(ticket, session, choice)
            }
        }
    }

    private fun resumed(ticket: AutofillTicket, session: Long) =
        !isFinishing && !isDestroyed && lifecycle.currentState == Lifecycle.State.RESUMED &&
            ticket === state.ticket && ticket.valid(this) && repo.hasSession() && repo.sessionId.value == session

    private suspend fun validSource(ticket: AutofillTicket): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!ticket.valid(applicationContext) || !ticket.target.recheck(applicationContext)) return@withContext false
            if (ticket.values != null) return@withContext true
            val structure = intent.getParcelableExtra<AssistStructure>(AutofillManager.EXTRA_ASSIST_STRUCTURE)
                ?: return@withContext false
            ticket.target.matches(LoginStructure.read(applicationContext, structure, ticket.focus)?.target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun fill(ticket: AutofillTicket, session: Long, choice: FillChoice) {
        if (returning || !resumed(ticket, session) || !state.submission.start(session)) return
        returning = true
        lifecycleScope.launch {
            if (validSource(ticket) && resumed(ticket, session) && (ticket.itemId == null || ticket.itemId == choice.id)) {
                val item = repo.item(applicationContext, choice.id)
                if (item != null && ticket.target.accepts(item) && choice.matches(item)) {
                    val result = dataset(ticket.target, item)
                    if (resumed(ticket, session)) setResult(RESULT_OK, result)
                }
            }
            finish()
        }
    }

    private fun dataset(target: AutofillTarget, item: BitwardenLoginItem): Intent {
        val values = Dataset.Builder(menuItem("Xime · Bitwarden"))
        target.fields.username?.takeIf { item.username.isNotBlank() }?.let {
            values.setValue(it, AutofillValue.forText(item.username))
        }
        target.fields.password?.let {
            values.setValue(it, AutofillValue.forText(item.password))
        }
        return Intent().apply {
            putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, values.build())
            if (Build.VERSION.SDK_INT >= 31) putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, true)
        }
    }
}

private class FillChoice(val id: String, val label: AutofillLabel) {
    fun matches(item: BitwardenLoginItem): Boolean {
        val current = AutofillLabel(item)
        return item.id == id && current.username == label.username && current.title == label.title
    }
}

@Composable
private fun ChooseLogin(
    ticket: AutofillTicket,
    session: Long,
    busy: Boolean,
    onCancel: () -> Unit,
    onChoose: (FillChoice) -> Unit,
) {
    val target = ticket.target
    val choices by produceState<List<FillChoice>?>(null, session, ticket) {
        value = withContext(Dispatchers.Default) {
            val repo = BitwardenVaultRepository
            val selected = repo.unlockedItems().asSequence().filter {
                (ticket.itemId == null || ticket.itemId == it.id) && target.accepts(it)
            }.distinctBy { it.id }.map { FillChoice(it.id, AutofillLabel(it)) }.toList()
            selected.takeIf { repo.sessionId.value == session }.orEmpty()
        }
    }
    Scaffold(topBar = { VaultTitleBar("确认自动填充", onCancel) {} }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(target.source.uri, style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            choices == null -> "正在读取匹配的登录条目…"
                            choices.isNullOrEmpty() -> "没有匹配的登录条目。请核对密码库中保存的网址或应用。"
                            target.source.webHost == null -> "请核对应用包名。选择条目后，会将登录信息填入此应用。"
                            else -> "请核对网站地址。选择条目后，会将登录信息填入此网站。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(choices.orEmpty(), key = { it.id }) { choice ->
                    VaultCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(choice.label.title, style = MaterialTheme.typography.titleMedium)
                            if (choice.label.username.isNotBlank()) {
                                Text(choice.label.username, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(
                                onClick = hapticAction { onChoose(choice) }, enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("确认填充") }
                        }
                    }
                }
            }
        }
    }
}

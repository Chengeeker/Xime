package com.kingzcheung.xime.password

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun String.displayText() = take(160).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }

@RequiresApi(34)
@Composable
internal fun PasswordPicker(
    request: CheckedCredential.Password, id: String?, cancel: () -> Unit, choose: (FillChoice) -> Unit,
) {
    val items = remember(request, id) {
        CredentialEntries.logins(request.source, request.allowed)
            .filter { id == null || id == it.id }.map(::FillChoice)
    }
    if (items.isEmpty()) {
        CredentialNotice("此来源没有匹配的登录，请先在 Xime 密码库添加或同步。", cancel)
        return
    }
    Scaffold(topBar = { VaultTitleBar("使用密码", cancel) {} }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 520.dp), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("将登录信息填入 " + request.source.uri, style = MaterialTheme.typography.bodyLarge) }
                items(items, key = { it.id }) { choice ->
                    val label = choice.label
                    VaultCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(label.title, style = MaterialTheme.typography.titleMedium)
                            if (label.username.isNotBlank()) Text(label.username, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = { choose(choice) }, modifier = Modifier.fillMaxWidth()) { Text("确认填充") }
                        }
                    }
                }
            }
        }
    }
}

internal class KeyChoice(
    val label: String,
    val key: BitwardenVaultRepository.PasskeyItem? = null,
    val target: BitwardenVaultEntry? = null,
)

private suspend fun keyChoices(
    request: CheckedCredential.Key, ticket: CredentialTicket, session: Long,
): List<KeyChoice> {
    val repo = BitwardenVaultRepository
    return when (request) {
        is CheckedCredential.NewKey -> {
            val user = request.options.userName
            val existing = repo.vaultContents()?.takeIf { it.sessionId == session }?.entries.orEmpty()
            val web = CredentialOrigins.web(request.source.packageName, "https://" + request.rpId)
            val attached = repo.passkeys(session).mapTo(mutableSetOf()) { it.itemId }
            listOf(KeyChoice("新建登录条目")) + existing.filter { entry ->
                entry.type == 1 && entry.id !in attached && entry.revision.isNotBlank() &&
                    entry.unavailableReason.isBlank() && !entry.archived && !entry.deleted &&
                    user.isNotBlank() && user == entry.values["username"] &&
                    (request.source.matches(entry.uris) || web?.matches(entry.uris) == true)
            }.map { KeyChoice("保存到 " + it.title.displayText(), target = it) }
        }
        is CheckedCredential.ExistingKey -> repo.passkeys(session, request.options)
            .filter { key -> ticket.keyId == null || (key.itemId == ticket.itemId &&
                key.info.credentialId == ticket.keyId && key.revision == ticket.revision) }
            .map {
                val name = it.info.userName.ifBlank { it.info.userDisplayName }.ifBlank { "已保存的通行密钥" }
                val date = it.info.createdAt.take(10)
                KeyChoice(name.displayText() + if (date.isNotBlank()) "  ·  $date" else "", key = it)
            }
    }
}

@Composable
internal fun PasskeyConfirmation(
    request: CheckedCredential.Key, ticket: CredentialTicket, session: Long, recent: () -> Boolean,
    onCancel: () -> Unit, onConfirm: suspend (KeyChoice, Boolean) -> String?,
) {
    val activity = LocalActivity.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val repo = BitwardenVaultRepository
    val create = request is CheckedCredential.NewKey
    val biometric = repo.status(activity).biometric
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<List<KeyChoice>?>(null) }
    var selected by remember { mutableStateOf<KeyChoice?>(null) }
    var error by remember { mutableStateOf("") }
    var master by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    var useRecent by remember { mutableStateOf(recent()) }
    val title = if (create) "创建通行密钥" else "使用通行密钥"
    val action = if (create) "确认创建" else "确认登录"
    fun cancel() { if (!busy) onCancel() }
    BackHandler { cancel() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { master = "" }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { useRecent = false }
    LaunchedEffect(useRecent) {
        if (useRecent) {
            kotlinx.coroutines.delay(30_000L)
            useRecent = false
        }
    }
    LaunchedEffect(request, session) {
        try {
            val list = keyChoices(request, ticket, session)
            selected = list.singleOrNull()
            options = list
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { options = emptyList() }
    }
    fun active() = lifecycle.currentState == Lifecycle.State.RESUMED && ticket.valid(activity) &&
        repo.hasSession() && repo.sessionId.value == session
    fun submit(bio: Boolean) {
        val choice = selected ?: return
        if (busy || closed || !active()) return
        val secret = master
        master = ""
        error = ""
        busy = true
        scope.launch {
            try {
                val authenticated = when {
                    useRecent -> recent()
                    bio -> repo.unlockBiometric(activity, session, title) is BitwardenOperation.Success
                    else -> repo.verifyMaster(activity, secret, session)
                }
                useRecent = false
                if (!authenticated) {
                    error = "验证未完成，请重试或输入主密码。"
                    return@launch
                }
                if (!active() || selected !== choice) {
                    error = "密码库状态已变化，请返回后重试。"
                    closed = true
                    return@launch
                }
                closed = true
                error = onConfirm(choice, authenticated).orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                closed = true
                error = "未能完成操作，请先返回密码库同步检查。"
            } finally { busy = false }
        }
    }
    Scaffold(topBar = { VaultTitleBar(title, ::cancel) {} }) { insets ->
        Box(Modifier.padding(insets).consumeWindowInsets(insets).imePadding().fillMaxSize(), Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 520.dp).selectableGroup(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    VaultCard {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(request.rpId, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                            if (request is CheckedCredential.NewKey) {
                                Text(request.options.userName.displayText(), style = MaterialTheme.typography.titleMedium)
                            }
                            Text(request.source.uri, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (options == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (options?.isEmpty() == true) item {
                    Text("密码库中没有可用的匹配项，请先同步或选择其他方式登录。")
                }
                items(options.orEmpty()) { option ->
                    VaultCard {
                        Row(Modifier.fillMaxWidth().selectable(selected === option, enabled = !busy && !closed,
                            role = Role.RadioButton, onClick = { selected = option }).padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected === option, onClick = null)
                            Text(option.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (!closed && selected != null) {
                    if (useRecent) {
                        item { Button({ submit(false) }, Modifier.fillMaxWidth(), enabled = !busy) { Text(action) } }
                    } else {
                        if (biometric) item {
                            Button({ submit(true) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("使用生物识别验证") }
                        }
                        item {
                            VaultTextInput {
                                OutlinedTextField(
                                    value = master, onValueChange = { if (active()) master = it },
                                    label = { Text("Bitwarden 主密码") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                                    singleLine = true, enabled = !busy, visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        item { FilledTonalButton({ submit(false) }, Modifier.fillMaxWidth(),
                            enabled = !busy && master.isNotEmpty()) { Text(action) } }
                    }
                }
                item { TextButton(::cancel, Modifier.fillMaxWidth(), enabled = !busy) { Text("取消") } }
            }
        }
    }
}

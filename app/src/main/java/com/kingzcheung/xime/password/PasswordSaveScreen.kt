package com.kingzcheung.xime.password

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kingzcheung.xime.ui.theme.hapticAction
import com.kingzcheung.xime.ui.theme.hapticTapFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 只保留选项摘要。密码和现有条目的完整内容不进入页面状态。
private class PasswordSaveChoice(
    val id: String,
    val revision: String,
    val title: String,
    val account: String?,
    val multipleUris: Boolean,
)

internal object PasswordSavePolicy {
    fun masked(value: String): String? {
        if (value.isBlank()) return null
        val safe = value.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
        return if (safe.length < 4) "••••" else safe.take(1) + "••••" + safe.takeLast(2)
    }

    fun accepts(source: VerifiedCaller, username: String, item: BitwardenLoginItem): Boolean =
        source.matches(item.uris) && (username.isBlank() || item.username.isBlank() || username == item.username)

    fun eligible(
        source: VerifiedCaller,
        username: String,
        item: BitwardenLoginItem?,
        entry: BitwardenVaultEntry,
    ): Boolean {
        if (entry.type != 1 || entry.archived || entry.deleted || entry.unavailableReason.isNotEmpty() ||
            entry.revision.isBlank() || !VaultWrite.validId(entry.id) || !source.matches(entry.uris)
        ) return false
        if (item == null) {
            // Passwordless logins are excluded from Autofill. Require a positive account and URI match.
            return username.isNotBlank() && username == entry.values["username"] &&
                entry.values["password"] == "" && source.matches(entry.passwordlessUris)
        }
        return entry.id == item.id && accepts(source, username, item) &&
            entry.values["username"].orEmpty() == item.username && entry.values["password"] == item.password
    }

    fun draft(
        source: VerifiedCaller,
        username: String,
        password: String,
        existing: BitwardenVaultEntry?,
    ): BitwardenVaultEntry {
        require(password.length in 1..10_000 && username.length <= 10_000)
        if (existing != null) require(existing.type == 1 && !existing.deleted && !existing.archived &&
            existing.revision.isNotBlank() && existing.unavailableReason.isEmpty() && source.matches(existing.uris))
        val oldName = existing?.values?.get("username").orEmpty()
        require(oldName.isBlank() || username.isBlank() || oldName == username)
        val base = existing ?: BitwardenVaultEntry(
            title = if (source.webHost == null) source.packageName else source.uri.removePrefix("https://"),
            uris = listOf(source.uri),
        )
        return base.copy(values = base.values + mapOf(
            "username" to oldName.ifBlank { username },
            "password" to password,
        ))
    }
}

private suspend fun passwordSaveOptions(
    source: VerifiedCaller,
    username: String,
    session: Long,
): List<PasswordSaveChoice> = withContext(Dispatchers.Default) {
    val repo = BitwardenVaultRepository
    check(repo.hasSession() && repo.sessionId.value == session)
    // 复用填充索引。已禁止匹配或校验失败的网址不能成为更新入口。
    val matching = repo.unlockedItems().filter { PasswordSavePolicy.accepts(source, username, it) }.associateBy { it.id }
    if (matching.isEmpty() && username.isBlank()) return@withContext emptyList()
    val contents = checkNotNull(repo.vaultContents())
    check(contents.sessionId == session)
    contents.entries.mapNotNull { entry ->
        if (!PasswordSavePolicy.eligible(source, username, matching[entry.id], entry)) return@mapNotNull null
        val password = entry.values["password"].orEmpty()
        val account = entry.values["username"].orEmpty()
        PasswordSaveChoice(
            entry.id, entry.revision,
            entry.title.takeUnless { title ->
                password.isNotEmpty() && password in title || account.isNotBlank() && account in title
            } ?: "已保存的登录",
            PasswordSavePolicy.masked(account),
            entry.uris.any { !source.matches(listOf(it)) },
        )
    }
}

private suspend fun selectedLogin(
    source: VerifiedCaller,
    username: String,
    choice: PasswordSaveChoice,
    session: Long,
): BitwardenVaultEntry? = withContext(Dispatchers.Default) {
    val repo = BitwardenVaultRepository
    val contents = repo.vaultContents()?.takeIf { it.sessionId == session } ?: return@withContext null
    val item = repo.unlockedItems().singleOrNull { it.id == choice.id }
    contents.entries.singleOrNull {
        it.id == choice.id && it.revision == choice.revision && PasswordSavePolicy.eligible(source, username, item, it)
    }
}

@Composable
internal fun PasswordSaveScreen(
    source: VerifiedCaller,
    username: String,
    password: String,
    sessionId: Long,
    onCancel: () -> Unit,
    onSaved: () -> Unit,
    onKnownFailure: () -> Unit = {},
    beforeSave: suspend () -> Boolean = { true },
) {
    val repo = BitwardenVaultRepository
    val active by repo.sessionId.collectAsState()
    if (active != sessionId || !repo.hasSession()) {
        LaunchedEffect(sessionId) { onCancel() }
        return
    }
    val context = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var choices by remember(source, sessionId) { mutableStateOf<List<PasswordSaveChoice>?>(null) }
    var selected by remember(source, sessionId) { mutableStateOf<String?>(null) }
    var typedName by remember(source, sessionId) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val option = choices?.firstOrNull { it.id == selected }
    val canEnterName = username.isBlank() && (option?.account == null || typedName.isNotEmpty())
    val editable = !busy && !closed
    val canSave = editable && choices != null && (selected == "" || option != null)

    LaunchedEffect(source, sessionId) {
        if (repo.status(context).needsSync) {
            closed = true
            error = PendingVaultWrite.MESSAGE
            return@LaunchedEffect
        }
        if (password.length !in 1..10_000 || username.length > 10_000) {
            closed = true
            error = "登录信息不完整或超过长度限制，无法保存。"
            return@LaunchedEffect
        }
        try {
            val options = passwordSaveOptions(source, username, sessionId)
            choices = options
            if (options.isEmpty()) selected = ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            closed = true
            error = "无法核对现有登录条目。请重新打开密码库后再试。"
        }
    }

    fun cancel() {
        if (!busy) onCancel()
    }
    fun resumed() = owner.lifecycle.currentState == Lifecycle.State.RESUMED &&
        repo.hasSession() && repo.sessionId.value == sessionId

    fun save() {
        val rows = choices ?: return
        val choice = rows.firstOrNull { it.id == selected }
        if (busy || closed || (selected != "" && choice == null)) return
        if (!resumed()) {
            error = "请先返回前台并重新解锁密码库。"
            return
        }
        val name = if (username.isBlank()) typedName else username
        focus.clearFocus()
        busy = true
        error = ""
        scope.launch {
            try {
                val existing = choice?.let { selectedLogin(source, name, it, sessionId) }
                if (choice != null && existing == null) {
                    error = "条目已变化或用户名不匹配，请核对后重新选择。"
                    return@launch
                }
                if (!resumed() || !beforeSave() || !resumed()) {
                    closed = true
                    error = "保存请求已失效，请回到原应用重试。"
                    return@launch
                }
                val draft = PasswordSavePolicy.draft(source, name, password, existing)
                when (val result = repo.saveEntry(context, draft, expectedSessionId = sessionId)) {
                    is BitwardenOperation.Success -> {
                        closed = true
                        if (resumed()) onSaved() else onCancel()
                    }
                    is BitwardenOperation.Failure -> {
                        closed = result.applied || result.uncertain
                        if (!closed) onKnownFailure()
                        error = result.message
                    }
                    is BitwardenOperation.TwoFactorRequired -> {
                        closed = true
                        error = "请在密码管理中完成账户验证。"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                closed = true
                error = "无法确认保存结果。请先同步密码库，再检查此登录。"
            } finally {
                busy = false
            }
        }
    }

    BackHandler { cancel() }
    Scaffold(topBar = { VaultTitleBar("保存到 Bitwarden", ::cancel) {} }) { insets ->
        Box(
            Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().selectableGroup(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    val label = if (source.webHost == null) "应用包名" else "网站地址"
                    VaultCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            Text(source.uri, style = MaterialTheme.typography.titleMedium)
                            if (source.webHost != null) Text(
                                "浏览器 · ${source.packageName}", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PasswordSavePolicy.masked(username)?.let {
                                Text("用户名 · $it", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (choices == null && !closed) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (choices != null) {
                    item {
                        SaveOption(
                            selected == "", editable, "新建登录", "在个人密码库中另存一条登录，不改动已有条目。",
                        ) { selected = ""; error = "" }
                    }
                    itemsIndexed(choices.orEmpty(), key = { _, row -> row.id }) { index, row ->
                        SaveOption(
                            row.id == selected, editable, "更新 · ${row.title}",
                            "${row.account ?: "未填写用户名"} · 现有登录 ${index + 1}",
                        ) { selected = row.id; error = "" }
                    }
                    if (canEnterName) item {
                        VaultTextInput {
                            OutlinedTextField(
                                value = typedName,
                                onValueChange = { if (it.length <= 10_000) typedName = it },
                                label = { Text("补充用户名（可选）") },
                                enabled = editable,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().hapticTapFeedback(),
                            )
                        }
                    }
                    if (option != null) item {
                        Text(
                            when {
                                option.multipleUris -> "这条登录还用于其他地址。更新后，这些地址也会使用新密码。"
                                option.account == null && (username.isNotBlank() || typedName.isNotBlank()) ->
                                    "更新所选密码并补充缺失的用户名，其他信息保持不变。"
                                else -> "仅替换所选条目的密码，保留已有用户名和其他信息。"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (error.isNotBlank()) item {
                    Text(
                        error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    )
                }
                item {
                    if (!closed) {
                        Button(
                            onClick = { save() }, enabled = canSave,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(when {
                                busy -> "正在保存…"
                                option != null -> "确认更新所选密码"
                                selected == "" -> "确认新建登录"
                                else -> "请选择保存方式"
                            })
                        }
                    }
                    TextButton(onClick = { cancel() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (closed) "关闭" else "取消")
                    }
                }
            }
        }
    }
}

@Composable
private fun SaveOption(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    subtitle: String,
    onChoose: () -> Unit,
) {
    VaultCard {
        Row(
            Modifier.fillMaxWidth().selectable(
                selected = selected, enabled = enabled, role = Role.RadioButton, onClick = hapticAction(onChoose),
            ).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected, onClick = null, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

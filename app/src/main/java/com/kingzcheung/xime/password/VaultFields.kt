// Grouped rows adapted from LucentUI / Review, Copyright 2026 Chengeeker, MIT.
package com.kingzcheung.xime.password

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kingzcheung.xime.ui.theme.hapticAction
import com.kingzcheung.xime.ui.theme.hapticTapFeedback

private fun String.isSensitiveUri() = any { it == '?' || it == '#' || it == '@' }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun VaultTextInput(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        InterceptPlatformTextInput(
            interceptor = { request, next ->
                next.startInputMethod { info ->
                    request.createInputConnection(info).also {
                        info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
                }
            },
            content = content,
        )
    }
}

private val secretFields = BitwardenEntryCodec.sensitiveNames + "notes"

@Composable
private fun FieldsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        VaultCard(content = content)
    }
}

@Composable
private fun EntryFields(padding: PaddingValues, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(
            top = padding.calculateTopPadding() + 12.dp,
            bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
internal fun VaultEntryDetails(entry: BitwardenVaultEntry, folder: String, padding: PaddingValues, active: Boolean = true,
    busy: Boolean = false, onRemoveKey: (VaultKeySummary) -> Unit = {}, onRecycle: (Boolean) -> Unit = {},
) {
    val type = BitwardenEntryCodec.typeNames[entry.type] ?: "其他类型"
    var removal by remember(entry, active) { mutableStateOf<VaultKeySummary?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { removal = null }
    removal?.let { key ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text("移除通行密钥？") },
            text = { Text("将从 Bitwarden 永久移除 " + key.rpId + " 的这枚通行密钥，保留登录条目。请先确认你还有其他登录方式。") },
            confirmButton = {
                TextButton(onClick = hapticAction {
                    if (removal === key && active && !busy) {
                        removal = null
                        onRemoveKey(key)
                    }
                }) { Text("确认移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = hapticAction { removal = null }) { Text("取消") } },
        )
    }
    var revealed by remember(entry.id, entry.revision, active) { mutableStateOf<String?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { revealed = null }
    fun toggle(field: String) { if (active) revealed = if (revealed == field) null else field }
    EntryFields(padding) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                VaultAvatar(entry, 56.dp)
                Column(Modifier.padding(start = 16.dp).weight(1f)) {
                    Text(entry.title.ifBlank { "未命名条目" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(type, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (entry.favorite) Icon(Icons.Outlined.Star, "已收藏", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (entry.deleted && entry.canManageTrash) {
            item {
                VaultCard {
                    Text(
                        buildString {
                            if (entry.canRestore) append("恢复后会回到原来的分类。")
                            if (entry.canDelete) append("永久删除会从所有同步设备移除此条目，无法撤销。")
                        },
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                    if (entry.canRestore) {
                        Button(onClick = hapticAction { onRecycle(false) }, enabled = active && !busy,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { Text("恢复条目") }
                    }
                    if (entry.canDelete) {
                        TextButton(onClick = hapticAction { onRecycle(true) }, enabled = active && !busy,
                            modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                            Text("永久删除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            return@EntryFields
        }
        if (entry.unavailableReason.isNotEmpty()) {
            item { Text(entry.unavailableReason, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@EntryFields
        }
        if (entry.passkeys.isNotEmpty()) item {
            FieldsGroup("通行密钥") {
                entry.passkeys.forEachIndexed { index, key ->
                    if (index != 0) HorizontalDivider()
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(key.rpId, style = MaterialTheme.typography.titleMedium)
                        if (key.account.isNotBlank()) Text(key.account)
                        if (key.date.isNotBlank()) Text("创建于 " + key.date, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = hapticAction { removal = key }, enabled = active && !busy) {
                            Text("移除通行密钥", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        val fields = BitwardenEntryCodec.fields[entry.type].orEmpty().filterKeys { !entry.values[it].isNullOrEmpty() }
        if (fields.isNotEmpty()) item {
            FieldsGroup("${type}信息") {
                fields.forEach { (field, label) ->
                    VaultReadValue(label, entry.values.getValue(field), field in secretFields, revealed == field) { toggle(field) }
                }
            }
        }
        if (entry.uris.any(String::isNotBlank)) item {
            FieldsGroup("网址与应用") {
                entry.uris.filter(String::isNotBlank).forEachIndexed { index, uri ->
                    val label = if (uri.startsWith("androidapp://", true)) "应用" else "网址"
                    val key = "uri-$index"
                    VaultReadValue(label, uri, uri.isSensitiveUri(), revealed == key) { toggle(key) }
                }
            }
        }
        if (entry.notes.isNotEmpty()) item {
            FieldsGroup(if (entry.type == 2) "安全笔记" else "备注") {
                VaultReadValue("内容", entry.notes, true, revealed == "notes") { toggle("notes") }
            }
        }
        item {
            VaultCard { VaultReadValue("文件夹", folder.ifBlank { "无文件夹" }) }
        }
    }
}

@Composable
internal fun VaultReadValue(
    label: String,
    value: String,
    secret: Boolean = false,
    revealed: Boolean = false,
    onToggle: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                if (secret && !revealed) "••••••••" else value,
                Modifier.padding(top = 4.dp).semantics { if (secret) password() },
                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                fontFamily = if (secret && revealed) FontFamily.Monospace else null,
            )
        }
        if (secret) SecretButton(label, revealed, true, onToggle)
    }
}

@Composable
private fun SecretButton(label: String, revealed: Boolean, enabled: Boolean, toggle: () -> Unit) {
    IconButton(onClick = hapticAction(toggle), enabled = enabled) {
        Icon(if (revealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (revealed) "隐藏$label" else "显示$label")
    }
}

internal class VaultEditorControls {
    val revealed = mutableStateOf<String?>(null)
    val replace = mutableStateOf(false)

    fun reset() {
        revealed.value = null
        replace.value = false
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VaultEditor(
    draft: BitwardenVaultEntry,
    busy: Boolean,
    message: String,
    checkBeforeRetry: Boolean,
    padding: PaddingValues,
    active: Boolean,
    controls: VaultEditorControls,
    canSave: Boolean,
    onChange: ((BitwardenVaultEntry) -> BitwardenVaultEntry) -> Unit,
    onSave: () -> Unit,
    onReview: () -> Unit,
    onTrash: () -> Unit,
    folders: Map<String, String> = emptyMap(),
) {
    var revealed by controls.revealed
    var replace by controls.replace
    val editable = active && !busy && !checkBeforeRetry && draft.unavailableReason.isEmpty() && draft.type in BitwardenEntryCodec.fields
    fun toggle(field: String) { if (active) revealed = if (revealed == field) null else field }
    fun generate(confirmed: Boolean = false) {
        revealed = null
        onChange { latest ->
            val value = latest.values["password"].orEmpty()
            if (value.isNotEmpty() && (!confirmed || !replace || value != draft.values["password"])) {
                replace = true
                latest
            } else {
                replace = false
                latest.copy(values = latest.values + ("password" to generateVaultPassword(20)))
            }
        }
    }
    EntryFields(padding) {
        if (checkBeforeRetry) item {
            Text("保存结果未确认。草稿已设为只读，请返回列表同步后核对。", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = hapticAction(onReview)) { Text("核对云端条目") }
        } else if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (draft.id.isEmpty()) item {
            val canSwitch = draft.values.values.all(String::isEmpty) && draft.uris.all(String::isBlank)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BitwardenEntryCodec.fields.keys.forEach { type ->
                    val selected = draft.type == type
                    FilterChip(
                        selected = selected,
                        onClick = hapticAction {
                            if (!selected && canSwitch) onChange { latest ->
                                if (latest.values.values.all(String::isEmpty) && latest.uris.all(String::isBlank))
                                    latest.copy(type = type, values = emptyMap(), uris = emptyList())
                                else latest
                            }
                        },
                        label = { Text(BitwardenEntryCodec.typeNames.getValue(type)) },
                        enabled = editable && (canSwitch || selected),
                    )
                }
            }
            if (!canSwitch) Text("已有此类型的专属内容，清空后可切换类型。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            VaultCard {
                Spacer(Modifier.height(8.dp))
                EntryInput("名称", draft.title, editable, allowText = true) { title ->
                    onChange { it.copy(title = title) }
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(draft.favorite, enabled = editable, role = Role.Switch,
                        onValueChange = { checked -> onChange { it.copy(favorite = checked) } }).padding(horizontal = 16.dp).heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("收藏", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = draft.favorite, onCheckedChange = null, enabled = editable)
                }
            }
        }
        if (folders.isNotEmpty()) item {
            var open by remember { mutableStateOf(false) }
            val name = if (draft.folderId.isEmpty()) "无文件夹" else folders[draft.folderId] ?: "原文件夹"
            VaultCard {
                TextButton(onClick = hapticAction { open = true }, enabled = editable,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp)) {
                    Text("文件夹", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                    Text(name, Modifier.weight(1f, fill = false), maxLines = 2)
                }
                DropdownMenu(expanded = open && editable, onDismissRequest = { open = false }) {
                    (listOf("" to "无文件夹") + folders.toList().sortedBy { it.second }).forEach { (id, label) ->
                        DropdownMenuItem(text = { Text(label.ifBlank { "未命名文件夹" }) }, onClick = hapticAction {
                            open = false
                            onChange { it.copy(folderId = id) }
                        })
                    }
                }
            }
        }
        val fields = BitwardenEntryCodec.fields[draft.type].orEmpty()
        if (fields.isNotEmpty()) item {
            FieldsGroup("${BitwardenEntryCodec.typeNames[draft.type]}信息") {
                Spacer(Modifier.height(8.dp))
                fields.forEach { (field, label) ->
                    key(draft.type, field) {
                        val value = draft.values[field].orEmpty()
                        EntryInput(label, value, editable, multiline = field == "privateKey",
                            secret = field in secretFields, revealed = revealed == field,
                            onToggle = { toggle(field) }) {
                            if (field == "password") replace = false
                            onChange { current -> current.copy(values = current.values + (field to it)) }
                        }
                        if (field == "password") {
                            if (replace) {
                                Text("替换已有密码？保存后将同步到 Bitwarden。", Modifier.padding(horizontal = 16.dp),
                                    style = MaterialTheme.typography.bodyMedium)
                                FlowRow(Modifier.padding(horizontal = 8.dp)) {
                                    TextButton(onClick = hapticAction { replace = false }) { Text("取消") }
                                    TextButton(onClick = hapticAction { if (replace) generate(confirmed = true) }, enabled = editable) { Text("确认替换") }
                                }
                            } else TextButton(
                                modifier = Modifier.padding(horizontal = 8.dp),
                                onClick = hapticAction { generate() },
                                enabled = editable,
                            ) { Text("生成 20 位随机密码") }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        if (draft.type == 1) item {
            FieldsGroup("网址与应用") {
                Spacer(Modifier.height(8.dp))
                EntryInput("网址或 androidapp://包名", draft.uris.joinToString("\n"), editable, multiline = true,
                    secret = draft.uris.any { it.isSensitiveUri() }, revealed = revealed == "uris", onToggle = { toggle("uris") }) {
                    onChange { current -> current.copy(uris = it.split('\n')) }
                }
                val conflict = draft.hasUriConflict
                Text(
                    if (conflict) "旧地址有匹配规则或缺少校验。请保留旧地址，或先单独删除并保存，再添加新地址。新地址使用默认匹配规则。"
                    else "每行填写一个地址",
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (conflict) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            VaultCard {
                Spacer(Modifier.height(8.dp))
                EntryInput(if (draft.type == 2) "安全笔记" else "备注", draft.notes, editable, multiline = true,
                    secret = true, revealed = revealed == "notes", onToggle = { toggle("notes") }) {
                    onChange { current -> current.copy(notes = it) }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        item {
            Button(onClick = hapticAction(onSave), enabled = canSave, modifier = Modifier.fillMaxWidth()) {
                Text("保存到 Bitwarden")
            }
        }
        if (draft.id.isNotEmpty() && draft.canDelete) item {
            TextButton(onClick = hapticAction { revealed = null; onTrash() }, enabled = editable,
                modifier = Modifier.fillMaxWidth()) { Text("移入 Bitwarden 回收站", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun EntryInput(
    label: String,
    value: String,
    enabled: Boolean,
    multiline: Boolean = false,
    allowText: Boolean = false,
    secret: Boolean = false,
    revealed: Boolean = false,
    onToggle: () -> Unit = {},
    onValueChange: (String) -> Unit,
) {
    // Never place editor state in the saved instance bundle. Reveal outside the selectable field.
    VaultTextInput {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = value, onValueChange = onValueChange, enabled = enabled,
                modifier = Modifier.weight(1f).hapticTapFeedback(),
                label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 2 else 1,
                maxLines = if (multiline) 6 else 1,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (allowText && !secret) KeyboardType.Text else KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            )
            if (secret) SecretButton(label, revealed, enabled && value.isNotEmpty(), onToggle)
        }
        if (secret && revealed && value.isNotEmpty()) Text(
            value, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).semantics { password() },
            style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace,
        )
    }
}

// Grouped rows and search adapted from LucentUI and Review, Copyright 2026 Chengeeker, MIT.
package com.kingzcheung.xime.password

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.ui.settings.settingsCardColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private fun vaultTypeIcon(type: Int): ImageVector = when (type) {
    1 -> Icons.Outlined.Language
    2 -> Icons.Outlined.Description
    3 -> Icons.Outlined.CreditCard
    4 -> Icons.Outlined.Badge
    5 -> Icons.Outlined.Key
    6 -> Icons.Outlined.AccountBalance
    7 -> Icons.Outlined.DirectionsCar
    else -> Icons.Outlined.Article
}

@Composable
internal fun VaultCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.settingsCardColor()) {
        Column(content = content)
    }
}

internal fun String.vaultInitial(): String = trimStart().let {
    if (it.isEmpty()) "" else it.substring(0, it.offsetByCodePoints(0, 1)).uppercase().takeIf { s -> s.length <= 2 }.orEmpty()
}

@Composable
internal fun VaultAvatar(entry: BitwardenVaultEntry, size: Dp = 40.dp) {
    val scheme = MaterialTheme.colorScheme
    val pair = when ((entry.title.hashCode().ushr(1)) % 3) {
        0 -> scheme.primaryContainer to scheme.onPrimaryContainer
        1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    Box(Modifier.size(size).background(pair.first, CircleShape).clearAndSetSemantics {}, Alignment.Center) {
        val initial = entry.title.vaultInitial()
        if (entry.type == 1 && initial.isNotBlank()) {
            Text(initial, color = pair.second, maxLines = 1, fontWeight = FontWeight.Bold,
                fontSize = if (size > 40.dp) 22.sp else 16.sp)
        } else Icon(vaultTypeIcon(entry.type), null, tint = pair.second)
    }
}

@Composable
internal fun VaultSearch(text: String, onText: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 18.125.sp, color = colors.onSurface)
    VaultTextInput {
        BasicTextField(
            value = text,
            onValueChange = onText,
            modifier = modifier.fillMaxWidth().heightIn(min = 40.dp)
                .background(colors.surfaceContainerHighest.copy(alpha = .5f), RoundedCornerShape(20.dp))
                .semantics { contentDescription = hint },
            textStyle = style, singleLine = true, cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        ) { input ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(38.dp, 40.dp), Alignment.Center) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
                Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) Text(hint, fontSize = 14.sp, color = colors.onSurfaceVariant.copy(alpha = .6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
                if (text.isNotEmpty()) {
                    IconButton({ focus.clearFocus(); onText("") }, Modifier.width(36.dp).height(40.dp)) { Icon(Icons.Outlined.Close, "清空搜索", Modifier.size(18.dp)) }
                }
            }
        }
    }
}

@Composable
private fun VaultShortcut(
    filter: VaultBrowseFilter, count: Int, enabled: Boolean, modifier: Modifier, onSelect: (VaultBrowseFilter) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val all = filter == allEntries
    val tint = if (all) colors.onPrimaryContainer else colors.onTertiaryContainer
    Surface(modifier, shape = RoundedCornerShape(24.dp),
        color = if (all) colors.primaryContainer else colors.tertiaryContainer, contentColor = tint) {
        Column(Modifier.clickable(enabled = enabled, role = Role.Button) { onSelect(filter) }.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (all) Icons.Outlined.GridView else Icons.Outlined.StarOutline, null)
                Spacer(Modifier.weight(1f))
                Text(count.toString(), fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Text(filter.title, fontSize = 15.sp, lineHeight = 20.25.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun VaultHeading(title: String) {
    Text(title, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

private fun itemShape(index: Int, total: Int) = RoundedCornerShape(
    topStart = if (index == 0) 24.dp else 0.dp, topEnd = if (index == 0) 24.dp else 0.dp,
    bottomStart = if (index == total - 1) 24.dp else 0.dp, bottomEnd = if (index == total - 1) 24.dp else 0.dp,
)

private fun LazyListScope.categoryRows(
    title: String, filters: List<VaultBrowseFilter>, catalog: VaultCatalog, enabled: Boolean, onSelect: (VaultBrowseFilter) -> Unit,
) {
    item { VaultHeading(title) }
    itemsIndexed(filters) { index, filter ->
        val colors = MaterialTheme.colorScheme
        val icon = when (filter.kind) {
            VaultBrowseFilter.Kind.Archived -> Icons.Outlined.Inventory2
            VaultBrowseFilter.Kind.Trash -> Icons.Outlined.DeleteOutline
            VaultBrowseFilter.Kind.Folder -> Icons.Outlined.Folder
            else -> vaultTypeIcon(filter.type)
        }
        Row(
            Modifier.fillMaxWidth().clip(itemShape(index, filters.size)).background(colors.settingsCardColor())
                .clickable(enabled = enabled, role = Role.Button) { onSelect(filter) }
                .padding(horizontal = 16.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = colors.primary)
            Text(filter.title, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).weight(1f),
                fontSize = 15.sp, lineHeight = 20.25.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(catalog.count(filter).toString(), fontSize = 14.sp, color = colors.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.padding(start = 8.dp).size(20.dp), tint = colors.outline)
        }
    }
}

internal fun LazyListScope.vaultOverview(
    catalog: VaultCatalog, enabled: Boolean, onSelect: (VaultBrowseFilter) -> Unit,
) {
    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VaultShortcut(allEntries, catalog.count(allEntries), enabled, Modifier.weight(1f), onSelect)
            VaultShortcut(favorites, catalog.count(favorites), enabled, Modifier.weight(1f), onSelect)
        }
    }
    categoryRows("类型", catalog.types, catalog, enabled, onSelect)
    categoryRows("文件夹", catalog.folders, catalog, enabled, onSelect)
    categoryRows("隐藏的项目", listOf(archive, trash), catalog, enabled, onSelect)
}

@Composable
private fun CodeLine(secret: String, seconds: Long) {
    val period = remember(secret) { VaultTotp.code(secret, seconds)?.period ?: 30 }
    val code = remember(secret, seconds / period) { VaultTotp.code(secret, seconds) }
    if (code == null) {
        Text("不支持的验证码格式", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        return
    }
    val remaining = period - (seconds % period).toInt()
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val group = (code.value.length + 1) / 2
        Text(code.value.chunked(group).joinToString(" "), Modifier.weight(1f).semantics { password() },
            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 20.sp,
            lineHeight = 26.sp, fontFamily = FontFamily.Monospace)
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(progress = { remaining.toFloat() / code.period }, modifier = Modifier.size(32.dp),
                strokeWidth = 2.dp, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
            Text(remaining.toString(), fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun VaultResults(
    catalog: VaultCatalog,
    filter: VaultBrowseFilter,
    query: String,
    order: VaultOrder,
    onOrder: (VaultOrder) -> Unit,
    listState: LazyListState,
    padding: PaddingValues,
    showCodes: Boolean,
    selected: String?,
    enabled: Boolean,
    onOpen: (BitwardenVaultEntry) -> Unit,
) {
    val rows = remember(catalog, filter, query, order) { catalog.results(filter, query, order) }
    val isCodeList = filter == codes
    val clock = produceState(0L, showCodes, rows.isNotEmpty()) {
        if (isCodeList && showCodes && rows.isNotEmpty()) {
            while (isActive) {
                value = System.currentTimeMillis() / 1000
                delay(1000 - System.currentTimeMillis() % 1000)
            }
        } else value = 0L
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = padding) {
        item {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${rows.size} 个条目", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleSmall)
                Box {
                    var open by remember { mutableStateOf(false) }
                    TextButton(onClick = { open = true }) {
                        Icon(Icons.Outlined.Sort, null, Modifier.size(18.dp))
                        Text(order.title, Modifier.padding(start = 6.dp))
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        VaultOrder.entries.forEach {
                            DropdownMenuItem(text = { Text(it.title) }, onClick = { open = false; onOrder(it) })
                        }
                    }
                }
            }
        }
        if (rows.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(if (isCodeList) Icons.Outlined.Schedule else Icons.Outlined.SearchOff, null,
                    Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                Text(when {
                    query.isNotBlank() -> "没有匹配的条目"
                    isCodeList -> "暂无可用的验证码"
                    else -> "此分类没有条目"
                }, Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                if (isCodeList && query.isBlank()) Text("为登录条目添加验证器密钥后，验证码会显示在这里。", Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        itemsIndexed(rows) { index, entry ->
            val colors = MaterialTheme.colorScheme
            val available = entry.unavailableReason.isBlank() || entry.deleted && entry.canManageTrash
            val highlighted = selected == entry.id
            Row(
                Modifier.fillMaxWidth().clip(itemShape(index, rows.size))
                    .background(if (highlighted) colors.secondaryContainer else colors.settingsCardColor())
                    .clickable(enabled = enabled && available, role = Role.Button) { onOpen(entry) }
                    .padding(horizontal = 16.dp).heightIn(min = 72.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaultAvatar(entry)
                Column(Modifier.weight(1f).padding(start = 16.dp, top = 12.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.title.ifBlank { "未命名条目" }, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontSize = 15.sp, lineHeight = 20.25.sp, fontWeight = FontWeight.SemiBold)
                        if (entry.favorite) Icon(Icons.Outlined.Star, "已收藏", Modifier.size(18.dp), tint = colors.primary)
                    }
                    val subtitle = entry.unavailableReason.ifEmpty {
                        entry.values["username"].orEmpty().ifBlank { BitwardenEntryCodec.typeNames[entry.type] ?: "其他类型" }
                    }
                    Text(subtitle, fontSize = 12.5.sp, lineHeight = 17.5.sp, maxLines = if (available) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    if (isCodeList && showCodes && available && clock.value > 0L) CodeLine(entry.values["totp"].orEmpty(), clock.value)
                }
            }
        }
    }
}

// Motion, bar and reading panes adapted from LucentUI and Review, Copyright 2026 Chengeeker, MIT.
package com.kingzcheung.xime.password

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kingzcheung.xime.ui.theme.hapticAction
import java.text.DateFormat
import java.util.Date

private val easeOut = CubicBezierEasing(.215f, .61f, .355f, 1f)
private val easeIn = CubicBezierEasing(.55f, .055f, .675f, .19f)

private fun Modifier.activePage(active: Boolean) = if (active) this else
    focusProperties { canFocus = false }.clearAndSetSemantics {}.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

@Composable
private fun VaultPages(selected: Int, content: @Composable (Int) -> Unit) {
    val visited = remember { mutableStateListOf(selected) }
    val initial = remember { mutableMapOf(selected to 0f) }
    var previous by remember { mutableIntStateOf(selected) }
    val outgoing = remember(selected) { previous }
    SideEffect {
        if (selected !in visited) {
            initial[selected] = if (selected > previous) 1f else -1f
            visited.add(selected)
        }
        previous = selected
    }
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        visited.forEach { page -> key(page) {
            val target = when {
                page == selected -> 0f
                page < selected -> -1f
                else -> 1f
            }
            val x = remember { Animatable(initial[page] ?: 0f) }
            val rendered = page == selected || page == outgoing
            LaunchedEffect(target, rendered) {
                if (rendered) x.animateTo(target, tween(260, easing = easeOut)) else x.snapTo(target)
            }
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationX = x.value * width * dir
                alpha = if (rendered) 1f else 0f
            }.activePage(page == selected)) {
                content(page)
            }
        } }
    }
}

// 退出时只保留已遮盖的只读画面，锁定时整棵页面树会立即销毁。
@Composable
private fun VaultSheet(
    entry: BitwardenVaultEntry?,
    covered: Boolean = false,
    content: @Composable (BitwardenVaultEntry, Boolean) -> Unit,
) {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    AnimatedVisibility(
        visible = entry != null,
        enter = slideInHorizontally(tween(320, easing = easeOut)) { it * direction },
        exit = slideOutHorizontally(tween(220, easing = easeIn)) { it * direction },
    ) {
        var previous by remember { mutableStateOf(entry) }
        val current = entry ?: previous ?: return@AnimatedVisibility
        if (entry != null) SideEffect { previous = entry }
        val active = entry != null && !covered
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).activePage(active), Alignment.TopCenter) {
            content(current, active)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VaultTitleBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    TopAppBar(
        title = {
            Text(title, Modifier.padding(start = 16.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        navigationIcon = {
            IconButton(onClick = hapticAction(onBack)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
        },
        actions = actions, expandedHeight = 56.dp,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
    )
}

@Composable
private fun AccountActions(
    status: BitwardenVaultStatus, busy: Boolean, syncInMenu: Boolean, onSync: () -> Unit, onLock: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    if (!syncInMenu) IconButton(onClick = hapticAction(onSync), enabled = !busy) {
        Icon(Icons.Outlined.Sync, "同步密码库")
    }
    Box(Modifier.padding(end = 4.dp)) {
        IconButton({ menu = true }, Modifier.semantics { contentDescription = "账户和锁定" }) {
            Box(Modifier.size(32.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
                Text(status.email.vaultInitial(), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colors.onPrimaryContainer)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.widthIn(max = 320.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(status.email, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val date = remember(status.lastSyncAt) {
                    if (status.lastSyncAt > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(status.lastSyncAt)) else ""
                }
                if (status.needsSync) Text(PendingVaultWrite.MESSAGE, color = colors.error,
                    style = MaterialTheme.typography.bodySmall)
                Text(if (date.isBlank()) "尚未同步" else "上次同步  $date", Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text("登录 ${status.loginCount} 条 · 可自动填充 ${status.autofillCount} 条",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (syncInMenu) DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Sync, null) },
                text = { Text("同步密码库") },
                enabled = !busy,
                onClick = { menu = false; onSync() },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                text = { Text("锁定密码库") },
                onClick = { menu = false; onLock() },
            )
        }
    }
}

@Composable
internal fun LockedVault(
    configured: Boolean, busy: Boolean, padding: PaddingValues,
    onUnlock: (String) -> Unit, onSettings: () -> Unit,
    credentialRequest: Boolean = false, account: String = "", error: String = "",
    onBiometric: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var password by remember { mutableStateOf("") }
    val owner = LocalLifecycleOwner.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { password = "" }
    val focus = LocalFocusManager.current
    fun submit() {
        if (busy || password.isEmpty() || owner.lifecycle.currentState != Lifecycle.State.RESUMED) return
        val value = password
        password = ""
        focus.clearFocus()
        onUnlock(value)
    }
    LazyColumn(Modifier.widthIn(max = 520.dp).fillMaxSize(), contentPadding = padding,
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Box(Modifier.padding(top = 12.dp).size(64.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(32.dp), tint = colors.onPrimaryContainer)
            }
        }
        item {
            Text(when {
                credentialRequest -> "解锁 Xime 密码库"
                configured -> "密码库已锁定"
                else -> "连接 Bitwarden"
            }, style = MaterialTheme.typography.titleLarge)
        }
        item {
            VaultCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (configured) {
                        if (onBiometric != null) {
                            Button(onClick = {
                                password = ""
                                focus.clearFocus()
                                if (!busy && owner.lifecycle.currentState == Lifecycle.State.RESUMED) onBiometric()
                            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Text("使用生物识别解锁")
                            }
                        }
                        if (account.isNotBlank()) Text(account, style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant)
                        VaultTextInput {
                            OutlinedTextField(
                                value = password, onValueChange = {
                                    if (owner.lifecycle.currentState == Lifecycle.State.RESUMED && !busy) password = it
                                }, label = { Text("主密码") },
                                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { submit() }),
                                visualTransformation = PasswordVisualTransformation(),
                            )
                        }
                        if (error.isNotBlank()) Text(error, color = colors.error, style = MaterialTheme.typography.bodySmall)
                        Button(onClick = ::submit, enabled = !busy && password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text(if (credentialRequest) "解锁并继续" else "解锁")
                        }
                    } else {
                        Text("在密码管理中连接你的账户，即可查看条目和验证码。", color = colors.onSurfaceVariant)
                    }
                    FilledTonalButton(onClick = onSettings, enabled = !busy || credentialRequest, modifier = Modifier.fillMaxWidth()) {
                        Text(when {
                            credentialRequest -> "取消"
                            configured -> "管理账户"
                            else -> "前往密码管理"
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun Confirmation(trash: Boolean, uncertain: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (uncertain) "返回并同步？" else if (trash) "移入回收站？" else "放弃更改？") },
        text = { Text(when {
            uncertain -> "云端可能已收到更改。返回会丢弃本机草稿并重新同步，请核对结果后再编辑。"
            trash -> "此条目将移至 Bitwarden 账户的回收站。"
            else -> "本次编辑的内容尚未保存。"
        }) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(if (uncertain) "返回并同步" else if (trash) "移入回收站" else "放弃更改", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(if (uncertain) "查看草稿" else "继续编辑") } },
    )
}

private class RecycleRequest(val item: BitwardenVaultEntry, val erase: Boolean)

@Composable
internal fun VaultWorkspace(
    state: VaultEditorState,
    onExit: () -> Unit,
    onSettings: () -> Unit,
    onUnlock: (String) -> Unit,
    onSync: () -> Unit,
    onLock: () -> Unit,
    onSave: (BitwardenVaultEntry) -> Unit,
    onTrash: (BitwardenVaultEntry) -> Unit,
    onRecycle: (BitwardenVaultEntry, Boolean) -> Unit,
    onRemoveKey: (BitwardenVaultEntry, VaultKeySummary) -> Unit = { _, _ -> },
    onBiometric: (() -> Unit)? = null,
) = key(state.generation) {
    var editSession by remember { mutableIntStateOf(0) }
    val editor = editSession
    val pending = state.confirmation
    var previewReady by remember { mutableStateOf(state.tab == 0 && state.draft == null && state.viewingEntry == null) }
    var order by remember { mutableStateOf(VaultOrder.Favorite) }
    var unlockAttempt by remember { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current
    val generation = state.generation
    val owner = LocalLifecycleOwner.current
    val lifecycle by owner.lifecycle.currentStateFlow.collectAsState()
    val current = state.contents
    val catalog = remember(current) { current?.let(::VaultCatalog) }
    val active = state.unlocked
    val mutationsDisabled = state.busy || state.status.needsSync
    val detail = state.viewingEntry
    val draft = state.draft
    var recycle by remember(current, detail) { mutableStateOf<RecycleRequest?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { recycle = null }
    fun removeKey(entry: BitwardenVaultEntry, key: VaultKeySummary) {
        if (active && state.unlocked && !state.busy && !state.status.needsSync && generation == state.generation &&
            state.contents === current && state.viewingEntry === entry && state.draft == null &&
            !state.checkBeforeRetry && current?.entries?.any { it === entry } == true &&
            entry.passkeys.any { it === key } && owner.lifecycle.currentState == Lifecycle.State.RESUMED
        ) onRemoveKey(entry, key)
    }
    fun canRecycle(entry: BitwardenVaultEntry, erase: Boolean): Boolean = active && state.unlocked && !state.busy && !state.status.needsSync &&
        generation == state.generation && state.contents === current && state.viewingEntry === entry &&
        state.draft == null && entry.deleted && (if (erase) entry.canDelete else entry.canRestore) && !state.checkBeforeRetry &&
        current?.entries?.any { it === entry } == true && owner.lifecycle.currentState == Lifecycle.State.RESUMED
    fun requestRecycle(entry: BitwardenVaultEntry, erase: Boolean) {
        if (recycle == null && canRecycle(entry, erase)) recycle = RecycleRequest(entry, erase)
    }
    val controls = remember(editor, draft?.id, draft?.type) { VaultEditorControls() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { controls.reset() }
    val filter = state.filter
    val tab = state.tab
    val query = if (tab == 1) state.codeQuery else state.query
    val showNav = draft == null && detail == null
    val showSearch = active && showNav && tab != 2
    LaunchedEffect(showNav, tab) {
        if (!showNav || tab != 0) previewReady = false
        else if (!previewReady) {
            kotlinx.coroutines.delay(300)
            previewReady = true
        }
    }
    val showAdd = showNav && active && !state.status.needsSync && tab == 0 && filter != archive && filter != trash &&
        (filter?.kind != VaultBrowseFilter.Kind.Type || filter.type in BitwardenEntryCodec.fields)
    val home = rememberLazyListState()
    val list = rememberLazyListState()
    val tokens = rememberLazyListState()
    val title = when {
        draft != null -> if (draft.id.isEmpty()) "新增条目" else "编辑条目"
        detail != null -> "条目详情"
        tab == 2 -> "密码生成器"
        tab == 1 -> "验证码"
        active && filter != null -> filter.title
        else -> "我的密码库"
    }
    fun select(next: Int) {
        if (state.draft != null || state.viewingEntry != null || generation != state.generation) return
        focus.clearFocus()
        unlockAttempt++
        if (next == state.tab && next == 0) { state.filter = null; state.query = "" }
        if (next != state.tab) state.directTab = 0
        state.tab = next
    }
    fun requestConfirmation(trash: Boolean) {
        if (state.confirmation != null || state.draft == null || state.busy || !state.unlocked ||
            generation != state.generation || editor != editSession || (trash && state.checkBeforeRetry)) return
        state.requestConfirmation(editor, trash)
    }
    fun back() {
        focus.clearFocus()
        when {
            state.draft != null -> requestConfirmation(trash = false)
            state.viewingEntry != null -> state.viewingEntry = null
            state.tab == 1 && state.codeQuery.isNotEmpty() -> state.codeQuery = ""
            state.tab != 0 && state.tab == state.directTab -> onExit()
            state.tab != 0 -> select(0)
            state.query.isNotEmpty() -> state.query = ""
            state.filter != null -> state.filter = null
            else -> onExit()
        }
    }
    fun open(entry: BitwardenVaultEntry) {
        if (!state.unlocked || state.busy || (entry.unavailableReason.isNotBlank() && !(entry.deleted && entry.canManageTrash)) || state.draft != null ||
            generation != state.generation || tab != state.tab) return
        focus.clearFocus()
        state.message = ""
        state.viewingEntry = entry
    }
    fun edit(entry: BitwardenVaultEntry): Boolean {
        if (!state.unlocked || state.busy || state.status.needsSync || state.draft != null || generation != state.generation ||
            tab != state.tab || detail !== state.viewingEntry || owner.lifecycle.currentState != Lifecycle.State.RESUMED) return false
        focus.clearFocus()
        state.message = ""
        state.checkBeforeRetry = false
        editSession++
        state.draft = entry
        return true
    }
    fun currentDraft(expected: BitwardenVaultEntry) = state.draft?.takeIf {
        state.confirmation == null && !state.busy && !state.status.needsSync && !state.checkBeforeRetry && state.unlocked &&
            state.generation == generation && editor == editSession && it.id == expected.id && it.type == expected.type &&
            it.unavailableReason.isEmpty() && it.type in BitwardenEntryCodec.fields
    }
    fun readyToSave() = draft?.let { currentDraft(it) }?.takeIf { entry ->
        !controls.replace.value && entry.title.isNotBlank() && !entry.hasUriConflict &&
            (entry.type != 5 || !entry.values["privateKey"].isNullOrBlank()) &&
            (entry.id.isEmpty() || (entry.id == state.viewingEntry?.id && entry != state.viewingEntry))
    }
    fun saveDraft() {
        if (owner.lifecycle.currentState != Lifecycle.State.RESUMED) return
        val current = readyToSave() ?: return
        controls.reset()
        focus.clearFocus()
        onSave(current)
    }
    val canSave = lifecycle == Lifecycle.State.RESUMED && readyToSave() != null
    BackHandler { back() }
    pending?.let { request ->
        if (draft != null) key(request) {
            DisposableEffect(Unit) { onDispose { state.dismiss(request) } }
            Confirmation(request.trash, request.uncertain, onCancel = {
                state.dismiss(request)
            }) {
                val latest = state.confirm(request, editSession) ?: return@Confirmation
                if (request.uncertain) {
                    state.draft = null
                    state.viewingEntry = null
                    state.checkBeforeRetry = false
                    state.message = ""
                    state.tab = 0
                    onSync()
                } else if (request.trash) onTrash(latest) else {
                    state.draft = null
                    state.message = ""
                }
            }
        }
    }
    if (state.checkBeforeRetry && draft != null && state.message.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { state.message = "" },
            title = { Text("请先核对云端条目") },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = { state.message = "" }) { Text("知道了") } },
        )
    }
    recycle?.let { request ->
        fun dismiss() { if (recycle === request) recycle = null }
        val erase = request.erase
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(if (erase) "永久删除此条目？" else "从回收站恢复？") },
            text = {
                Column {
                    Text(request.item.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(if (erase) "此操作会删除 Bitwarden 云端数据，不能撤销。" else "恢复后将重新参与同步和匹配。")
                }
            },
            confirmButton = {
                TextButton(onClick = hapticAction {
                    if (recycle === request && canRecycle(request.item, erase)) {
                        dismiss()
                        onRecycle(request.item, erase)
                    }
                }) {
                    if (erase) Text("确认永久删除", color = MaterialTheme.colorScheme.error) else Text("确认恢复")
                }
            },
            dismissButton = { TextButton(onClick = hapticAction(::dismiss)) { Text("取消") } },
        )
    }
    if (state.checkBeforeRetry && draft == null && detail != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("请先核对云端条目") },
            text = { Text(state.message.ifEmpty { "云端操作结果待核实，请同步后再查看。" }) },
            confirmButton = {
                TextButton(onClick = {
                    state.viewingEntry = null
                    state.message = ""
                    onSync()
                }) { Text("返回并同步") }
            },
        )
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message, draft != null, state.status.needsSync, state.busy, showNav, active) {
        val value = state.message
        if (state.status.needsSync && active && showNav && !state.busy) {
            val result = snackbar.showSnackbar(value.ifBlank { PendingVaultWrite.MESSAGE }, actionLabel = "同步",
                withDismissAction = true, duration = SnackbarDuration.Indefinite)
            if (result == SnackbarResult.ActionPerformed && generation == state.generation) onSync()
        } else if (value.isNotBlank() && !state.checkBeforeRetry) {
            snackbar.showSnackbar(value, withDismissAction = true, duration = SnackbarDuration.Short)
            if (state.message == value && !state.checkBeforeRetry) state.message = ""
        }
    }
    LaunchedEffect(state.query, filter, order) { list.scrollToItem(0) }
    LaunchedEffect(state.codeQuery, order) { tokens.scrollToItem(0) }
    val bg = MaterialTheme.colorScheme.background
    // Decrypted values, search terms and generated passwords never enter the Activity state bundle.
    CompositionLocalProvider(
        LocalSaveableStateRegistry provides null,
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().background(bg).imePadding()) {
            val wide = maxWidth >= 840.dp && maxHeight >= 480.dp && maxWidth > maxHeight
            val split = wide && active && (tab == 1 || tab == 0 && (filter != null || query.isNotBlank()))
            val pane = (maxWidth * .41f).coerceIn(320.dp, 560.dp) - 8.dp
            val systemTop = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
            val nav = vaultNavigationInset()
            val safeBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val compact = maxHeight < 360.dp && WindowInsets.ime.getBottom(LocalDensity.current) > 0
            val bottom = if (showNav && !compact) nav else safeBottom
            val header = systemTop + 56.dp
            val search = if (active && tab != 2 && (!split || showNav)) with(LocalDensity.current) { 16.dp + maxOf(40.dp, 20.sp.toDp()) } else 0.dp
            val padding = PaddingValues(start = 16.dp, end = 16.dp, top = header + search + 8.dp,
                bottom = (if (compact) safeBottom else nav) + 16.dp)
            val body = PaddingValues(top = header, bottom = safeBottom)
            val horizontal = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
            // 留出返回键、三项操作和“我的密码库”五个字的宽度。
            val syncInMenu = showAdd && with(LocalDensity.current) {
                val sides = horizontal.getLeft(this, LocalLayoutDirection.current) +
                    horizontal.getRight(this, LocalLayoutDirection.current)
                maxWidth - sides.toDp() < 232.dp + 18.sp.toDp() * 5
            }
            VaultBackdropHost(
                captureAllowed = active && showNav && previewReady && tab == 0 && lifecycle == Lifecycle.State.RESUMED,
                overlay = {
                    // 详情和编辑始终在磨砂取样层之外。
                    Box(Modifier.fillMaxSize().windowInsetsPadding(horizontal).clipToBounds()) {
                        VaultSheet(detail.takeUnless { split }, covered = draft != null) { shown, visible ->
                            key(shown.id) {
                                VaultEntryDetails(shown, current?.folders?.get(shown.folderId).orEmpty(), body, visible, mutationsDisabled,
                                    onRemoveKey = { removeKey(shown, it) }) {
                                    requestRecycle(shown, it)
                                }
                            }
                        }
                        VaultSheet(draft) { shown, visible ->
                            fun editable() = if (visible) currentDraft(shown) else null
                            key(editor) {
                                VaultEditor(shown, state.busy, state.message, state.checkBeforeRetry, body, visible,
                                    controls = controls, canSave = visible && canSave, folders = current?.folders.orEmpty(),
                                    onChange = { update -> editable()?.let { state.draft = update(it) } },
                                    onSave = { if (visible) saveDraft() },
                                    onReview = { if (state.checkBeforeRetry && visible) requestConfirmation(trash = false) },
                                    onTrash = { if (editable() != null) requestConfirmation(trash = true) },
                                )
                            }
                        }
                    }
                    VaultHeaderSurface(Modifier.align(Alignment.TopCenter)) {
                        VaultTitleBar(title, { back() }) {
                            when {
                                draft != null -> key(editor, draft.type) {
                                    IconButton(onClick = hapticAction { saveDraft() }, enabled = canSave) {
                                        Icon(Icons.Outlined.Check, "保存到 Bitwarden")
                                    }
                                }
                                detail != null -> if (detail.unavailableReason.isEmpty()) {
                                    IconButton({ edit(detail) }, enabled = !mutationsDisabled) { Icon(Icons.Outlined.Edit, "编辑条目") }
                                }
                                active -> {
                                    if (showAdd) {
                                        IconButton(onClick = hapticAction {
                                            if (filter == state.filter) edit(newVaultDraft(filter, current?.folders.orEmpty()))
                                        }, enabled = !state.busy) {
                                            Icon(Icons.Outlined.Add, "新增条目")
                                        }
                                    }
                                    AccountActions(state.status, state.busy, syncInMenu, onSync, onLock)
                                }
                            }
                        }
                        if (showSearch) {
                            Box(Modifier.fillMaxWidth().windowInsetsPadding(horizontal), Alignment.Center) {
                                key(tab, filter) {
                                    VaultSearch(query, { value ->
                                        if (generation == state.generation && state.tab == tab && state.unlocked &&
                                            state.filter == filter && state.viewingEntry == null && state.draft == null) {
                                            if (tab == 1) state.codeQuery = value else state.query = value
                                        }
                                    }, if (tab == 1) "搜索验证码" else if (filter == null) "搜索密码库" else "在此分类中搜索",
                                        Modifier.widthIn(max = if (split) androidx.compose.ui.unit.Dp.Infinity else 720.dp)
                                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp))
                                }
                            }
                        }
                        if (state.busy && draft == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (showNav && !compact) {
                        VaultNavigation(tab, { select(it) }, Modifier.align(Alignment.BottomCenter))
                    }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom))
                },
            ) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(horizontal).clipToBounds(), contentAlignment = Alignment.TopCenter) {
                    val fullScreen = draft != null || detail != null && !split
                    Box(Modifier.fillMaxSize().activePage(!fullScreen)) {
                        VaultPages(tab) { page ->
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
                                Box(if (split) Modifier.width(pane).fillMaxHeight() else Modifier.widthIn(max = 720.dp).fillMaxSize(),
                                    contentAlignment = Alignment.TopCenter) {
                                    when {
                                        page == 2 -> LazyColumn(Modifier.widthIn(max = 520.dp).fillMaxSize(),
                                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = header + 12.dp, bottom = bottom + 16.dp)) {
                                            item {
                                                VaultPasswordGenerator(active && !mutationsDisabled, page == tab && draft == null) { password ->
                                                    state.tab == 2 && state.viewingEntry == null &&
                                                        edit(BitwardenVaultEntry(values = mapOf("password" to password)))
                                                }
                                            }
                                        }
                                        !active || catalog == null -> if (page == tab && (!state.busy || state.status.configured)) {
                                            key(unlockAttempt) {
                                                LockedVault(state.status.configured, state.busy, padding, onUnlock, onSettings,
                                                    onBiometric = onBiometric.takeIf { state.status.biometric })
                                            }
                                        }
                                        page == 0 && filter == null && state.query.isBlank() -> {
                                            LazyColumn(Modifier.fillMaxSize(), state = home, contentPadding = padding) {
                                                vaultOverview(catalog, !state.busy) { selected ->
                                                    focus.clearFocus()
                                                    state.filter = selected
                                                }
                                            }
                                        }
                                        else -> VaultResults(
                                            catalog, if (page == 1) codes else filter ?: allEntries,
                                            if (page == 1) state.codeQuery else state.query, order, { order = it },
                                            if (page == 1) tokens else list, padding,
                                            showCodes = page == 1 && tab == 1 && showNav && lifecycle == Lifecycle.State.RESUMED,
                                            selected = detail?.id, enabled = !state.busy, onOpen = ::open,
                                        )
                                    }
                                }
                                if (split) {
                                    Spacer(Modifier.width(16.dp))
                                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                                        if (detail == null) {
                                            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
                                                Text("选择条目查看详情", Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        } else if (page == tab) {
                                            key(detail.id) {
                                                VaultEntryDetails(detail, current?.folders?.get(detail.folderId).orEmpty(), body,
                                                    draft == null, mutationsDisabled, onRemoveKey = { removeKey(detail, it) }) { requestRecycle(detail, it) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

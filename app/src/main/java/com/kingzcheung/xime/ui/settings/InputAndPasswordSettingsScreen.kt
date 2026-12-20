package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.ui.theme.hapticTapFeedback

import com.kingzcheung.xime.ui.theme.hapticAction


import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Password
import com.kingzcheung.xime.password.VaultTextInput
import com.kingzcheung.xime.password.VaultTitleBar
import com.kingzcheung.xime.password.VaultHeaderSurface
import com.kingzcheung.xime.password.BitwardenVaultStatus
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.twotone.Ballot
import androidx.compose.material.icons.twotone.Keyboard
import androidx.compose.material.icons.twotone.TableChart
import androidx.compose.material.icons.twotone.VpnKey
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.password.BitwardenAutofillService
import com.kingzcheung.xime.password.BitwardenOperation
import com.kingzcheung.xime.password.BitwardenVerification
import com.kingzcheung.xime.password.BitwardenVaultActivity
import com.kingzcheung.xime.password.BitwardenVaultRepository
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.viewmodel.SchemaSettingsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InputSettingsContent(
    onBack: () -> Unit,
    onNavigateToSchemas: () -> Unit,
    onNavigateToDictionary: () -> Unit,
    onNavigateToCandidateSettings: () -> Unit,
) {
    val schemaViewModel: SchemaSettingsViewModel = viewModel()
    val uiState by schemaViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val schemaIds = listOf(
        "rime_frost" to ("全拼（默认）" to "白霜拼音，26 键中文全拼"),
        "rime_frost_double_pinyin_flypy" to ("小鹤双拼" to "白霜官方小鹤双拼方案"),
        "rime_frost_mixed_flypy" to ("全拼＋小鹤双拼混输（实验）" to "同一组合可逐音节混用；桌面 librime 已验证，Android 待设备确认"),
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("输入设置") },
                navigationIcon = {
                    IconButton(onClick = hapticAction(onBack)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SettingsSection("输入方式") {
                    schemaIds.forEach { (id, text) ->
                        val schema = uiState.allSchemas.firstOrNull { it.schemaId == id }
                        SettingsRadioItem(
                            title = text.first,
                            subtitle = text.second,
                            selected = uiState.currentSchema == id,
                            onSelect = { schema?.let(schemaViewModel::selectSchema) },
                        )
                    }
                }
            }
            item {
                SettingsSection("双拼方案") {
                    SettingsItem(
                        icon = Icons.TwoTone.Keyboard,
                        title = "小鹤双拼",
                        subtitle = "复用白霜官方 rime_frost_double_pinyin_flypy",
                        onClick = {},
                    )
                }
            }
            item {
                SettingsSection("管理") {
                    SettingsItem(
                        icon = Icons.TwoTone.Ballot,
                        title = "词库管理",
                        subtitle = "查看个人词库与快捷短语",
                        onClick = onNavigateToDictionary,
                        showArrow = true,
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.TableChart,
                        title = "候选词和输入习惯",
                        subtitle = "候选显示、键盘布局及输入行为",
                        onClick = onNavigateToCandidateSettings,
                        showArrow = true,
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.Keyboard,
                        title = "方案更新与管理",
                        subtitle = "查看已部署方案、更新或导入方案",
                        onClick = onNavigateToSchemas,
                        showArrow = true,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasswordSettingsContent(onBack: () -> Unit) {
    val context = LocalContext.current
    com.kingzcheung.xime.password.ObserveVaultVisibility()
    val activity = LocalActivity.current
    val window = activity?.window
    DisposableEffect(window) {
        if (window == null) return@DisposableEffect onDispose {}
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val wasSecure = window.attributes.flags and secure != 0
        val decor = window.decorView
        val previousAutofill = decor.importantForAutofill
        window.addFlags(secure)
        decor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose {
            decor.importantForAutofill = previousAutofill
            if (!wasSecure) window.clearFlags(secure)
        }
    }
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    var offerSave by remember { mutableStateOf(BitwardenAutofillService.saveEnabled(appContext)) }
    var buttonVisible by remember {
        mutableStateOf(ToolbarButton.PASSWORDS.id in SettingsPreferences.getToolbarButtons(context))
    }
    var status by remember { mutableStateOf(BitwardenVaultRepository.status(appContext)) }
    var email by remember { mutableStateOf(status.email) }
    var password by remember { mutableStateOf("") }
    var server by remember { mutableStateOf(status.serverUrl) }
    var twoFactorCode by remember { mutableStateOf("") }
    var choices by remember { mutableStateOf(emptyList<BitwardenVerification>()) }
    var verification by remember { mutableStateOf(BitwardenVerification.Authenticator) }
    var reauthenticate by remember { mutableStateOf(false) }
    val needsTwoFactor = choices.isNotEmpty()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var disconnectConfirmation by remember { mutableStateOf(false) }
    var biometricChange by remember { mutableStateOf<Boolean?>(null) }

    fun clearCredentials() {
        password = ""
        twoFactorCode = ""
        choices = emptyList()
        verification = BitwardenVerification.Authenticator
    }

    fun refreshAccount() {
        val latest = BitwardenVaultRepository.status(appContext)
        if (status != latest) message = ""
        if (status.email != latest.email || status.serverUrl != latest.serverUrl ||
            status.configured != latest.configured || status.unlocked != latest.unlocked
        ) {
            clearCredentials()
            reauthenticate = false
            email = latest.email
            server = latest.serverUrl
            disconnectConfirmation = false
        }
        status = latest
    }

    val sessionId by BitwardenVaultRepository.sessionId.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(sessionId) {
        biometricChange = null
        refreshAccount()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        buttonVisible = ToolbarButton.PASSWORDS.id in SettingsPreferences.getToolbarButtons(context)
        refreshAccount()
        if (status.configured && !status.unlocked) scope.launch {
            BitwardenVaultRepository.resumeSession(appContext)
            refreshAccount()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // 切到验证器取码时保留当前验证步骤，离开组合后口令随页面销毁。
        biometricChange = null
        if (!needsTwoFactor) password = ""
        twoFactorCode = ""
    }

    fun runOperation(success: String, operation: suspend () -> BitwardenOperation) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                val result = operation()
                refreshAccount()
                when (result) {
                    is BitwardenOperation.Success -> {
                        clearCredentials()
                        reauthenticate = false
                        if (status.unlocked) message = success
                    }
                    is BitwardenOperation.TwoFactorRequired -> {
                        if (result.methods.isNotEmpty()) {
                            choices = result.methods
                            if (verification !in choices) verification = choices.first()
                        }
                        twoFactorCode = ""
                        message = result.message
                    }
                    is BitwardenOperation.Failure -> message = result.message
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                refreshAccount()
                message = "Bitwarden 操作失败，请检查网络并重试"
            } finally {
                busy = false
            }
        }
    }

    val focus = LocalFocusManager.current
    fun openVault(tab: Int) {
        if (busy) return
        focus.clearFocus()
        clearCredentials()
        context.startActivity(Intent(context, BitwardenVaultActivity::class.java)
            .putExtra(BitwardenVaultActivity.EXTRA_TAB, tab)
            .putExtra(BitwardenVaultActivity.EXTRA_FROM_SETTINGS, true))
    }
    fun submit() {
        if (busy || password.isEmpty()) return
        if ((!status.configured || reauthenticate) &&
            (email.isBlank() || server.isBlank() || (needsTwoFactor && twoFactorCode.isBlank()))) return
        focus.clearFocus()
        val secret = password
        if (status.configured && !reauthenticate) {
            password = ""
            runOperation("已解锁") { BitwardenVaultRepository.unlock(appContext, secret) }
        } else {
            val code = twoFactorCode
            twoFactorCode = ""
            val method = verification
            runOperation("已连接") { BitwardenVaultRepository.connect(appContext, email, secret, server, code, method) }
        }
    }

    fun sendVerification() {
        if (busy || password.isEmpty() || !needsTwoFactor || verification == BitwardenVerification.Authenticator) return
        focus.clearFocus()
        val secret = password
        val method = verification
        twoFactorCode = ""
        runOperation("") {
            BitwardenVaultRepository.connect(appContext, email, secret, server, method = method, requestEmail = true)
        }
    }

    fun openProviderSettings() {
        if (Build.VERSION.SDK_INT >= 34 && runCatching {
                androidx.credentials.CredentialManager.create(context).createSettingsPendingIntent().send()
            }.isSuccess
        ) return
        val intent = if (Build.VERSION.SDK_INT >= 35) {
            Intent(Settings.ACTION_CREDENTIAL_PROVIDER).setData(Uri.parse("package:${context.packageName}"))
        } else {
            Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(Uri.parse("package:${context.packageName}"))
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, "请在系统密码与自动填充设置中启用 Xime", Toast.LENGTH_LONG).show() }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { VaultHeaderSurface { VaultTitleBar("密码管理", onBack) {} } },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    SettingsSection("我的密码库") {
                        SettingsItem(
                            icon = Icons.TwoTone.VpnKey, title = "打开密码库",
                            subtitle = when {
                                status.unlocked -> "查看、搜索和编辑条目"
                                status.configured -> "解锁后查看条目"
                                else -> "连接 Bitwarden 后查看条目"
                            },
                            onClick = { openVault(0) }, showArrow = true,
                        )
                        SettingsItem(
                            icon = Icons.Outlined.Schedule, title = "验证码",
                            subtitle = "查看动态验证码和剩余时间",
                            onClick = { openVault(1) }, showArrow = true,
                        )
                        SettingsItem(
                            icon = Icons.Outlined.Autorenew, title = "密码生成器",
                            subtitle = "在本机生成随机密码，无需登录",
                            onClick = { openVault(2) }, showArrow = true,
                        )
                    }
                }
                item {
                    SettingsSection("Bitwarden 账户") {
                        VaultTextInput {
                            Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 520.dp)) {
                                if (status.configured && !reauthenticate) {
                                    VaultAccountSummary(status)
                                    if (!status.unlocked) {
                                        if (status.biometric && activity != null) {
                                            Button(onClick = hapticAction {
                                                password = ""
                                                focus.clearFocus()
                                                runOperation("已解锁") { BitwardenVaultRepository.unlockBiometric(activity, sessionId) }
                                            }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                                                Text("使用生物识别解锁")
                                            }
                                        }
                                        OutlinedTextField(
                                            value = password,
                                            onValueChange = { password = it },
                                            modifier = (Modifier.fillMaxWidth().padding(horizontal = 16.dp)).hapticTapFeedback(),
                                            label = { Text("Bitwarden 主密码") },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                                            keyboardActions = KeyboardActions(onDone = { submit() }),
                                            enabled = !busy,
                                        )
                                        Button(
                                            onClick = hapticAction(::submit),
                                            enabled = password.isNotEmpty() && !busy,
                                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        ) { Text("解锁密码库") }
                                    } else {
                                        SettingsItem(
                                            icon = Icons.Outlined.Sync,
                                            title = "立即同步",
                                            subtitle = "从 Bitwarden 账户获取最新的加密保险库",
                                            onClick = { runOperation("同步完成") { BitwardenVaultRepository.sync(appContext) } },
                                        )
                                        SettingsToggleItem(
                                            icon = Icons.Outlined.Lock,
                                            title = "生物识别解锁",
                                            subtitle = if (status.biometricRebind) {
                                                "账户密钥已更新，请重新开启生物识别。离开密码库或锁屏仍会自动锁定。"
                                            } else "使用本机强生物识别验证，离开密码库或锁屏时自动锁定",
                                            checked = status.biometric,
                                            onCheckedChange = { if (!busy && activity != null) biometricChange = it },
                                        )
                                        if (status.biometricRebind) {
                                            SettingsItem(
                                                icon = Icons.Outlined.Lock,
                                                title = "取消重新绑定",
                                                subtitle = "验证主密码后关闭离开时自动锁定",
                                                onClick = { if (!busy && activity != null) biometricChange = false },
                                            )
                                        }
                                        SettingsItem(
                                            icon = Icons.Outlined.Lock,
                                            title = "锁定密码库",
                                            subtitle = if (status.biometric) "下次使用生物识别或主密码解锁" else "清除已解密凭据和记住的解锁状态，下次需要主密码",
                                            onClick = lock@ {
                                                if (busy) return@lock
                                                BitwardenVaultRepository.lock(appContext)
                                                clearCredentials()
                                                refreshAccount()
                                            },
                                        )
                                    }
                                    TextButton(
                                        onClick = hapticAction {
                                            if (status.unlocked && (status.biometric || status.biometricRebind)) {
                                                BitwardenVaultRepository.lock(appContext)
                                                refreshAccount()
                                            }
                                            clearCredentials()
                                            reauthenticate = true
                                            message = ""
                                        },
                                        enabled = !busy,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    ) { Text("重新登录当前账户") }
                                    SettingsItem(
                                        icon = Icons.Outlined.LinkOff,
                                        title = "断开账户",
                                        subtitle = "删除本机加密缓存和登录状态",
                                        onClick = { if (!busy) disconnectConfirmation = true },
                                    )
                                } else {
                                    OutlinedTextField(
                                        value = email,
                                        onValueChange = { if (email != it && needsTwoFactor) clearCredentials(); email = it },
                                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp).hapticTapFeedback(),
                                        label = { Text("Bitwarden 邮箱") },
                                        readOnly = reauthenticate,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                                        enabled = !busy,
                                    )
                                    OutlinedTextField(
                                        value = password,
                                        onValueChange = { password = it },
                                        modifier = (Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)).hapticTapFeedback(),
                                        label = { Text("Bitwarden 主密码") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                                        enabled = !busy,
                                    )
                                    OutlinedTextField(
                                        value = server,
                                        readOnly = reauthenticate,
                                        onValueChange = { if (server != it && needsTwoFactor) clearCredentials(); server = it },
                                        modifier = (Modifier.fillMaxWidth().padding(horizontal = 16.dp)).hapticTapFeedback(),
                                        label = { Text("服务器地址") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = if (needsTwoFactor) ImeAction.Next else ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { submit() }),
                                        supportingText = { Text("自托管服务请填写服务器根地址") },
                                        singleLine = true,
                                        enabled = !busy,
                                    )
                                    if (needsTwoFactor) {
                                        if (choices.size > 1) {
                                            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                choices.forEach { option ->
                                                    androidx.compose.material3.FilterChip(
                                                        selected = verification == option,
                                                        enabled = !busy,
                                                        label = { Text(option.label) },
                                                        onClick = hapticAction {
                                                            if (verification != option) {
                                                                verification = option
                                                                twoFactorCode = ""
                                                                message = ""
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                        OutlinedTextField(
                                            value = twoFactorCode,
                                            onValueChange = { twoFactorCode = it },
                                            modifier = (Modifier.fillMaxWidth().padding(horizontal = 16.dp)).hapticTapFeedback(),
                                            label = { Text(verification.label) },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                                            keyboardActions = KeyboardActions(onDone = { submit() }),
                                            enabled = !busy,
                                        )
                                        if (verification != BitwardenVerification.Authenticator) {
                                            TextButton(
                                                onClick = hapticAction(::sendVerification),
                                                enabled = !busy && password.isNotEmpty(),
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            ) { Text(if (verification == BitwardenVerification.NewDevice) "重新发送新设备验证码" else "发送邮箱验证码") }
                                        }
                                    }
                                    Button(
                                        onClick = hapticAction(::submit),
                                        enabled = server.isNotBlank() && email.isNotBlank() && password.isNotEmpty() && (!needsTwoFactor || twoFactorCode.isNotBlank()) && !busy,
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    ) {
                                        if (busy) CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp), strokeWidth = 2.dp)
                                        Text(if (needsTwoFactor) "验证并连接" else if (reauthenticate) "重新登录" else "连接 Bitwarden")
                                    }
                                    if (reauthenticate || needsTwoFactor) {
                                        TextButton(
                                            onClick = hapticAction {
                                                clearCredentials()
                                                message = ""
                                                reauthenticate = false
                                            },
                                            enabled = !busy,
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                        ) { Text(if (reauthenticate) "取消重新登录" else "返回登录") }
                                    }
                                }
                            }
                        }
                        if (message.isNotBlank()) {
                            Text(
                                message,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (message.contains("失败") || message.contains("不正确")) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item {
                    SettingsSection("工具栏") {
                        SettingsToggleItem(
                            icon = Icons.TwoTone.Keyboard,
                            title = "显示密码管理按钮",
                            subtitle = "在键盘顶栏手动打开当前会话的自动填充建议",
                            checked = buttonVisible,
                            onCheckedChange = { enabled ->
                                val buttons = SettingsPreferences.getToolbarButtons(context).toMutableList()
                                if (enabled && ToolbarButton.PASSWORDS.id !in buttons) buttons += ToolbarButton.PASSWORDS.id
                                if (!enabled) buttons.removeAll { it == ToolbarButton.PASSWORDS.id }
                                SettingsPreferences.setToolbarButtons(context, buttons)
                                buttonVisible = enabled
                            },
                        )
                    }
                }
                item {
                    SettingsSection("系统凭据服务") {
                        SettingsItem(
                            icon = Icons.Outlined.Password,
                            title = "启用 Xime 自动填充与凭据服务",
                            subtitle = "在系统设置中选择 Xime，Android 14 及以上可提供密码和通行密钥",
                            onClick = ::openProviderSettings,
                            showArrow = true,
                        )
                        SettingsToggleItem(
                            icon = Icons.Outlined.Lock,
                            title = "提示保存密码",
                            subtitle = "登录或修改密码后，由系统提示，在 Xime 中确认新建或更新。应用主动请求保存时仍可选择 Xime。",
                            checked = offerSave,
                            onCheckedChange = { enabled ->
                                BitwardenAutofillService.setSaveEnabled(appContext, enabled)
                                offerSave = enabled
                            },
                        )
                        Text(
                            "在支持的应用和浏览器中创建、使用通行密钥。创建后将加密保存到个人 Bitwarden 密码库。",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (biometricChange != null && status.unlocked && activity != null) {
        val enable = biometricChange == true
        val session = BitwardenVaultRepository.sessionId.value
        var proof by remember(session, enable) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { biometricChange = null },
            title = { Text(when {
                enable -> "开启生物识别解锁"
                status.biometricRebind -> "取消重新绑定"
                else -> "关闭生物识别解锁"
            }) },
            text = {
                VaultTextInput {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(if (enable) "请先验证主密码。开启后，退出密码库或锁屏会自动锁定，仍可使用主密码解锁。"
                            else "关闭后将移除本机的生物识别密钥，下次用主密码解锁后会记住解锁状态。")
                        OutlinedTextField(
                            value = proof, onValueChange = { proof = it }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            label = { Text("主密码") }, visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && proof.isNotEmpty(), onClick = hapticAction {
                    val secret = proof
                    proof = ""
                    biometricChange = null
                    runOperation(if (enable) "已启用生物识别" else "已关闭生物识别") {
                        BitwardenVaultRepository.setBiometric(activity, enable, secret, session)
                    }
                }) { Text("继续") }
            },
            dismissButton = { TextButton(onClick = hapticAction { biometricChange = null }) { Text("取消") } },
        )
    }

    if (disconnectConfirmation) {
        AlertDialog(
            onDismissRequest = { disconnectConfirmation = false },
            title = { Text("断开 Bitwarden 账户？") },
            text = { Text("将删除本机加密的同步缓存和登录状态，不会修改服务器上的数据。") },
            confirmButton = {
                TextButton(onClick = hapticAction(TextButton@ {
                    BitwardenVaultRepository.disconnect(appContext)
                    clearCredentials()
                    refreshAccount()
                    message = "已断开 Bitwarden 账户"
                    disconnectConfirmation = false
                })) { Text("断开") }
            },
            dismissButton = { TextButton(onClick = hapticAction(TextButton@ { disconnectConfirmation = false })) { Text("取消") } },
        )
    }
}

@Composable
internal fun VaultAccountSummary(status: BitwardenVaultStatus) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status.email, style = MaterialTheme.typography.titleMedium)
        val lastSync = status.lastSyncAt.takeIf { it > 0 }?.let {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(java.util.Date(it))
        }
        val lock = if (status.unlocked) "已解锁" else "已锁定"
        Text(if (lastSync == null) lock else "$lock · 上次同步 $lastSync",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("全部 ${status.itemCount}")
            Text("登录 ${status.loginCount}")
            Text("可填充 ${status.autofillCount}")
        }
    }
}

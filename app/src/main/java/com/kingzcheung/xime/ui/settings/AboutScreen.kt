package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.ui.theme.hapticAction
import com.kingzcheung.xime.ui.theme.hapticToggle


import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.twotone.OpenInNew
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.twotone.BugReport
import androidx.compose.material.icons.twotone.Code
import androidx.compose.material.icons.twotone.Description
import androidx.compose.material.icons.twotone.PersonOutline
import androidx.compose.material.icons.twotone.PrivacyTip
import androidx.compose.material.icons.twotone.Storage
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger

object AppInfo {
    val versionName: String = BuildConfig.VERSION_NAME
    val versionCode: Int = BuildConfig.VERSION_CODE
    val gitHash: String = BuildConfig.GIT_HASH
    
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutContent(
    onBack: () -> Unit,
    onNavigateToPrivacy: () -> Unit,
    onNavigateToLicenses: () -> Unit,
    onNavigateToLogViewer: () -> Unit = {},
    onNavigateToDeveloper: () -> Unit = {},
    onNavigateToStorageSpace: () -> Unit = {},
) {
    val uriHandler = LocalUriHandler.current
    val pulse = dev.chengeeker.appinfo.appInfoPulse()
    val context = LocalContext.current
    var verboseLoggingEnabled by remember {
        mutableStateOf(SettingsPreferences.isVerboseLoggingEnabled(context))
    }
    // 彩蛋入口：1.5 秒内连点"设备信息"卡片 7 次解锁"开发者选项"（平时隐藏，
    // 页内收纳手写数据采集 / 插件开发模式等开发者功能）
    var captureTapCount by remember { mutableStateOf(0) }
    var lastCaptureTapMs by remember { mutableStateOf(0L) }
    var devUnlocked by rememberSaveable { mutableStateOf(false) }
    fun onDeviceInfoTapped() {
        val now = System.currentTimeMillis()
        if (now - lastCaptureTapMs > 1500L) captureTapCount = 0
        lastCaptureTapMs = now
        captureTapCount++
        if (captureTapCount >= 7) {
            captureTapCount = 0
            devUnlocked = true
            android.widget.Toast.makeText(context, tr(R.string.s_yijiesuokaifazherukou), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.settingsCardColor(),
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.s_guanyu)) },
                navigationIcon = {
                    IconButton(onClick = {
                        pulse()
                        onBack()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = tr(R.string.s_fanhui)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.settingsCardColor(),
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            item {
                androidx.compose.material3.Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "曦码（Xime）",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "基于Rime 构建，支持五笔/拼音/自定义方案。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = settingsSecondaryColor()
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "版本 ${AppInfo.versionName} (${AppInfo.versionCode})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "构建: ${AppInfo.gitHash}",
                            style = MaterialTheme.typography.bodySmall,
                            color = settingsSecondaryColor()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        androidx.compose.material3.TextButton(
                            onClick = {
                                pulse()
                                uriHandler.openUri("https://github.com/Chengeeker/Xime/releases")
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "查看最新版本",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
            
            item {
                SettingsSection(title = "项目", content = {
                    SettingsItem(
                        icon = Icons.TwoTone.PersonOutline,
                        title = "原作者",
                        subtitle = "Kingz Cheung · Xime",
                        onClick = { uriHandler.openUri("https://github.com/ximeiorg/Xime") },
                        showArrow = true
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 56.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.PersonOutline,
                        title = "自用修改版",
                        subtitle = "Chengeeker",
                        onClick = { uriHandler.openUri("https://github.com/Chengeeker/Xime") },
                        showArrow = true
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 56.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.Code,
                        title = "源代码",
                        subtitle = "github.com/Chengeeker/Xime",
                        onClick = { uriHandler.openUri("https://github.com/Chengeeker/Xime") },
                        showArrow = true
                    )
                })
            }

            item {
                SettingsSection(title = "更多", content = {
                    SettingsItem(
                        icon = Icons.TwoTone.PrivacyTip,
                        title = "隐私政策",
                        subtitle = "",
                        onClick = onNavigateToPrivacy,
                        showArrow = true
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 56.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.Description,
                        title = "开放源代码许可",
                        subtitle = "",
                        onClick = onNavigateToLicenses,
                        showArrow = true
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 56.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.BugReport,
                        title = "日志查看器",
                        subtitle = "查看应用运行日志",
                        onClick = onNavigateToLogViewer,
                        showArrow = true
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 56.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
                    )
                    SettingsItem(
                        icon = Icons.TwoTone.Storage,
                        title = "存储空间",
                        subtitle = "查看和管理本地数据",
                        onClick = onNavigateToStorageSpace,
                        showArrow = true
                    )
                    if (devUnlocked || BuildConfig.DEBUG) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 56.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
                        )
                    }
                    if (devUnlocked) {
                        SettingsItem(
                            icon = Icons.Default.Code,
                            title = "开发者选项",
                            subtitle = "高级调试与开发功能",
                            onClick = onNavigateToDeveloper,
                            showArrow = true
                        )
                    }
                    if (BuildConfig.DEBUG) {
                        SettingsItem(
                            icon = Icons.TwoTone.BugReport,
                            title = "调试日志",
                            onClick = {},
                            trailing = {
                                Switch(
                                    checked = verboseLoggingEnabled,
                                    onCheckedChange = hapticToggle(Switch@ { enabled ->
                                        verboseLoggingEnabled = enabled
                                        SettingsPreferences.setVerboseLoggingEnabled(context, enabled)
                                        FileLogger.setVerboseLoggingEnabled(enabled)
                                    })
                                )
                            }
                        )
                    }
                })
            }

            item {
                SettingsSection(title = "设备信息", content = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = hapticAction(::onDeviceInfoTapped))
                            .padding(16.dp)
                    ) {
                        InfoRow(label = "系统版本", value = AppInfo.androidVersion)
                        InfoRow(label = "设备型号", value = AppInfo.deviceModel)
                    }
                })
            }
        }
    }
}

@Composable
internal fun SettingsItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            trailing()
        } else {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = settingsSecondaryColor()
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun PrivacyPolicyContent(onBack: () -> Unit) {
    dev.chengeeker.appinfo.AppDocument(true, dev.chengeeker.appinfo.appInfoPulse(), onBack)
}

@Composable
fun LicensesContent(onBack: () -> Unit) {
    dev.chengeeker.appinfo.AppDocument(false, dev.chengeeker.appinfo.appInfoPulse(), onBack)
}

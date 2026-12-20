package com.kingzcheung.xime.ui.keyboard

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.password.BitwardenVaultActivity
import com.kingzcheung.xime.ui.theme.hapticAction

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PasswordManagerPanel(
    suggestions: List<*>,
    backgroundColor: Color,
    textColor: Color,
    onOpenProviderSettings: () -> Unit,
) {
    val context = LocalContext.current
    fun openVault(index: Int) {
        context.startActivity(
            Intent(context, BitwardenVaultActivity::class.java)
                .putExtra(BitwardenVaultActivity.EXTRA_TAB, index)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor)
            .clipToBounds()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (suggestions.isEmpty()) {
            Text(
                "当前输入框暂无自动填充建议。可打开保险库或检查系统密码服务。",
                style = MaterialTheme.typography.bodyMedium,
                color = textColor,
            )
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(suggestions, key = { index, _ -> index }) { _, suggestion ->
                    Card {
                        Box(
                            modifier = Modifier
                                .width(240.dp)
                                .height(56.dp),
                        ) {
                            InlineSuggestionView(suggestion, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = when {
                maxWidth >= 560.dp * scale -> 4
                maxWidth >= 296.dp * scale -> 3
                maxWidth >= 260.dp * scale -> 2
                else -> 1
            }
            val settingsWeight = if (columns == 4 || columns == 2) 1.7f else 1f
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                maxItemsInEachRow = columns,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PasswordShortcut("保险库", Icons.Outlined.Lock, textColor, Modifier.weight(1f)) { openVault(0) }
                PasswordShortcut("验证码", Icons.Outlined.Schedule, textColor, Modifier.weight(1f)) { openVault(1) }
                PasswordShortcut("生成器", Icons.Outlined.Autorenew, textColor, Modifier.weight(1f)) { openVault(2) }
                PasswordShortcut("系统密码服务设置", Icons.Outlined.Settings, textColor, Modifier.weight(settingsWeight), onOpenProviderSettings)
            }
        }
    }
}

@Composable
private fun PasswordShortcut(
    label: String,
    icon: ImageVector,
    textColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(textColor.copy(alpha = 0.09f))
            .clickable(role = Role.Button, onClick = hapticAction(onClick))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = textColor)
        Text(label, style = MaterialTheme.typography.labelLarge, color = textColor)
    }
}

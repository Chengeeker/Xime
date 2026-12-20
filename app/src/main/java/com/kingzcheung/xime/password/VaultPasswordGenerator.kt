package com.kingzcheung.xime.password

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kingzcheung.xime.ui.settings.HapticStepSlider
import com.kingzcheung.xime.ui.theme.hapticAction
import java.security.SecureRandom
import kotlin.math.roundToInt

@Composable
internal fun VaultPasswordGenerator(enabled: Boolean, visible: Boolean, onUse: (String) -> Boolean) {
    var length by remember { mutableIntStateOf(20) }
    var password by remember { mutableStateOf(generateVaultPassword(length)) }
    var revealed by remember(visible) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { revealed = false }
    fun regenerate() {
        revealed = false
        password = generateVaultPassword(length)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        VaultCard {
            VaultReadValue("随机密码", password, secret = true, revealed = revealed) { revealed = !revealed }
            FilledTonalButton(
                onClick = hapticAction { regenerate() },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            ) {
                Icon(Icons.Outlined.Autorenew, null)
                Text("重新生成", Modifier.padding(start = 8.dp))
            }
        }
        VaultCard {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("密码长度 · $length 位", style = MaterialTheme.typography.titleMedium)
                HapticStepSlider(
                    value = length.toFloat(),
                    onValueChange = { value ->
                        val next = value.roundToInt().coerceIn(12, 64)
                        if (next != length) {
                            length = next
                            regenerate()
                        }
                    },
                    valueRange = 12f..64f,
                    steps = 51,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("包含大小写字母、数字和符号的随机字符集", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(
            onClick = hapticAction {
                if (visible && enabled && onUse(password)) regenerate()
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = visible && enabled,
        ) { Text("用于新增登录条目") }
        if (!enabled) Text("可以在本机生成密码。请在密码库解锁并完成同步后新增登录条目。",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun generateVaultPassword(length: Int): String {
    require(length in 12..64)
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#%+-_"
    val random = SecureRandom()
    return CharArray(length) { alphabet[random.nextInt(alphabet.length)] }.concatToString()
}

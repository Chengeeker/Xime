package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.ui.theme.GlassAppearance
import com.kingzcheung.xime.ui.theme.glassActionColor
import com.kingzcheung.xime.ui.theme.glassActionText
import com.kingzcheung.xime.ui.theme.hapticAction
import kotlin.math.roundToInt

private val accents = listOf(
    GlassAppearance.BLUE, 0x6554DA, 0xAD3B81, 0xCC3F54, 0xE37928,
    0x158767, 0x157DA4, 0x404755,
)

private fun rgbLabel(color: Int) = "#" + color.toString(16).padStart(6, '0').uppercase()

@Composable
internal fun GlassAccentPicker(value: Int, onChange: (Int) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(value !in accents) }
    GlassSettingHeader(tr(R.string.glass_accent)) {
        Box(Modifier.size(16.dp).clip(CircleShape).background(glassActionColor(value, false))
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
        Text(rgbLabel(value), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = hapticAction { editing = !editing }) {
            Text(tr(if (editing) R.string.glass_collapse else R.string.glass_mix))
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        accents.forEach { color ->
            val selected = value == color
            val face = glassActionColor(color, false)
            Box(
                Modifier.size(48.dp)
                    .selectable(selected, role = Role.RadioButton, onClick = hapticAction { onChange(color) })
                    .semantics { contentDescription = rgbLabel(color) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(42.dp)
                        .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                        .padding(4.dp).background(face, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Icon(Icons.Default.Check, null, tint = glassActionText(face), modifier = Modifier.size(20.dp))
                }
            }
        }
    }
    if (editing) {
        listOf(R.string.glass_red, R.string.glass_green, R.string.glass_blue).forEachIndexed { index, labelId ->
            val shift = (2 - index) * 8
            val amount = (value shr shift) and 255
            val label = tr(labelId)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label, style = MaterialTheme.typography.labelLarge)
                HapticStepSlider(
                    value = amount.toFloat(),
                    onValueChange = {
                        val component = it.roundToInt().coerceIn(0, 255)
                        onChange((value and (255 shl shift).inv()) or (component shl shift))
                    },
                    valueRange = 0f..255f,
                    steps = 254,
                    modifier = Modifier.weight(1f).semantics { contentDescription = label },
                )
                Text(amount.toString().padStart(3), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

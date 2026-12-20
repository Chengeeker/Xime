// Adapted from Lucent Player, Copyright (c) 2026 Chengeeker, MIT.
package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.ui.theme.GlassAppearance
import com.kingzcheung.xime.ui.theme.GlassMode
import com.kingzcheung.xime.ui.theme.GlassPreset
import com.kingzcheung.xime.ui.theme.LucentGlass
import com.kingzcheung.xime.ui.theme.hapticAction
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlassOptions(value: GlassAppearance, onChange: (GlassAppearance) -> Unit) {
    Text(tr(R.string.glass_options_title), style = MaterialTheme.typography.titleMedium)
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        GlassMode.entries.forEach { mode ->
            val selected = mode == value.mode
            val title = when (mode) {
                GlassMode.FROSTED -> R.string.glass_options_frosted
                GlassMode.CLASSIC -> R.string.glass_options_classic
                GlassMode.CUSTOM -> R.string.glass_options_custom
            }
            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                    .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                    .selectable(selected, role = Role.RadioButton, onClick = hapticAction {
                        onChange(value.copy(mode = mode))
                    })
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tr(title), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                )
            }
        }
    }
    val hint = when (value.mode) {
        GlassMode.FROSTED -> R.string.glass_options_frosted_hint
        GlassMode.CLASSIC -> R.string.glass_options_classic_hint
        GlassMode.CUSTOM -> R.string.glass_options_draft_hint
    }
    Text(tr(hint), Modifier.padding(vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall, color = settingsSecondaryColor())
    if (value.mode != GlassMode.CUSTOM) return

    val glass = value.custom
    GlassSlider(tr(R.string.glass_options_refraction), glass.refraction.toFloat(), 145) {
        onChange(value.copy(selectedPreset = null, custom = glass.copy(refraction = it.roundToInt())))
    }
    GlassSlider(tr(R.string.glass_options_dispersion), glass.dispersion.toFloat(), 250) {
        onChange(value.copy(selectedPreset = null, custom = glass.copy(dispersion = it.roundToInt())))
    }
    if (glass.refraction == 0) {
        Text(tr(R.string.glass_options_dispersion_hint), style = MaterialTheme.typography.bodySmall,
            color = settingsSecondaryColor())
    }
    GlassSlider(tr(R.string.glass_options_blur), glass.blur, 24, pixels = true) {
        onChange(value.copy(selectedPreset = null, custom = glass.copy(blur = (it * 2f).roundToInt() / 2f)))
    }
    GlassSlider(tr(R.string.glass_options_highlight), glass.highlight.toFloat(), 200) {
        onChange(value.copy(selectedPreset = null, custom = glass.copy(highlight = it.roundToInt())))
    }
    GlassPresets(value, onChange)
}

private fun Float.pixels() = toString().removeSuffix(".0") + " px"

@Composable
private fun GlassSlider(
    label: String, value: Float, max: Int, pixels: Boolean = false, onChange: (Float) -> Unit,
) {
    val formatted = if (pixels) value.pixels() else "${value.roundToInt()}%"
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        HapticStepSlider(
            value = value, onValueChange = onChange, valueRange = 0f..max.toFloat(),
            steps = max * (if (pixels) 2 else 1) - 1,
            modifier = modifier.semantics {
                contentDescription = label
                stateDescription = formatted
            },
        )
    }
    val title: @Composable () -> Unit = { Text(label, style = MaterialTheme.typography.titleSmall) }
    val amount: @Composable () -> Unit = {
        Text(
            formatted, modifier = Modifier.width(62.dp * scale), textAlign = TextAlign.End,
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 122.dp + 110.dp * scale) {
            Column {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    title()
                    amount()
                }
                slider(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                title()
                slider(Modifier.weight(1f).padding(start = 12.dp))
                amount()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlassPresets(value: GlassAppearance, onChange: (GlassAppearance) -> Unit) {
    val presets = value.presets
    val active = value.activePreset
    var saving by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    if (active != null) {
        Text(tr(R.string.glass_options_active, active.name), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            enabled = value.custom != LucentGlass(),
            onClick = hapticAction { onChange(value.copy(custom = LucentGlass(), selectedPreset = null)) },
        ) { Text(tr(R.string.glass_options_reset)) }
        if (presets.isNotEmpty()) {
            TextButton(onClick = hapticAction { choosing = true }) { Text(tr(R.string.glass_options_presets)) }
        }
        FilledTonalButton(onClick = hapticAction { saving = true }) { Text(tr(R.string.glass_options_save)) }
    }

    if (saving) {
        SaveGlassPreset(value, onDismiss = { saving = false }) { preset ->
            val updated = if (presets.any { it.name == preset.name }) {
                presets.map { if (it.name == preset.name) preset else it }
            } else {
                presets + preset
            }
            onChange(value.copy(presets = updated, selectedPreset = preset.name))
            saving = false
        }
    }
    if (choosing && deleting == null) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(tr(R.string.glass_options_presets)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    for (preset in presets) {
                        val selected = preset == active
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier.weight(1f).heightIn(min = 64.dp)
                                    .selectable(selected, role = Role.RadioButton, onClick = hapticAction {
                                        onChange(value.copy(custom = preset.glass, selectedPreset = preset.name))
                                        choosing = false
                                    }),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected, onClick = null)
                                Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                                    Text(preset.name, style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface)
                                    val glass = preset.glass
                                    Text(
                                        tr(R.string.glass_options_summary, glass.refraction, glass.dispersion,
                                            glass.blur.pixels(), glass.highlight),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            IconButton(onClick = hapticAction { deleting = preset.name }) {
                                Icon(Icons.Default.Delete, tr(R.string.glass_options_remove_name, preset.name))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = hapticAction { choosing = false }) { Text(tr(R.string.s_guanbi)) } },
        )
    }
    deleting?.let { name ->
        GlassConfirmation(
            title = tr(R.string.glass_options_delete),
            message = tr(R.string.glass_options_delete_message, name),
            action = tr(R.string.s_shanchu),
            onDismiss = { deleting = null },
        ) {
            val updated = presets.filterNot { it.name == name }
            onChange(value.copy(presets = updated, selectedPreset = value.selectedPreset?.takeUnless { it == name }))
            deleting = null
            choosing = updated.isNotEmpty()
        }
    }
}

@Composable
private fun SaveGlassPreset(value: GlassAppearance, onDismiss: () -> Unit, onSave: (GlassPreset) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var overwriting by rememberSaveable { mutableStateOf(false) }
    val trimmed = name.trim()
    val existing = value.presets.firstOrNull { it.name == trimmed }
    val valid = GlassPreset.isValidName(name)
    val full = existing == null && value.presets.size >= GlassPreset.MAX_COUNT
    val unchanged = existing?.glass == value.custom
    val enabled = valid && !full && !unchanged
    if (overwriting && existing != null && enabled) {
        GlassConfirmation(
            title = tr(R.string.glass_options_overwrite),
            message = tr(R.string.glass_options_overwrite_message, trimmed),
            action = tr(R.string.glass_options_replace),
            onDismiss = { overwriting = false },
        ) { onSave(GlassPreset(trimmed, value.custom)) }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.glass_options_save)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(tr(R.string.glass_options_name)) },
                    isError = (name.isNotEmpty() && !valid) || full || unchanged,
                    supportingText = {
                        Text(when {
                            name.isNotEmpty() && !valid -> tr(R.string.glass_options_length, GlassPreset.MAX_NAME_LENGTH)
                            full -> tr(R.string.glass_options_limit, GlassPreset.MAX_COUNT)
                            unchanged -> tr(R.string.glass_options_unchanged)
                            existing != null -> tr(R.string.glass_options_exists)
                            else -> tr(R.string.glass_options_length, GlassPreset.MAX_NAME_LENGTH)
                        })
                    },
                )
            }
        },
        dismissButton = { TextButton(onClick = hapticAction(onDismiss)) { Text(tr(R.string.s_quxiao)) } },
        confirmButton = {
            TextButton(enabled = enabled, onClick = hapticAction {
                if (existing == null) onSave(GlassPreset(trimmed, value.custom)) else overwriting = true
            }) { Text(tr(if (existing == null) R.string.s_baocun else R.string.glass_options_replace)) }
        },
    )
}

@Composable
private fun GlassConfirmation(
    title: String, message: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton(onClick = hapticAction(onDismiss)) { Text(tr(R.string.s_quxiao)) } },
        confirmButton = {
            TextButton(onClick = hapticAction(onConfirm)) { Text(action, color = MaterialTheme.colorScheme.error) }
        },
    )
}

package com.kingzcheung.xime.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.settings.KeycapAppearance
import com.kingzcheung.xime.settings.KeycapStyle
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.isTablet
import com.kingzcheung.xime.ui.keyboard.IconButtonRowHeight
import com.kingzcheung.xime.ui.keyboard.KeyStyleColors
import com.kingzcheung.xime.ui.keyboard.LocalKeyStyleColors
import com.kingzcheung.xime.ui.keyboard.ProvideKeycaps
import com.kingzcheung.xime.ui.keyboard.QwertyKeyDefaults
import com.kingzcheung.xime.ui.keyboard.QwertyRowEnv
import com.kingzcheung.xime.ui.keyboard.QwertyRows
import com.kingzcheung.xime.ui.keyboard.resolveKeycapVisuals
import com.kingzcheung.xime.ui.keyboard.resolveKeyboardPalette
import com.kingzcheung.xime.ui.keyboard.resolveKeyboardShadowParams
import com.kingzcheung.xime.ui.keyboard.visibleQwertyRows
import com.kingzcheung.xime.ui.theme.GboardStyle
import com.kingzcheung.xime.ui.theme.KeyboardColorScheme
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalGboardStyle
import com.kingzcheung.xime.ui.theme.LocalGlassKeyAlpha
import com.kingzcheung.xime.ui.theme.hapticAction
import com.kingzcheung.xime.ui.theme.CRYSTAL_GLASS_ID
import com.kingzcheung.xime.ui.theme.GlassAppearance
import com.kingzcheung.xime.ui.theme.KeyboardGlass
import com.kingzcheung.xime.ui.theme.keyboardSurface
import com.kingzcheung.xime.viewmodel.ShiftMode
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemePreviewSheet(
    theme: KeyboardColorScheme,
    initialKeycaps: KeycapAppearance,
    darkMode: Int,
    initialStrength: Int = SettingsPreferences.DEFAULT_GLASS_STRENGTH,
    initialGlass: GlassAppearance = GlassAppearance(),
    onApply: (KeycapAppearance, Int, GlassAppearance) -> Unit,
    onDismiss: () -> Unit,
) {
    var styleId by rememberSaveable(theme.id) { mutableStateOf(initialKeycaps.style.id) }
    var radius by rememberSaveable(theme.id) { mutableIntStateOf(initialKeycaps.radius) }
    var strength by rememberSaveable(theme.id) { mutableIntStateOf(initialStrength) }
    var appearance by rememberSaveable(
        theme.id,
        stateSaver = Saver<GlassAppearance, String>({ it.encode() }, { GlassAppearance.decode(it) }),
    ) { mutableStateOf(initialGlass) }
    val draft = KeycapAppearance.fromPrefs(styleId, radius)
    val previewTheme = remember(theme, appearance.accent) { KeyboardThemes.previewTheme(theme, appearance) }
    val initialDark = if (darkMode == 2) isSystemInDarkTheme() else darkMode == 1
    val pager = rememberPagerState(initialPage = if (initialDark) 1 else 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val landscape = config.screenWidthDp > config.screenHeightDp
    val previewHeight = remember(context, config) {
        SettingsPreferences.getKeyboardHeightDp(context, landscape).coerceIn(208, 340).dp
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val pinPreview = theme.id == CRYSTAL_GLASS_ID && !landscape &&
                config.screenHeightDp.dp >= previewHeight + 390.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            Column(
                Modifier.weight(1f, fill = false)
                    .then(if (pinPreview) Modifier else Modifier.verticalScroll(rememberScrollState())),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = theme.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        Modifier.clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh).selectableGroup(),
                    ) {
                        listOf(R.string.s_qianse, R.string.s_shense).forEachIndexed { index, label ->
                            val selected = index == pager.currentPage
                            Box(
                                Modifier.clip(RoundedCornerShape(24.dp))
                                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                    .selectable(
                                        selected = selected,
                                        role = Role.Tab,
                                        onClick = hapticAction { scope.launch { pager.scrollToPage(index) } },
                                    )
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    tr(label),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxWidth().height(previewHeight),
                ) { page ->
                    ThemeKeyboardPreview(previewTheme, page == 1, draft, landscape, strength, appearance)
                }
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .then(if (pinPreview) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier)
                        .padding(horizontal = 16.dp),
                ) {
                    if (theme.id == CRYSTAL_GLASS_ID) {
                        GlassAccentPicker(appearance.accent) { appearance = appearance.copy(accent = it) }
                        Spacer(Modifier.height(8.dp))
                        GlassOptions(appearance) { appearance = it }
                        GlassControl(strength) { strength = it }
                        Spacer(Modifier.height(16.dp))
                    }
                    Text(tr(R.string.keycaps_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    KeycapChoices(draft.style) { styleId = it.id }
                    val hint = when (draft.style) {
                        KeycapStyle.AUTO -> R.string.keycaps_auto_hint
                        KeycapStyle.BARE -> R.string.keycaps_bare_hint
                        KeycapStyle.RAISED -> R.string.keycaps_raised_hint
                        else -> null
                    }
                    if (hint != null) {
                        Text(tr(hint), Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodySmall, color = settingsSecondaryColor())
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr(R.string.keycaps_radius), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (radius < 0) tr(R.string.keycaps_default) else "$radius dp",
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                        )
                        TextButton(
                            onClick = hapticAction { radius = KeycapAppearance.DEFAULT_RADIUS },
                            enabled = radius >= 0,
                        ) { Text(tr(R.string.keycaps_reset)) }
                    }
                    val radiusLabel = tr(R.string.keycaps_radius)
                    val effectiveRadius = resolveKeycapVisuals(
                        draft, theme.id, isTablet(),
                    ).radiusFor(KeysConfigHelper.getKeyboardKeyConfig(), "qwerty", isTablet())
                    HapticStepSlider(
                        value = (if (radius >= 0) radius.toFloat() else effectiveRadius.value)
                            .coerceIn(0f, KeycapAppearance.MAX_RADIUS.toFloat()),
                        onValueChange = { radius = it.roundToInt() },
                        valueRange = 0f..KeycapAppearance.MAX_RADIUS.toFloat(),
                        steps = KeycapAppearance.MAX_RADIUS - 1,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = radiusLabel },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = hapticAction(onDismiss),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(tr(R.string.s_quxiao), fontSize = 16.sp) }
                Button(
                    onClick = hapticAction { onApply(draft, strength, appearance) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(tr(R.string.s_yingyong), fontSize = 16.sp) }
            }
        }
    }
}

@Composable
internal fun GlassSettingHeader(label: String, controls: @Composable RowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 290.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (stacked) {
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = controls)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                controls()
            }
        }
    }
}

@Composable
private fun GlassControl(strength: Int, onStrength: (Int) -> Unit) {
    val label = tr(R.string.glass_strength)
    GlassSettingHeader(label) {
        Text(
            if (strength == 0) tr(R.string.glass_local) else "$strength%",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        TextButton(
            onClick = hapticAction { onStrength(SettingsPreferences.DEFAULT_GLASS_STRENGTH) },
            enabled = strength != SettingsPreferences.DEFAULT_GLASS_STRENGTH,
        ) { Text(tr(R.string.glass_reset_strength)) }
    }
    HapticStepSlider(
        value = strength.toFloat(),
        onValueChange = { onStrength(it.roundToInt()) },
        valueRange = 0f..100f,
        steps = 19,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
    Text(
        tr(if (strength > 0 && KeyboardGlass.isSupported()) R.string.glass_hint else R.string.glass_hint_off),
        style = MaterialTheme.typography.bodySmall,
        color = settingsSecondaryColor(),
    )
}

@Composable
private fun KeycapChoices(current: KeycapStyle, onSelect: (KeycapStyle) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val itemWidth = maxOf(58.dp * LocalDensity.current.fontScale.coerceAtLeast(1f),
            (maxWidth - 24.dp) / KeycapStyle.entries.size)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeycapStyle.entries.forEach { style ->
                val checked = style == current
                val outline = RoundedCornerShape(16.dp)
                val sampleShape = RoundedCornerShape(when (style) {
                    KeycapStyle.ROUND -> 16.dp
                    KeycapStyle.RAISED -> 8.dp
                    else -> 5.dp
                })
                Column(
                    Modifier.width(itemWidth)
                        .clip(outline)
                        .background(if (checked) colors.primaryContainer else colors.surfaceContainerHigh)
                        .then(if (checked) Modifier.border(1.5.dp, colors.primary, outline) else Modifier)
                        .selectable(checked, role = Role.RadioButton, onClick = hapticAction { onSelect(style) })
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val face = when (style) {
                        KeycapStyle.BARE -> Color.Transparent
                        KeycapStyle.AUTO -> colors.secondaryContainer
                        else -> colors.surface
                    }
                    Box(Modifier.size(34.dp, 32.dp), contentAlignment = Alignment.TopCenter) {
                        if (style == KeycapStyle.RAISED) {
                            Box(Modifier.padding(top = 2.dp).size(34.dp, 30.dp).background(colors.outline, sampleShape))
                        }
                        Box(Modifier.size(34.dp, 30.dp).background(face, sampleShape), contentAlignment = Alignment.Center) {
                            Text(
                                if (style == KeycapStyle.AUTO) "Aa" else "A",
                                fontSize = 16.sp, maxLines = 1,
                                color = when {
                                    style == KeycapStyle.AUTO -> colors.onSecondaryContainer
                                    style == KeycapStyle.BARE && checked -> colors.onPrimaryContainer
                                    else -> colors.onSurface
                                },
                            )
                        }
                    }
                    Text(
                        tr(style.label),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (checked) colors.onPrimaryContainer else colors.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ThemeKeyboardPreview(
    theme: KeyboardColorScheme,
    isDark: Boolean,
    draft: KeycapAppearance,
    landscape: Boolean,
    strength: Int = SettingsPreferences.DEFAULT_GLASS_STRENGTH,
    appearance: GlassAppearance = GlassAppearance(),
) {
    val context = LocalContext.current
    val version by KeysConfigHelper.configVersion.collectAsState()
    val layout = remember(version) { KeysConfigHelper.getRowsLayout(isAsciiMode = false) }
    val rows = remember(context, layout) {
        visibleQwertyRows(layout, SettingsPreferences.isEmojiKeyEnabled(context))
    }
    val swipeInput = remember(context) { SettingsPreferences.getSwipeInputMode(context) }
    val letterLevel = remember(context) { SettingsPreferences.getQwertyLetterSizeLevel(context) }
    val textSize = remember(context) { SettingsPreferences.getCandidateTextSize(context) }
    val voiceEnabled = remember(context) { SettingsPreferences.isSttEnabled(context) }
    val schemaName = remember(context) {
        when (SettingsPreferences.getCurrentSchema(context)) {
            "rime_frost" -> "拼音"
            "rime_frost_double_pinyin_flypy" -> "双拼"
            "rime_frost_mixed_flypy" -> "混拼"
            else -> tr(R.string.s_kongge)
        }
    }
    val glass = KeyboardGlass.resolve(theme.id, KeysConfigHelper.getKeyboardGlass(), strength, appearance)
    val keyAlpha = glass.key.alphaFor(isDark) / 100f
    val boardAlpha = 1f
    val palette = resolveKeyboardPalette(theme.id, isDark, keyAlpha, boardAlpha)
    val keyStyles = KeyStyleColors(
        accent = if (isDark) theme.accentDark else theme.accentLight,
        special = palette.specialKeyBackgroundColor,
        key = palette.keyBackgroundColor,
        keyboard = palette.keyboardBackgroundColor,
    )
    val description = tr(R.string.keycaps_qwerty)
    Box(
        Modifier.fillMaxSize()
            .clearAndSetSemantics { contentDescription = description }
            .clip(RoundedCornerShape(16.dp))
            .keyboardSurface(theme.id, isDark, boardAlpha, glass.background.cornerRadius, strength, appearance),
    ) {
        ProvideKeycaps(theme.id, isDark, draft, theme.id == CRYSTAL_GLASS_ID || keyAlpha < 1f, appearance.accent) {
            CompositionLocalProvider(LocalKeyStyleColors provides keyStyles, LocalGlassKeyAlpha provides keyAlpha) {
                QwertyKeyDefaults(landscape, letterLevel) {
                    val shadow = resolveKeyboardShadowParams()
                    val env = QwertyRowEnv(
                        isAsciiMode = false,
                        isShifted = false,
                        shiftMode = ShiftMode.OFF,
                        keyBackgroundColor = palette.keyBackgroundColor,
                        specialKeyBackgroundColor = palette.specialKeyBackgroundColor,
                        keyTextColor = palette.keyTextColor,
                        specialKeyTextColor = palette.specialKeyTextColor,
                        keyboardBackgroundColor = palette.keyboardBackgroundColor,
                        shadowEnabled = shadow.enabled,
                        shadowElevation = shadow.elevation,
                        shadowShapeRadius = shadow.shapeRadius,
                        onKeyPress = {},
                        onKeyPressDown = null,
                        onKeyRelease = null,
                        onCommitText = null,
                        onGestureAction = null,
                        onVoiceModeChange = null,
                        isSttEnabled = voiceEnabled,
                        isVoiceMode = false,
                        isVoiceSticky = false,
                        schemaName = schemaName,
                        enterKeyText = tr(R.string.s_huiche),
                        suppressCursorMove = remember { mutableStateOf(false) },
                        processSwipeState = { _, _ -> },
                        configVersion = version,
                        swipeInputMode = swipeInput,
                        keyBubbleEnabled = false,
                        fontSize = if (LocalGboardStyle.current) GboardStyle.LetterSize else TextUnit.Unspecified,
                        isDarkTheme = isDark,
                    )
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = if (isTablet()) 16.dp else 4.dp)
                            .padding(bottom = 8.dp),
                    ) {
                        CandidateBarPreview(
                            KeyboardThemes.getCandidateTextColor(theme.id, isDark),
                            if (isDark) theme.candidateSelectedTextColorDark else theme.candidateSelectedTextColorLight,
                            (if (isDark) theme.candidateSelectedBgColorDark else theme.candidateSelectedBgColorLight)
                                .takeUnless { it == Color.Unspecified } ?: keyStyles.accent.copy(alpha = 0.2f),
                            textSize,
                        )
                        QwertyRows(layout, rows, env)
                    }
                }
            }
        }
        // 让手势只到达外层翻页和滚动，不触发按键输入、触感或触点采集。
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        })
    }
}

@Composable
private fun CandidateBarPreview(
    textColor: Color,
    selectedTextColor: Color,
    selectedBgColor: Color,
    textSize: Int,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(IconButtonRowHeight)
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewCandidate(
                text = tr(R.string.s_xima),
                isSelected = true,
                textColor = textColor,
                selectedTextColor = selectedTextColor,
                selectedBgColor = selectedBgColor,
                textSize = textSize
            )
            Spacer(modifier = Modifier.width(4.dp))
            PreviewCandidate(
                text = tr(R.string.s_shurufa),
                isSelected = false,
                textColor = textColor,
                selectedTextColor = selectedTextColor,
                selectedBgColor = selectedBgColor,
                textSize = textSize
            )
        }
    }
}

@Composable
private fun PreviewCandidate(
    text: String,
    isSelected: Boolean,
    textColor: Color,
    selectedTextColor: Color,
    selectedBgColor: Color,
    textSize: Int,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (isSelected) selectedBgColor else Color.Transparent)
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = if (isSelected) selectedTextColor else textColor,
            fontSize = textSize.sp,
            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.settings.KeycapAppearance
import com.kingzcheung.xime.settings.KeycapStyle
import com.kingzcheung.xime.settings.KeyboardKeyConfig
import com.kingzcheung.xime.settings.KeyboardShadowConfig
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.isTablet
import com.kingzcheung.xime.ui.theme.GboardStyle
import com.kingzcheung.xime.ui.theme.CRYSTAL_GLASS_ID
import com.kingzcheung.xime.ui.theme.GlassAppearance
import com.kingzcheung.xime.ui.theme.glassActionColor
import com.kingzcheung.xime.ui.theme.glassActionText
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalGboardStyle

internal data class KeycapVisuals(
    val rounded: Boolean = false,
    val raised: Boolean = false,
    val borderless: Boolean = false,
    val radius: Dp? = null,
    val customRadius: Boolean = false,
    val backdrop: Color = Color.Unspecified,
    val crystal: Boolean = false,
    val enterBackground: Color = Color.Unspecified,
    val isDark: Boolean = false,
) {
    fun enterStyle(style: KeyStyleOverride): KeyStyleOverride {
        if (enterBackground == Color.Unspecified || style.background != null) return style
        return style.copy(background = enterBackground, textColor = glassActionText(enterBackground))
    }

    fun letterLabel(key: String, label: String, isAsciiMode: Boolean, isShifted: Boolean): String =
        if (crystal && !isAsciiMode && !isShifted && key.length == 1 &&
            key[0].lowercaseChar() in 'a'..'z' && key.equals(label, ignoreCase = true)
        ) label.lowercase() else label

    fun radiusFor(config: KeyboardKeyConfig, section: String, tablet: Boolean): Dp {
        if (customRadius && radius != null) return radius
        config.spacingOverrides[section]?.cornerRadius?.let { return it.dp }
        return radius ?: keyCornerRadiusFor(config, section, tablet)
    }

    fun shadow(config: KeyboardShadowConfig): KeyboardShadowConfig = when {
        raised || crystal -> config.copy(enabled = true, elevation = 1, shapeRadius = radius?.value?.toInt() ?: config.shapeRadius)
        rounded || borderless -> config.copy(enabled = false)
        customRadius -> config.copy(shapeRadius = checkNotNull(radius).value.toInt())
        else -> config
    }

    fun letterFill(background: Color, foreground: Color): Color {
        if (!borderless || backdrop == Color.Unspecified || backdrop.alpha < 1f ||
            foreground == Color.Unspecified || foreground.alpha < 1f
        ) return background
        val key = foreground.luminance() + 0.05f
        val board = backdrop.luminance() + 0.05f
        return if (maxOf(key, board) >= 4.5f * minOf(key, board)) Color.Transparent else background
    }
}

internal fun resolveKeycapVisuals(
    appearance: KeycapAppearance,
    themeId: String,
    tablet: Boolean,
    backdrop: Color = Color.Unspecified,
    isDark: Boolean = false,
    accent: Int = GlassAppearance.BLUE,
): KeycapVisuals {
    val style = appearance.style
    val crystalTheme = themeId == CRYSTAL_GLASS_ID
    val crystal = crystalTheme && style == KeycapStyle.AUTO
    val rounded = style == KeycapStyle.ROUND || (style == KeycapStyle.AUTO && GboardStyle.matches(themeId))
    val custom = appearance.radius in 0..KeycapAppearance.MAX_RADIUS
    val defaultRadius = when {
        crystal || style == KeycapStyle.ROUND -> 12.dp
        style == KeycapStyle.RAISED -> 9.dp
        style == KeycapStyle.BARE -> 10.dp
        rounded -> GboardStyle.KeyRadius
        else -> null
    }
    return KeycapVisuals(
        rounded = rounded,
        raised = style == KeycapStyle.RAISED,
        borderless = style == KeycapStyle.BARE,
        radius = if (custom) appearance.radius.dp else defaultRadius?.let { if (tablet) maxOf(14.dp, it) else it },
        customRadius = custom,
        backdrop = backdrop,
        crystal = crystal,
        enterBackground = if (crystalTheme) glassActionColor(accent, isDark) else Color.Unspecified,
        isDark = isDark,
    )
}

internal val LocalKeycaps = staticCompositionLocalOf { KeycapVisuals() }

@Composable
internal fun ProvideKeycaps(
    themeId: String,
    isDark: Boolean,
    appearance: KeycapAppearance,
    glass: Boolean = false,
    accent: Int = KeyboardThemes.glassAppearance.accent,
    content: @Composable () -> Unit,
) {
    val tablet = isTablet()
    val theme = KeyboardThemes.getThemeById(themeId)
    val visuals = remember(appearance, themeId, theme, isDark, tablet, glass, accent) {
        // 图片、玻璃与渐变不能保证整行对比度，保留原键底。
        val type = theme.keyboardBackground?.type
        val backdrop = if (glass || themeId == CRYSTAL_GLASS_ID || (type != null && type != "solid")) Color.Unspecified
            else KeyboardThemes.getKeyboardBackgroundColor(themeId, isDark)
        resolveKeycapVisuals(appearance, themeId, tablet, backdrop, isDark, accent)
    }
    CompositionLocalProvider(
        LocalKeycaps provides visuals,
        LocalGboardStyle provides visuals.rounded,
        content = content,
    )
}

@Composable
internal fun styledKeyRadius(config: KeyboardKeyConfig, section: String, tablet: Boolean): Dp =
    LocalKeycaps.current.radiusFor(config, section, tablet)

@Composable
internal fun styledKeyboardShadow(): KeyboardShadowConfig =
    LocalKeycaps.current.shadow(KeysConfigHelper.getKeyboardShadow())

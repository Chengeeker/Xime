package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

internal fun glassActionColor(rgb: Int, dark: Boolean): Color {
    if (rgb == GlassAppearance.BLUE && dark) return Color(0xFF2864DA)
    return Color(0xFF000000L or (rgb.toLong() and 0xFFFFFFL))
}

internal fun glassActionText(color: Color): Color =
    if (color.luminance() > 0.183f) Color.Black else Color.White

/** 保留用户选择的回车色，正文、选中态和控件单独匹配明暗背景。 */
internal fun KeyboardColorScheme.withGlassAccent(rgb: Int): KeyboardColorScheme {
    if (id != CRYSTAL_GLASS_ID || rgb == GlassAppearance.BLUE) return this
    val seed = glassActionColor(rgb, false)
    val light = lerp(seed, Color.White, 0.84f)
    val dark = lerp(seed, Color.Black, 0.62f)
    val dayInk = lerp(seed, Color.Black, 0.62f)
    val nightInk = lerp(seed, Color.White, 0.72f)
    return copy(
        accentLight = if (seed.luminance() > 0.15f) dayInk else seed,
        accentDark = if (seed.luminance() < 0.50f) nightInk else seed,
        primaryLight = if (seed.luminance() > 0.15f) dayInk else seed,
        primaryDark = if (seed.luminance() < 0.50f) nightInk else seed,
        primaryContainerLight = light, primaryContainerDark = dark,
        candidateSelectedTextColorLight = dayInk, candidateSelectedBgColorLight = light,
        candidateSelectedTextColorDark = nightInk, candidateSelectedBgColorDark = dark,
    )
}

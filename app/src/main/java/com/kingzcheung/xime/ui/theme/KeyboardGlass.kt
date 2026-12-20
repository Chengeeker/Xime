package com.kingzcheung.xime.ui.theme

import android.os.Build
import com.kingzcheung.xime.settings.GlassBackgroundConfig
import com.kingzcheung.xime.settings.GlassKeyConfig
import com.kingzcheung.xime.settings.KeyboardGlassConfig

object KeyboardGlass {
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** 只有明确选择晶透主题才启用内置参数，其他配色继续读取原 YAML。 */
    fun resolve(themeId: String, base: KeyboardGlassConfig, strength: Int): KeyboardGlassConfig {
        if (themeId != CRYSTAL_GLASS_ID) return base
        val level = strength.coerceIn(0, 100)
        return KeyboardGlassConfig(
            background = GlassBackgroundConfig(
                alpha = 56,
                alphaDark = 68,
                blurRadius = if (level == 0) 0 else 30 + level,
                cornerRadius = 18,
            ),
            key = GlassKeyConfig(),
        )
    }
}

/** 高度为零表示全屏透明宿主，绝不在这个状态下请求背景模糊。 */
internal data class GlassWindowPlan(
    val heightPx: Int = 0,
    val radiusPx: Int = 0,
    val cornerDp: Int = 0,
    val alpha: Float = 1f,
) {
    fun fits(actualHeightPx: Int, requestedHeightPx: Int): Boolean =
        heightPx > 0 && actualHeightPx == heightPx && requestedHeightPx == heightPx
}

internal fun planGlassWindow(
    background: GlassBackgroundConfig,
    dark: Boolean,
    allowed: Boolean,
    visible: Boolean,
    floating: Boolean,
    compact: Boolean,
    resizing: Boolean,
    constrained: Boolean,
    insetSides: Boolean,
    heightPx: Int,
    screenHeightPx: Int,
): GlassWindowPlan {
    val alpha = background.alphaFor(dark).coerceIn(0, 100)
    if (!allowed || !visible || floating || compact || resizing || constrained || insetSides ||
        heightPx <= 0 || heightPx >= screenHeightPx || background.blurRadius <= 0 || alpha == 100
    ) return GlassWindowPlan()
    return GlassWindowPlan(
        heightPx = heightPx,
        radiusPx = background.blurRadius.coerceAtMost(150),
        cornerDp = background.cornerRadius.coerceIn(0, 96),
        alpha = alpha / 100f,
    )
}

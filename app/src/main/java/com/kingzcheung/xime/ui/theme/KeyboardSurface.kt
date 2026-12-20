package com.kingzcheung.xime.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

const val CRYSTAL_GLASS_ID = "crystal_glass"

@Composable
fun Modifier.keyboardSurface(
    themeId: String,
    dark: Boolean,
    alpha: Float,
    cornerRadius: Int,
    strength: Int = 65,
    appearance: GlassAppearance = GlassAppearance(),
): Modifier {
    val tint = alpha.coerceIn(0f, 1f)
    if (themeId != CRYSTAL_GLASS_ID) {
        return keyboardBackground(
            KeyboardThemes.getThemeById(themeId).keyboardBackground,
            dark,
            KeyboardThemes.getKeyboardBackgroundColor(themeId, dark),
            tint,
            cornerRadius,
        )
    }
    if (tint == 1f) return crystalSample(dark, strength, cornerRadius, appearance)
    if (appearance.mode != GlassMode.FROSTED) {
        return keyboardOptics(dark, tint, strength, cornerRadius, appearance)
    }

    // 窗口已模糊时只铺一层薄雾，让实际底色透过来。
    val veil = (if (dark) Color(0xFF202329) else Color(0xFFF3F5F7)).copy(alpha = tint)
    return drawWithCache {
        keyboardBackdrop(cornerRadius) { drawRect(veil) }
    }
}

internal data class CrystalPalette(
    val base: Color,
    val rose: Color,
    val sky: Color,
    val mint: Color,
    val radius: Float,
)

internal fun crystalPalette(dark: Boolean, strength: Int): CrystalPalette {
    val level = strength.coerceIn(0, 100)
    val base = if (dark) Color(0xFF24282E) else Color(0xFFE6E9ED)
    fun tint(rich: Color, normal: Color): Color = when {
        level == 0 || level == 65 -> normal
        level < 65 -> lerp(rich, normal, level / 65f)
        else -> lerp(normal, base, (level - 65) / 70f)
    }
    val radius = 0.40f + (if (level == 0) 65 else level) * 0.004f
    return if (dark) {
        CrystalPalette(
            base,
            tint(Color(0xFF54363D), Color(0xFF3B3033)),
            tint(Color(0xFF224363), Color(0xFF263643)),
            tint(Color(0xFF18493E), Color(0xFF233632)),
            radius,
        )
    } else {
        CrystalPalette(
            base,
            tint(Color(0xFFDEAAA2), Color(0xFFDACDCA)),
            tint(Color(0xFFACD6FC), Color(0xFFDCEAF5)),
            tint(Color(0xFF95CBB8), Color(0xFFC7D4D0)),
            radius,
        )
    }
}

// 预览与无系统模糊时共用。以底板宽高归一化，横屏和平板上保留色块位置。
@Composable
fun Modifier.crystalSample(
    dark: Boolean,
    strength: Int,
    cornerRadius: Int,
    appearance: GlassAppearance = GlassAppearance(),
): Modifier {
    if (appearance.mode != GlassMode.FROSTED) {
        return keyboardOptics(dark, 1f, strength, cornerRadius, appearance)
    }
    return drawWithCache {
        val wash = crystalWash(crystalPalette(dark, strength))
        val glint = Color.White.copy(alpha = if (dark) 0.15f else 0.55f)
        val edge = Size(size.width, 0.75.dp.toPx().coerceAtMost(size.height))
        keyboardBackdrop(cornerRadius) {
            wash()
            drawRect(glint, size = edge)
        }
    }
}

internal fun crystalWash(palette: CrystalPalette): DrawScope.() -> Unit {
    val unit = Size(1f, 1f)
    fun wash(color: Color, x: Float, y: Float) = Brush.radialGradient(
        0f to color,
        0.25f to color.copy(alpha = 0.86f),
        0.72f to color.copy(alpha = 0.17f),
        1f to color.copy(alpha = 0f),
        center = Offset(x, y),
        radius = palette.radius,
    )
    val rose = wash(palette.rose, 0.06f, 0.06f)
    val sky = wash(palette.sky, 0.92f, 0.08f)
    val mint = wash(palette.mint, 0.14f, 1f)
    return {
        drawRect(palette.base)
        if (size.width > 0f && size.height > 0f) {
            scale(size.width, size.height, pivot = Offset.Zero) {
                drawRect(rose, size = unit)
                drawRect(sky, size = unit)
                drawRect(mint, size = unit)
            }
        }
    }
}

/** 只在绘制底板时裁剪，按键和上浮气泡不受影响。 */
internal fun CacheDrawScope.keyboardBackdrop(
    cornerRadius: Int,
    paint: DrawScope.() -> Unit,
): DrawResult {
    val radius = minOf(cornerRadius.dp.toPx(), size.width / 2f, size.height)
    if (radius <= 0f) return onDrawBehind(paint)
    val outline = keyboardOutline(radius)
    return onDrawBehind { clipPath(outline) { paint() } }
}

internal fun CacheDrawScope.keyboardOutline(radius: Float): Path {
    val top = CornerRadius(radius, radius)
    return Path().apply {
        addRoundRect(
            RoundRect(
                left = 0f,
                top = 0f,
                right = size.width,
                bottom = size.height,
                topLeftCornerRadius = top,
                topRightCornerRadius = top,
            )
        )
    }
}

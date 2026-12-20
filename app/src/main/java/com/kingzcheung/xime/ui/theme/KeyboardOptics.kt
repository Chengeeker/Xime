// Adapted from Lucent Player 9f29d73c, GlassOptics.kt. Copyright (c) 2026 Chengeeker.
// MIT license, see assets/NOTICE.txt.
package com.kingzcheung.xime.ui.theme

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp

private val classicGlass = LucentGlass(refraction = 78, dispersion = 36, blur = 2f, highlight = 92)

internal fun GlassAppearance.keyboardLens(): LucentGlass? = when (mode) {
    GlassMode.FROSTED -> null
    GlassMode.CLASSIC -> classicGlass
    GlassMode.CUSTOM -> custom
}

internal val LucentGlass.hasLensEffect: Boolean get() = refraction > 0 || highlight > 0
internal val LucentGlass.edgeShift: Float get() = refraction * 0.01f
internal val LucentGlass.colorSeparation: Float get() = dispersion * 0.00032f
internal val LucentGlass.rimIntensity: Float get() = highlight * 0.01f

internal fun lensPalette(dark: Boolean, strength: Int, appearance: GlassAppearance): CrystalPalette {
    val lens = appearance.keyboardLens() ?: return crystalPalette(dark, strength)
    val level = if (strength <= 0) 65 else strength.coerceAtMost(100)
    val clear = if (appearance.mode == GlassMode.CLASSIC) level * 2 / 3 else level
    val colors = crystalPalette(dark, clear.coerceAtLeast(1))
    val accent = Color(appearance.accent or 0xFF000000.toInt())
    val softness = lens.blur / 24f
    val sky = lerp(colors.sky, accent, if (dark) 0.14f else 0.11f)
    return colors.copy(
        sky = lerp(sky, colors.base, softness * 0.45f),
        radius = colors.radius + softness * 0.18f,
    )
}

@Composable
internal fun Modifier.keyboardOptics(
    dark: Boolean,
    alpha: Float,
    strength: Int,
    cornerRadius: Int,
    appearance: GlassAppearance,
): Modifier {
    val lens = appearance.keyboardLens() ?: return this
    val shader = if (Build.VERSION.SDK_INT >= 33 && lens.hasLensEffect) remember { KeyboardShader() } else null
    return drawWithCache {
        if (size.width <= 0f || size.height <= 0f || alpha <= 0f) return@drawWithCache onDrawBehind {}
        val radius = minOf(cornerRadius.coerceAtLeast(0).dp.toPx(), size.width / 2f, size.height)
        val palette = lensPalette(dark, strength, appearance)
        val veil = if (dark) Color(0xFF202329) else Color(0xFFF3F5F7)
        val base: DrawScope.() -> Unit = if (alpha < 1f) {
            { drawRect(veil) }
        } else {
            crystalWash(palette)
        }
        val edge = lensEdge(radius, lens, palette.sky, dark)
        // 始终只记录本地色块和反光带。clip、模糊、折射都不会接触按键或窗口背后的内容。
        val layer = if (Build.VERSION.SDK_INT >= 31) {
            val effect = try {
                lensEffect(lens, shader, radius)
            } catch (_: RuntimeException) {
                null
            }
            if (effect == null) null else obtainGraphicsLayer().also { surface ->
                surface.alpha = alpha
                surface.renderEffect = effect.asComposeRenderEffect()
                surface.record {
                    base()
                    edge(shader == null)
                }
            }
        } else null
        keyboardBackdrop(cornerRadius) {
            if (layer != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                drawLayer(layer)
            } else {
                if (alpha < 1f) drawRect(veil.copy(alpha = alpha)) else base()
                edge(true)
            }
        }
    }
}

/** 光带为折射提供局部明暗变化。旧系统按折射量调整边缘宽度，并分离两侧颜色。 */
private fun CacheDrawScope.lensEdge(
    radius: Float,
    lens: LucentGlass,
    tint: Color,
    dark: Boolean,
): DrawScope.(Boolean) -> Unit {
    val outline = keyboardOutline(radius)
    val fade = 1f / (1f + lens.blur * 0.14f)
    val bend = lens.edgeShift
    val split = bend * lens.colorSeparation
    val glint = lens.rimIntensity
    val width = minOf(24.dp.toPx(), maxOf(5.dp.toPx(), radius), size.minDimension * 0.4f)
    val band = Stroke(width * 1.55f)
    val seam = Stroke(2.6.dp.toPx())
    val inset = Stroke(width * (0.45f + bend * 0.54f))
    val rim = Stroke((1.6f + 12f * split).dp.toPx())
    val shade = if (dark) Color(0xFF05080F) else Color(0xFF536484)
    val sheen = Brush.linearGradient(
        listOf(Color.White, tint, shade, Color.White),
        start = Offset.Zero,
        end = Offset(size.width, size.height),
    )
    val fringe = Brush.linearGradient(
        listOf(Color(0xFF55D8FF), Color(0xFFFF8A89), Color(0xFF897AFF)),
        start = Offset.Zero,
        end = Offset(size.width, size.height),
    )
    return { fallback ->
        if (lens.blur > 0f) drawPath(outline, sheen, alpha = 0.11f * fade, style = seam)
        if (bend > 0f) {
            drawPath(outline, sheen, alpha = 0.14f * bend * fade, style = band)
            drawPath(outline, shade, alpha = 0.12f * bend * fade, style = inset)
            drawPath(outline, sheen, alpha = 0.26f * bend * fade, style = seam)
        }
        if (fallback) {
            if (split > 0f) drawPath(outline, fringe, alpha = 3.6f * split * fade, style = rim)
            if (glint > 0f) drawPath(outline, Color.White, alpha = glint * 0.35f, style = seam)
        }
    }
}

@RequiresApi(31)
private fun CacheDrawScope.lensEffect(
    lens: LucentGlass,
    shader: KeyboardShader?,
    radius: Float,
): RenderEffect? {
    val blur = if (lens.blur > 0f) {
        val px = lens.blur.dp.toPx()
        RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP)
    } else null
    if (!lens.hasLensEffect) return blur
    if (Build.VERSION.SDK_INT < 33 || shader == null) return blur
    val optics = shader.effect(lens, size, density, radius)
    return if (blur == null) optics else RenderEffect.createChainEffect(optics, blur)
}

@RequiresApi(33)
private class KeyboardShader {
    private val shader by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(CUSTOM_LENS_SHADER) }

    fun effect(lens: LucentGlass, size: Size, density: Float, radius: Float): RenderEffect {
        shader.setFloatUniform("surface", size.width, size.height, 0f, density)
        shader.setFloatUniform("corners", radius, 0f, 0f, 24f)
        shader.setFloatUniform(
            "optics", lens.edgeShift, lens.colorSeparation, lens.rimIntensity,
        )
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }
}

internal const val CUSTOM_LENS_SHADER = """
    uniform shader content;
    uniform float4 surface;
    uniform float4 corners;
    uniform float3 optics;

    half4 main(float2 coord) {
        float2 halfSize = surface.xy * 0.5;
        float2 p = coord - surface.z - halfSize;
        float dp = surface.w;
        float radius = p.y < 0.0 ? corners.x : corners.y;
        float band = min(corners.w * dp, min(halfSize.x, halfSize.y) * 0.82);
        float depth = halfSize.y - abs(p.y);
        float2 normal = float2(0.0, sign(p.y));
        bool header = corners.z > 0.5;
        if (!header) {
            float2 q = abs(p) - halfSize + radius;
            float2 arc = max(q, float2(0.0));
            float arcLength = length(arc);
            depth = radius - arcLength - min(max(q.x, q.y), 0.0);
            if (arcLength > 0.001) {
                normal = sign(p) * arc / arcLength;
            } else if (q.x > q.y) {
                normal = float2(sign(p.x), 0.0);
            }
            band = min(band, max(radius, dp * 5.0));
        }
        if (depth >= band) return content.eval(coord);
        float t = clamp(1.0 - depth / max(band, 0.001), 0.0, 1.0);
        float bend = 1.0 - sqrt(max(1.0 - t * t, 0.0));
        float2 shift = normal * (bend * band * optics.x);
        float2 center = coord - shift;
        half4 pixel = content.eval(center);
        if (optics.y > 0.0 && optics.x > 0.0) {
            float2 separation = shift * optics.y;
            pixel.r = content.eval(center - separation).r;
            pixel.b = content.eval(center + separation).b;
        }
        float light = 0.09 * t * t;
        if (!header) {
            float side = dot(normal, float2(0.60, 0.80));
            float rim = 1.0 - smoothstep(0.0, dp * 1.35, depth);
            light = (0.13 + 0.65 * side * side) * (rim + 0.16 * bend);
        }
        pixel.rgb = mix(pixel.rgb, half3(pixel.a), half(clamp(light * optics.z, 0.0, 1.0)));
        return pixel;
    }
"""

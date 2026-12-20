// Adapted from LucentUI 37679e20 / Review 7863e4b1. Copyright (c) 2026 Chengeeker, MIT.
package com.kingzcheung.xime.password

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kingzcheung.xime.ui.theme.CUSTOM_LENS_SHADER
import kotlin.math.roundToInt

private class VaultBackdrop(val layer: GraphicsLayer, val lifecycle: Lifecycle) {
    var origin by mutableStateOf(Offset.Zero)
    val active: Boolean get() = lifecycle.currentState == Lifecycle.State.RESUMED
}

private val LocalVaultBackdrop = staticCompositionLocalOf<VaultBackdrop?> { null }

// 在暂停时立即清除绘制指令，不依赖后台还能执行下一帧重组。
@Composable
private fun rememberVaultLayer(lifecycle: Lifecycle): GraphicsLayer {
    val layer = rememberGraphicsLayer()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    DisposableEffect(lifecycle, layer, density, direction) {
        fun clear() {
            if (!layer.isReleased) layer.record(density, direction, IntSize(1, 1)) {}
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) clear()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            clear()
        }
    }
    return layer
}

@Composable
internal fun VaultBackdropHost(
    modifier: Modifier = Modifier,
    captureAllowed: Boolean = false,
    overlay: @Composable BoxScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    var generation by remember(lifecycle) { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) generation++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val source = if (captureAllowed && Build.VERSION.SDK_INT >= 31 && LocalView.current.isHardwareAccelerated &&
        state.isAtLeast(Lifecycle.State.RESUMED)
    ) {
        // 快速暂停再恢复可能落在同一帧，不能复用已被清空的录制层。
        val layer = key(generation) { rememberVaultLayer(lifecycle) }
        remember(layer, lifecycle) { VaultBackdrop(layer, lifecycle) }
    } else null
    val record = if (source == null) Modifier else Modifier
        .onGloballyPositioned { source.origin = it.positionInRoot() }
        .drawWithContent {
            if (source.active && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                source.layer.record { this@drawWithContent.drawContent() }
                drawLayer(source.layer)
            } else {
                drawContent()
            }
        }
    val background = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().then(record).background(background),
            content = content,
        )
        // 采样者只存在于同窗口的覆盖层，避免导航与标题采到自身。
        CompositionLocalProvider(LocalVaultBackdrop provides source) { overlay() }
    }
}

@Composable
internal fun vaultGlassActive(): Boolean = LocalVaultBackdrop.current != null

@Composable
internal fun VaultHeaderSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val color = MaterialTheme.colorScheme.background
    Column(
        modifier.fillMaxWidth().clipToBounds().vaultFrost(color, header = true),
        content = content,
    )
}

@Composable
internal fun Modifier.vaultFrost(color: Color, header: Boolean = false): Modifier {
    val source = LocalVaultBackdrop.current
    if (source == null || Build.VERSION.SDK_INT < 31) return background(color)
    var position by remember { mutableStateOf(Offset.Zero) }
    val layer = key(source) { rememberVaultLayer(source.lifecycle) }
    return onGloballyPositioned { position = it.positionInRoot() }.drawWithCache {
        val radius = if (header) 20.dp.toPx() else 2.dp.toPx()
        val lens = if (!header && Build.VERSION.SDK_INT >= 33 && size.minDimension > 0f) {
            vaultLens(size, density, radius)
        } else null
        layer.renderEffect = lens ?: BlurEffect(radius, radius, TileMode.Clamp)
        val protection = if (header) Brush.verticalGradient(
            listOf(color.copy(alpha = .95f), color.copy(alpha = 0f)),
        ) else null
        onDrawBehind {
            if (!source.active || !drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
                size.minDimension <= 0f || source.layer.size.width == 0 || source.layer.size.height == 0
            ) {
                drawRect(color)
            } else {
                val delta = source.origin - position
                layer.record {
                    drawRect(color)
                    translate(delta.x, delta.y) { drawLayer(source.layer) }
                }
                drawLayer(layer)
                drawRect(color.copy(alpha = if (header) .45f else .75f))
                if (protection != null) drawRect(protection)
            }
        }
    }
}

// 只在按住时合成水滴。取样尺寸固定，动画期间不重复编译着色器。
@Composable
internal fun Modifier.vaultDroplet(position: () -> Float, pressure: () -> Float): Modifier {
    val source = LocalVaultBackdrop.current ?: return this
    var origin by remember { mutableStateOf(Offset.Zero) }
    val scene = key(source) { rememberVaultLayer(source.lifecycle) }
    val water = key(source) { rememberVaultLayer(source.lifecycle) }
    return onGloballyPositioned { origin = it.positionInRoot() }.drawWithCache {
        val slot = (size.width - 8.dp.toPx()) / 3f
        val bodyHeight = size.height - 8.dp.toPx()
        if (slot <= 0f || bodyHeight <= 0f) return@drawWithCache onDrawWithContent { drawContent() }
        val span = IntSize(
            (slot * 1.06f + 24.dp.toPx()).roundToInt().coerceAtLeast(1),
            (bodyHeight * 1.06f + 16.dp.toPx()).roundToInt().coerceAtLeast(1),
        )
        val width = span.width.toFloat()
        val height = span.height.toFloat()
        val oval = Path().apply {
            addRoundRect(RoundRect(Rect(0f, 0f, width, height), CornerRadius(minOf(width, height) / 2f)))
        }
        var prepared = false
        val rim = Stroke(width = 1.dp.toPx())
        onDrawWithContent {
            val press = pressure()
            if (press <= .001f || !source.active || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                drawContent()
                return@onDrawWithContent
            }
            if (!prepared) {
                prepared = true
                if (Build.VERSION.SDK_INT >= 33) water.renderEffect = vaultLens(Size(width, height), density, 0f)
            }
            scene.record { this@onDrawWithContent.drawContent() }
            drawLayer(scene)
            val dx = 4.dp.toPx() + slot * (position() + .5f) - width / 2f
            val dy = (size.height - height) / 2f
            val delta = source.origin - origin
            water.record(size = span) {
                translate(delta.x - dx, delta.y - dy) { drawLayer(source.layer) }
                translate(-dx, -dy) { drawLayer(scene) }
            }
            water.alpha = press
            translate(dx, dy) {
                val scaleX = 1f - (1f - slot / width) * (1f - press)
                val scaleY = 1f - (1f - bodyHeight / height) * (1f - press)
                scale(scaleX, scaleY, Offset(width / 2f, height / 2f)) {
                    clipPath(oval) { drawLayer(water) }
                    drawPath(oval, Color.White, .45f * press, rim)
                }
            }
        }
    }
}

@RequiresApi(33)
private fun vaultLens(size: Size, density: Float, blur: Float): androidx.compose.ui.graphics.RenderEffect? =
    try {
        val radius = size.minDimension / 2f
        val shader = RuntimeShader(CUSTOM_LENS_SHADER).apply {
            setFloatUniform("surface", size.width, size.height, 0f, density)
            setFloatUniform("corners", radius, radius, 0f, if (blur > 0f) 24f else 12f)
            setFloatUniform("optics", 1f, .02016f, .8f)
        }
        val lens = RenderEffect.createRuntimeShaderEffect(shader, "content")
        if (blur > 0f) {
            RenderEffect.createChainEffect(
                lens, RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
            ).asComposeRenderEffect()
        } else lens.asComposeRenderEffect()
    } catch (_: RuntimeException) {
        null
    }

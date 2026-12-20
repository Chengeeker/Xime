// Adapted from LucentUI 37679e20 / Review 7863e4b1. Copyright (c) 2026 Chengeeker, MIT.
package com.kingzcheung.xime.password

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.kingzcheung.xime.ui.theme.performXimeHapticFeedback
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

private val names = listOf("密码库", "验证码", "生成器")

private fun Density.barHeight(): Dp = maxOf(56.dp, 36.dp + 13.sp.toDp())
private fun barGap(inset: Dp) = if (inset > 0.dp) 6.dp else 14.dp

@Composable
internal fun vaultNavigationInset(): Dp {
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return bottom + barGap(bottom) + LocalDensity.current.barHeight() + 8.dp
}

internal fun vaultBarWidth(available: Dp, label: Dp): Dp {
    val normal = minOf(440.dp, available - 40.dp) * (2f / 3f)
    val accessible = 8.dp + maxOf(48.dp, label + 8.dp) * 3
    return maxOf(normal, accessible).coerceAtMost(available)
}

internal fun vaultReleaseTarget(
    start: Int, proposed: Int, velocity: Float, longPress: Boolean, dragged: Boolean, moved: Boolean,
    cancelled: Boolean,
): Int? {
    if (cancelled || (moved && !dragged)) return null
    val target = if (dragged && abs(velocity) >= 1000f) {
        (start + if (velocity > 0) 1 else -1).coerceIn(0, 2)
    } else proposed.coerceIn(0, 2)
    return if ((longPress || dragged) && target == start) null else target
}

private fun vaultSpring(milliseconds: Int, bounce: Float): SpringSpec<Float> = spring(
    dampingRatio = 1 - bounce,
    stiffness = (4 * PI * PI / (milliseconds / 1000.0).pow(2)).toFloat(),
)

@Composable
internal fun VaultNavigation(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val appDensity = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val view = LocalView.current
    val pulse = remember(view) { { view.performXimeHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) } }
    val currentSelect by rememberUpdatedState(onSelect)
    val currentIndex by rememberUpdatedState(selected)
    val safe = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    BoxWithConstraints(
        modifier.fillMaxWidth().windowInsetsPadding(safe).navigationBarsPadding().padding(bottom = barGap(bottom)),
        contentAlignment = Alignment.Center,
    ) {
        val label = with(appDensity) { 11.sp.toDp() * 3 }
        val width = vaultBarWidth(maxWidth, label)
        val textVisible = (width - 8.dp) / 3 >= label + 4.dp
        val height = if (textVisible) appDensity.barHeight() else 56.dp
        var touching by remember { mutableStateOf(false) }
        var dragging by remember { mutableStateOf(false) }
        var longPressed by remember { mutableStateOf(false) }
        var target by remember { mutableFloatStateOf(selected.toFloat()) }
        val held = touching && dragging
        val water = touching && longPressed
        val lens by animateFloatAsState(
            if (held) target else selected.toFloat(),
            vaultSpring(if (held) 150 else 350, if (held) .14f else .15f), label = "vault-position",
        )
        val press by animateFloatAsState(
            if (water) 1f else 0f,
            if (water) vaultSpring(300, .15f) else tween(240, easing = FastOutSlowInEasing),
            label = "vault-thickness",
        )
        Box(
            Modifier.size(width, height).selectableGroup().pointerInput(rtl, appDensity, width, height, view) {
                coroutineScope {
                    val gestureScope = this
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = currentIndex
                        val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                        var moved = false
                        var cancelled = false
                        fun slot(x: Float): Float {
                            val value = (x / size.width.coerceAtLeast(1) * 3 - .5f).coerceIn(0f, 2f)
                            return if (rtl) 2f - value else value
                        }
                        target = slot(down.position.x)
                        touching = true
                        val timer = gestureScope.launch {
                            delay(220)
                            longPressed = true
                            dragging = true
                            pulse()
                        }
                        down.consume()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || change.isConsumed ||
                                    event.changes.any { it.id != down.id && it.pressed }
                                ) {
                                    cancelled = true
                                    break
                                }
                                tracker.addPosition(change.uptimeMillis, change.position)
                                val delta = change.position - down.position
                                if (delta.getDistance() > viewConfiguration.touchSlop) {
                                    timer.cancel()
                                    moved = true
                                    if (abs(delta.x) > abs(delta.y)) dragging = true
                                }
                                target = slot(change.position.x)
                                change.consume()
                                if (!change.pressed) break
                            }
                            val velocity = tracker.calculateVelocity().x / appDensity.density * if (rtl) -1 else 1
                            vaultReleaseTarget(
                                start, target.roundToInt(), velocity, longPressed, dragging, moved, cancelled,
                            )?.let {
                                if (!longPressed) pulse()
                                currentSelect(it)
                            }
                        } finally {
                            timer.cancel()
                            touching = false
                            dragging = false
                            longPressed = false
                        }
                    }
                }
            },
        ) {
            VaultNavigationMaterial(
                textVisible, position = { if (rtl) 2f - lens else lens }, pressure = { press.coerceIn(0f, 1f) },
            )
            Row(Modifier.fillMaxSize()) {
                names.forEachIndexed { index, labelName ->
                    var focus by remember { mutableStateOf(false) }
                    val highlight = if (focus) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                        else Modifier
                    Box(
                        Modifier.weight(1f).fillMaxHeight().then(highlight).semantics {
                            text = AnnotatedString(labelName)
                            role = Role.Tab
                            this.selected = currentIndex == index
                            onClick { pulse(); currentSelect(index); true }
                        }.onKeyEvent { event ->
                            if (event.key == Key.Enter || event.key == Key.Spacebar ||
                                event.key == Key.DirectionCenter
                            ) {
                                if (event.type == KeyEventType.KeyUp) {
                                    pulse()
                                    currentSelect(index)
                                }
                                true
                            } else false
                        }.onFocusChanged { focus = it.isFocused }.focusable(),
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultNavigationMaterial(textVisible: Boolean, position: () -> Float, pressure: () -> Float) {
    val normal = rememberGraphicsLayer()
    val active = rememberGraphicsLayer()
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < .5f
    val glass = vaultGlassActive()
    val base = if (glass) { if (dark) Color.Black else Color.White } else scheme.surfaceContainerHigh
    val rim = remember {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = .45f), Color.White.copy(alpha = .12f)))
    }
    val outline = if (dark && glass) Modifier.border(.75.dp, rim, CircleShape) else Modifier
    val pillColor = if (glass) (if (dark) Color.White else Color.Black).copy(alpha = 38f / 255)
        else scheme.secondaryContainer
    val path = remember { Path() }
    Box(Modifier.fillMaxSize().vaultDroplet(position, pressure)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).vaultFrost(base).then(outline))
        VaultLabels(normal, textVisible, false, if (dark && glass) Color.White else scheme.onSurfaceVariant)
        VaultLabels(active, textVisible, true, if (glass) scheme.primary else scheme.onSecondaryContainer)
        Box(Modifier.fillMaxSize().drawWithContent {
            val slot = (size.width - 8.dp.toPx()) / 3f
            if (slot <= 0f) return@drawWithContent
            val center = 4.dp.toPx() + slot * (position() + .5f)
            val width = slot * (1 + .06f * pressure()) + 24.dp.toPx() * pressure()
            val height = (size.height - 8.dp.toPx()) * (1 + .06f * pressure()) + 16.dp.toPx() * pressure()
            val pill = Rect(
                center - width / 2f, (size.height - height) / 2f,
                center + width / 2f, (size.height + height) / 2f,
            )
            val corner = CornerRadius(height / 2f)
            path.reset()
            path.addRoundRect(RoundRect(pill, corner))
            drawRoundRect(pillColor, pill.topLeft, pill.size, corner, alpha = 1f - pressure() * .65f)
            clipPath(path, ClipOp.Difference) { drawLayer(normal) }
            clipPath(path) { drawLayer(active) }
        })
    }
}

@Composable
private fun VaultLabels(layer: GraphicsLayer, labels: Boolean, active: Boolean, tint: Color) {
    val icons = remember(active) {
        if (active) listOf(Icons.Rounded.Lock, Icons.Rounded.Schedule, Icons.Rounded.Autorenew)
        else listOf(Icons.Outlined.Lock, Icons.Outlined.Schedule, Icons.Outlined.Autorenew)
    }
    Row(
        Modifier.fillMaxSize().drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
        }.clearAndSetSemantics {}.padding(horizontal = 4.dp),
    ) {
        names.forEachIndexed { index, name ->
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(icons[index], null, Modifier.size(24.dp), tint = tint)
                if (labels) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        name, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1, color = tint,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

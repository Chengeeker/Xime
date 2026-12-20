package com.kingzcheung.xime.ui.theme

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowManager
import java.util.function.Consumer

/** 只负责 IME 窗口的透明轮廓和系统背景模糊。底色由 Compose 画一次。 */
internal class KeyboardGlassWindow(
    private val onAlpha: (Float) -> Unit,
) {
    private var window: Window? = null
    private var listener: Consumer<Boolean>? = null
    private var allowed = false
    private var failed = false
    private var requested = GlassWindowPlan()
    private var radius = 0
    private var corner = -1
    private var alpha = 1f
    private val onLayout = View.OnLayoutChangeListener { decor, _, _, _, _, _, _, _, _ ->
        val win = window ?: return@OnLayoutChangeListener
        // ROM 未接受指定高度时不要把键盘裁在小窗中，当前会话改用兼容底板。
        if (allowed && requested.heightPx > 0 && win.attributes.height == requested.heightPx &&
            decor.height > 0 && decor.height < requested.heightPx
        ) failed = true
        sync()
    }

    fun attach(win: Window) {
        if (window === win) return
        release()
        window = win
        corner = -1
        failed = false
        win.decorView.addOnLayoutChangeListener(onLayout)
        updateOutline(win, 0)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        // IME 的系统窗口主题属性，与应用内可拖动的小键盘是两件事。
        val translucent = TypedValue()
        if (!win.isFloating || !win.context.theme.resolveAttribute(
                android.R.attr.windowIsTranslucent, translucent, true,
            ) || translucent.data == 0
        ) return
        val manager = win.context.getSystemService(WindowManager::class.java) ?: return
        val callback = Consumer<Boolean> { enabled ->
            if (window === win && allowed != enabled) {
                allowed = enabled
                sync()
            }
        }
        try {
            manager.addCrossWindowBlurEnabledListener(win.context.mainExecutor, callback)
            listener = callback
        } catch (_: RuntimeException) {
            allowed = false
        }
    }

    fun apply(plan: GlassWindowPlan) {
        if (plan == requested) return
        if (plan.heightPx == 0) failed = false
        requested = plan
        sync()
    }

    fun configure(win: Window) {
        val plan = if (window === win && allowed && !failed) requested else GlassWindowPlan()
        if (plan.heightPx > 0 || setRadius(win, 0)) setHeight(win, plan.heightPx)
    }

    private fun sync() {
        val win = window ?: return
        val plan = if (allowed && !failed) requested else GlassWindowPlan()
        val decor = win.decorView
        val ready = decor.isAttachedToWindow && plan.fits(decor.height, win.attributes.height)
        // 先撤掉模糊再扩窗。收窄时等系统实际布局完成，避免把应用上半屏一起糊掉。
        if (!ready) {
            publish(1f)
            if (!setRadius(win, 0)) return
            updateOutline(win, plan.cornerDp)
            setHeight(win, plan.heightPx)
            return
        }
        updateOutline(win, plan.cornerDp)
        if (setRadius(win, plan.radiusPx)) {
            publish(plan.alpha)
        } else {
            failed = true
            publish(1f)
            if (setRadius(win, 0)) setHeight(win, 0)
        }
    }

    private fun setHeight(win: Window, heightPx: Int) {
        val target = if (heightPx > 0) heightPx else MATCH_PARENT
        if (win.attributes.height != target || win.attributes.width != MATCH_PARENT) {
            win.setLayout(MATCH_PARENT, target)
        }
    }

    private fun setRadius(win: Window, px: Int): Boolean {
        if (px == radius) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            win.setBackgroundBlurRadius(px)
            radius = px
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun updateOutline(win: Window, cornerDp: Int) {
        if (corner == cornerDp) return
        val px = cornerDp * win.context.resources.displayMetrics.density
        win.setBackgroundDrawable(GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            if (px > 0) cornerRadii = floatArrayOf(px, px, px, px, 0f, 0f, 0f, 0f)
        })
        corner = cornerDp
    }

    private fun publish(next: Float) {
        if (alpha == next) return
        alpha = next
        onAlpha(next)
    }

    fun release() {
        val win = window ?: return
        window = null
        win.decorView.removeOnLayoutChangeListener(onLayout)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listener?.let { callback ->
                runCatching {
                    win.context.getSystemService(WindowManager::class.java)
                        ?.removeCrossWindowBlurEnabledListener(callback)
                }
            }
        }
        setRadius(win, 0)
        listener = null
        allowed = false
        requested = GlassWindowPlan()
        radius = 0
        publish(1f)
    }
}

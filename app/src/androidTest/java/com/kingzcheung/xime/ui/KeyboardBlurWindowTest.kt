package com.kingzcheung.xime.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.ui.theme.GlassWindowPlan
import com.kingzcheung.xime.ui.theme.KeyboardGlassWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 使用与输入法相同的系统主题，单独验证窗口合成和高度切换。 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class KeyboardBlurWindowTest {
    private class Stripes(context: Context) : View(context) {
        private val paint = Paint()

        override fun onDraw(canvas: Canvas) {
            for (x in 0 until width step 12) {
                paint.color = if (x % 24 == 0) Color.rgb(15, 35, 71) else Color.rgb(239, 221, 205)
                canvas.drawRect(x.toFloat(), 0f, x + 12f, height.toFloat(), paint)
            }
        }
    }

    @Test
    fun systemBlurStaysInsideMeasuredKeyboardAndReleases() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val wm = checkNotNull(context.getSystemService(WindowManager::class.java))
        assumeTrue(wm.isCrossWindowBlurEnabled)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            var alpha = 1f
            val controller = KeyboardGlassWindow { alpha = it }
            fun settle() {
                instrumentation.waitForIdleSync()
                SystemClock.sleep(260)
                instrumentation.waitForIdleSync()
            }
            fun contrast(shot: Bitmap, y: Int): Int {
                val reds = (40 until shot.width - 40).map { Color.red(shot.getPixel(it, y)) }
                return reds.max() - reds.min()
            }
            fun capture(tag: String): Bitmap {
                settle()
                scenario.onActivity { assertTrue(dialog.window!!.decorView.hasWindowFocus()) }
                val timeout = SystemClock.uptimeMillis() + 4_000
                var shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                // 窗口获得焦点后，系统可能还在淡入。仅等基准图上方的已知色条完成合成。
                while (tag == "before" && contrast(shot, shot.height / 3) < 220 &&
                    SystemClock.uptimeMillis() < timeout
                ) {
                    shot.recycle()
                    settle()
                    shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                }
                if (InstrumentationRegistry.getArguments().getString("captureKeyboard") == "true") {
                    context.openFileOutput("blur-$tag.png", 0).use {
                        shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
                return shot
            }
            scenario.onActivity { activity ->
                activity.setContentView(Stripes(activity))
                dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_InputMethod)
                val win = checkNotNull(dialog.window)
                win.setGravity(Gravity.BOTTOM)
                win.setWindowAnimations(0)
                win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                win.setDimAmount(0f)
                dialog.setContentView(View(activity))
                dialog.show()
                controller.attach(win)
                controller.configure(win)
            }
            try {
                val before = capture("before")
                val height = before.height / 3
                val inside = before.height - height / 2
                val outside = before.height / 3
                assertTrue("基准图的条纹未就绪", contrast(before, outside) >= 220)
                assertTrue("键盘区域的原始条纹应清晰", contrast(before, inside) > 170)
                scenario.onActivity {
                    controller.apply(GlassWindowPlan(height, 95, 18, 0.56f))
                }
                settle()
                val after = capture("active")
                scenario.onActivity {
                    assertEquals(height, dialog.window!!.decorView.height)
                    assertEquals(0.56f, alpha)
                }
                assertTrue("上方内容必须清晰", contrast(after, outside) > 170)
                assertTrue("键盘后方仍能看清条纹", contrast(after, inside) < 65)
                scenario.onActivity { controller.apply(GlassWindowPlan()) }
                val restored = capture("restored")
                scenario.onActivity { assertEquals(1f, alpha) }
                assertTrue(contrast(restored, inside) > 170)
            } finally {
                scenario.onActivity {
                    controller.release()
                    dialog.dismiss()
                }
            }
        }
    }
}

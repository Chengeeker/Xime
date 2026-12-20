package com.kingzcheung.xime.ui.keyboard

import android.content.ClipData
import android.os.PersistableBundle
import androidx.core.view.ContentInfoCompat
import androidx.core.view.ViewCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelEditTextAndroidTest {
    @Test fun sensitivePayloadIsRejectedBeforeTheFieldCanObserveIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val field = panelEditText(instrumentation.targetContext)
            field.setText("before")
            field.setSelection(0, field.length())
            for (source in listOf(ContentInfoCompat.SOURCE_CLIPBOARD, ContentInfoCompat.SOURCE_DRAG_AND_DROP)) {
                val clip = ClipData.newPlainText("local-only", "protected")
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                ViewCompat.performReceiveContent(field, ContentInfoCompat.Builder(clip, source).build())
                assertEquals("before", field.text.toString())
            }
            val plain = ClipData.newPlainText("local-only", "after")
            ViewCompat.performReceiveContent(
                field, ContentInfoCompat.Builder(plain, ContentInfoCompat.SOURCE_CLIPBOARD).build()
            )
            assertEquals("after", field.text.toString())
        }
    }
}

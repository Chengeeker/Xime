package com.kingzcheung.xime.clipboard

import android.content.ClipData
import android.os.PersistableBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardPrivacyAndroidTest {
    @Test fun realClipDataHonorsTheMarkerAndRetainsManualPaste() {
        val clip = ClipData.newPlainText("local-only", "local-only")
        assertEquals("local-only", clip.shareableText())
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        assertTrue(clip.description.isSensitiveForXime())
        assertNull(clip.shareableText())
        assertEquals("local-only", clip.getItemAt(0).text.toString())
    }

    @Test fun malformedMarkerDoesNotPermitCapture() {
        val clip = ClipData.newPlainText("local-only", "local-only")
        clip.description.extras = PersistableBundle().apply {
            putInt("android.content.extra.IS_SENSITIVE", 0)
        }
        assertTrue(clip.description.isSensitiveForXime())
        assertNull(clip.shareableText())
    }
}

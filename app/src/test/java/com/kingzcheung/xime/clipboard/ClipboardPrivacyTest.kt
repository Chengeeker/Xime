package com.kingzcheung.xime.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ClipboardPrivacyTest {
    private val clip = mock<ClipData>()
    private val description = mock<ClipDescription>()
    private val metadata = mock<PersistableBundle>()

    init {
        whenever(clip.description).thenReturn(description)
        whenever(clip.itemCount).thenReturn(1)
        whenever(description.extras).thenReturn(metadata)
    }

    @Suppress("DEPRECATION")
    private fun mark(value: Any?) {
        val key = "android.content.extra.IS_SENSITIVE"
        whenever(metadata.containsKey(key)).thenReturn(true)
        whenever(metadata.get(key)).thenReturn(value)
    }

    @Test fun sensitiveIsBlockedBeforeReadingPayload() {
        mark(true)
        assertTrue(description.isSensitiveForXime())
        assertNull(clip.shareableText())
        verify(clip, never()).getItemAt(any())
    }

    @Test fun malformedMetadataCannotExposePayload() {
        for (marker in listOf("false", 0, null)) {
            mark(marker)
            assertTrue(description.isSensitiveForXime())
            assertNull(clip.shareableText())
        }
        whenever(description.extras).thenThrow(IllegalStateException())
        assertTrue(description.isSensitiveForXime())
        assertNull(clip.shareableText())
        verify(clip, never()).getItemAt(any())
    }

    @Test fun absentOrExplicitlyFalseMarkerPreservesNormalClipboard() {
        val item = mock<ClipData.Item>()
        whenever(clip.getItemAt(0)).thenReturn(item)
        whenever(item.text).thenReturn("local-only")
        assertFalse(description.isSensitiveForXime())
        assertEquals("local-only", clip.shareableText())
        mark(false)
        assertEquals("local-only", clip.shareableText())
        whenever(description.extras).thenReturn(null)
        assertEquals("local-only", clip.shareableText())
    }

    @Test fun emptyClipboardContainsNoText() {
        whenever(clip.itemCount).thenReturn(0)
        assertNull(clip.shareableText())
        assertNull(null.shareableText())
        verify(clip, never()).getItemAt(any())
    }
}

package com.kingzcheung.xime.password

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultNavigationTest {
    @Test
    fun barRetainsReviewDimensionsAndFitsNarrowWindows() {
        assertEquals(240f, vaultBarWidth(400.dp, 33.dp).value, .01f)
        assertEquals(440f * 2f / 3f, vaultBarWidth(1080.dp, 33.dp).value, .01f)
        for (width in listOf(144, 152, 200, 256, 320, 412, 800)) {
            for (label in listOf(33, 45, 66, 78)) {
                val actual = vaultBarWidth(width.dp, label.dp).value
                assertTrue(actual <= width)
                assertTrue(actual >= 144f)
            }
        }
    }

    @Test
    fun singleTapCanReselectButHoldAndDragDoNotRepeatSelection() {
        assertEquals(1, vaultReleaseTarget(1, 1, 0f, false, false, false, false))
        assertNull(vaultReleaseTarget(1, 1, 0f, true, true, false, false))
        assertNull(vaultReleaseTarget(1, 1, 0f, false, true, true, false))
        assertNull(vaultReleaseTarget(1, 0, 0f, false, false, true, false))
        assertNull(vaultReleaseTarget(1, 0, 0f, true, true, true, true))
    }

    @Test
    fun fastSwipesMoveOneSlotAndSlowDragsCanCrossTwo() {
        assertEquals(1, vaultReleaseTarget(0, 2, 1000f, false, true, true, false))
        assertEquals(1, vaultReleaseTarget(2, 0, -1000f, false, true, true, false))
        assertEquals(2, vaultReleaseTarget(0, 2, 999f, true, true, true, false))
        assertEquals(0, vaultReleaseTarget(2, 0, -999f, true, true, true, false))
        assertNull(vaultReleaseTarget(2, 2, 1400f, false, true, true, false))
    }
}

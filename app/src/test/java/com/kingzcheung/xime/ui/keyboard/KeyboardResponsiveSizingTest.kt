package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardResponsiveSizingTest {
    private val tolerance = 0.0001f

    @Test
    fun shortTabletHintsClearLettersAndBackspace() {
        val hint = 9f * TABLET_HINT_EXTRA_SCALE
        for (main in listOf(22f, 20f)) {
            val shift = shortKeyHintShift(height = 44f, main = main, hint = hint, top = 5f)
            val room = (44f - main) / 2f
            assertTrue(room + shift >= 1f + hint * 1.25f)
            assertTrue(room - shift >= 1f)
        }
    }

    @Test
    fun hintShiftRespectsAvailableSpaceAndPreservesTallKeys() {
        assertEquals(0f, shortKeyHintShift(58f, 23f, 9.5f), tolerance)
        assertEquals(0f, shortKeyHintShift(80f, 28f, 16f, top = 5f), tolerance)
        assertEquals(0f, shortKeyHintShift(24f, 26f, 10f), tolerance)
        assertEquals(0f, shortKeyHintShift(Float.NaN, 20f, 8f), tolerance)
        assertTrue(shortKeyHintShift(30f, 14f, 7f) in 1f..6f)
        assertTrue(shortKeyHintShift(36f, 30f, 15f) in 0f..2f)
    }

    @Test
    fun phoneSizedKeyKeepsOriginalSizing() {
        assertEquals(1f, adaptiveKeyContentScale(keyHeightDp = 56f), tolerance)
        assertEquals(1f, adaptiveHintScale(contentScale = 1f), tolerance)
        assertEquals(14f, adaptiveHintOffsetDp(contentScale = 1f), tolerance)
    }

    @Test
    fun largerKeyScalesLabelsAndHintsWithinLimits() {
        assertEquals(1.25f, adaptiveKeyContentScale(keyHeightDp = 70f), tolerance)
        assertEquals(1.7f, adaptiveHintScale(contentScale = 1.5f), tolerance)
        assertEquals(1.5f, adaptiveBubbleScale(contentScale = 1.5f), tolerance)
        assertEquals(24f, adaptiveHintOffsetDp(contentScale = 1.5f), tolerance)
    }

    @Test
    fun smallerKeysAreNotShrunkAndLargeKeysAreClamped() {
        assertEquals(1f, adaptiveKeyContentScale(keyHeightDp = 20f), tolerance)
        assertEquals(1.5f, adaptiveKeyContentScale(keyHeightDp = 120f), tolerance)
    }
}

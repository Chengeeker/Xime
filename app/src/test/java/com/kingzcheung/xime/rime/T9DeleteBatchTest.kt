package com.kingzcheung.xime.rime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class T9DeleteBatchTest {
    @Test
    fun oldCompletionCannotConsumeNewEditorRepeats() {
        val batch = T9DeleteBatch()
        assertTrue(batch.start(1))
        assertFalse(batch.start(1))
        assertTrue(batch.start(2))
        assertFalse(batch.start(2))
        assertFalse(batch.takeNext(1))
        assertTrue(batch.takeNext(2))
        assertFalse(batch.takeNext(1))
        assertFalse(batch.takeNext(2))
        assertTrue(batch.start(2))
    }

    @Test
    fun abandonedJobDoesNotBlockFirstDeleteOrCarryRepeatsIntoNextEditor() {
        val batch = T9DeleteBatch()
        assertTrue(batch.start(10))
        repeat(15) { assertFalse(batch.start(10)) }
        assertTrue(batch.start(11))
        assertFalse(batch.takeNext(11))
        assertFalse(batch.takeNext(10))
        assertTrue(batch.start(11))
    }
}

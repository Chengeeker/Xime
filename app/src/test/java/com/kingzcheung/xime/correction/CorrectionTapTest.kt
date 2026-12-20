package com.kingzcheung.xime.correction

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionTapTest {
    private val full = "rime_frost"

    @Test
    fun rapidInputKeepsOnePositionPerQueuedKey() {
        for (code in listOf("juntian", "xuexu", "zhonghuo", "iiiii")) {
            val jobs = mutableListOf<() -> Unit>()
            val consumed = mutableListOf<CorrectionTap>()
            code.forEachIndexed { i, letter ->
                val capture = CorrectionTap(letter, 0.01f * i, -0.02f * i, full, 1L)
                CorrectionTap.dispatch(capture) {
                    val owner = checkNotNull(CorrectionTap.claim(letter.uppercase()))
                    assertNull(CorrectionTap.claim(letter.toString()))
                    jobs.add {
                        consumed.add(owner)
                        assertEquals(code.take(i + 1), consumed.joinToString("") { it.letter.toString() })
                        assertSame(capture, owner)
                    }
                }
            }
            assertTrue(consumed.isEmpty())
            jobs.forEach { it() }
            assertEquals(code.length, consumed.size)
        }
    }

    @Test
    fun cancellationMismatchAndOtherThreadsCannotReuseATap() {
        val tap = CorrectionTap('i', 0.4f, 0f, full, 1L)
        CorrectionTap.dispatch(tap) {
            val other = FutureTask<CorrectionTap?> { CorrectionTap.claim("i") }
            Thread(other).start()
            assertNull(other.get(2, TimeUnit.SECONDS))
            assertNull(CorrectionTap.claim("u"))
            assertNull(CorrectionTap.claim("i"))
        }
        assertTrue(runCatching { CorrectionTap.dispatch(tap) { error("cancel") } }.isFailure)
        assertNull(CorrectionTap.claim("i"))
    }

    @Test
    fun nonLetterOrUnconsumedCustomActionCannotLendCoordinatesToNextClick() {
        val previous = CorrectionTap('u', 0.49f, 0f, full, 2L)
        CorrectionTap.dispatch(previous) { /* 自定义按键直接上屏，未进入 Rime */ }
        assertNull(CorrectionTap.claim("u"))
        for (action in listOf("", "delete", "space", "u'", "1", "。")) {
            CorrectionTap.dispatch(previous) {
                assertNull(CorrectionTap.claim(action))
                assertNull(CorrectionTap.claim("u"))
            }
        }
        val next = CorrectionTap('u', -0.17f, -0.1f, full, 2L)
        CorrectionTap.dispatch(next) { assertSame(next, CorrectionTap.claim("u")) }
    }

    @Test
    fun editorChangeRejectsOldQueueAndPreservesFreshRepeatedLetters() {
        val queued = mutableListOf<CorrectionTap>()
        for (epoch in listOf(5L, 5L, 6L, 6L)) {
            val tap = CorrectionTap('i', queued.size / 10f, 0f, full, epoch)
            CorrectionTap.dispatch(tap) { queued.add(checkNotNull(CorrectionTap.claim("i"))) }
        }
        assertEquals(2, queued.count { it.accepts(full, 6L, true) })
        assertEquals(queued.takeLast(2), queued.filter { it.accepts(full, 6L, true) })
        assertTrue(queued.none { it.accepts(full, 6L, false) })
        assertTrue(queued.none { it.accepts(full, 7L, true) })
    }

    @Test
    fun queuedTapCannotCrossSchemaEditorOrDisabledPeriod() {
        val tap = CorrectionTap('u', 0.49f, 0f, full, 2L)
        assertTrue(tap.accepts(full, 2L, true))
        assertFalse(tap.accepts(full, 2L, false))
        assertFalse(tap.accepts(full, 3L, true))
        assertFalse(tap.accepts("wubi86", 2L, true))
        assertFalse(CorrectionTap('!', 0f, 0f, full, 2L).accepts(full, 2L, true))
        val wubi = CorrectionTap('u', 0.49f, 0f, "wubi86", 2L)
        assertTrue(wubi.accepts("wubi86", 2L, true))
        for (schema in listOf("rime_frost_double_pinyin_flypy", "rime_frost_mixed_flypy")) {
            val blocked = CorrectionTap('u', 0.49f, 0f, schema, 2L)
            assertFalse(blocked.accepts(schema, 2L, true))
        }
    }

    @Test
    fun privateInputDispatchesClickOnceWithoutReadingSchemaOrClaimingGeometry() {
        val oldPermission = KeyTapLogger.editorAllowsCapture
        val oldProvider = KeyTapLogger.schemaProvider
        var queries = 0
        var clicks = 0
        try {
            KeyTapLogger.changeEditor(false)
            KeyTapLogger.schemaProvider = { queries++; full }
            KeyTapLogger.dispatchTap("a", 4f, 2f, androidx.compose.ui.geometry.Rect.Zero, 1f) {
                clicks++
                assertNull(CorrectionTap.claim("a"))
            }
            assertEquals(1, clicks)
            assertEquals(0, queries)
        } finally {
            KeyTapLogger.schemaProvider = oldProvider
            KeyTapLogger.changeEditor(oldPermission)
        }
    }

    @Test
    fun nestedDispatchRestoresOuterTapOnlyForItsCallback() {
        val outer = CorrectionTap('a', 0.2f, 0f, full, 3L)
        val inner = CorrectionTap('a', -0.2f, 0f, full, 3L)
        CorrectionTap.dispatch(outer) {
            CorrectionTap.dispatch(inner) { assertSame(inner, CorrectionTap.claim("a")) }
            assertSame(outer, CorrectionTap.claim("a"))
        }
        assertNull(CorrectionTap.claim("a"))
    }
}

package com.kingzcheung.xime.correction

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采集日志的隐私约束测试。
 *
 * v3 起日志只允许可打印 ASCII：上屏文字、候选文字、preedit 与上屏增量都不落盘，
 * 从结构上避免“文案承诺不含输入内容、实际却记录汉字”的回归。
 */
class KeyTapLoggerTest {

    @Test
    fun `上屏事件只记录长度与粘贴标记`() {
        val payload = KeyTapLogger.commitPayload(textLength = 2, isPaste = false)
        assertEquals(setOf("n", "p"), payload.keys)

        val json = KeyTapLogger.buildEventJson(
            event = "commit",
            seq = 1,
            time = 123,
            schema = "pinyin_simp",
            payload = payload,
        )
        assertTrue(json.all { it.code in 0x20..0x7e })
        assertTrue(json.contains("\"n\":2"))
        assertFalse(json.contains("你好"))
    }

    @Test
    fun `组合事件不记录候选文字且只保留纠错标记`() {
        val payload = KeyTapLogger.compositionPayload(
            input = "ni'hao",
            committedLength = 2,
            ascii = false,
            candidateCorrections = listOf(false, true),
        )
        assertEquals(setOf("in", "cl", "a", "c"), payload.keys)
        val candidates = payload.getValue("c").jsonArray
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.all { it.jsonObject.keys == setOf("i", "corr") })

        val json = KeyTapLogger.buildEventJson(
            event = "cmp",
            seq = 2,
            time = 456,
            schema = "pinyin_simp",
            payload = payload,
        )
        assertTrue(json.all { it.code in 0x20..0x7e })
        assertTrue(json.contains("\"i\":1"))
        assertTrue(json.contains("\"corr\":true"))
        assertFalse(json.contains("\"t\":\""))
    }

    @Test
    fun `非 ASCII 的输入与方案名会被过滤`() {
        val payload = KeyTapLogger.compositionPayload(
            input = "你hao",
            committedLength = 0,
            ascii = false,
            candidateCorrections = emptyList(),
        )
        val json = KeyTapLogger.buildEventJson(
            event = "cmp",
            seq = 3,
            time = 789,
            schema = "拼音",
            payload = payload,
        )
        assertTrue(json.all { it.code in 0x20..0x7e })
        assertTrue(json.contains("\"in\":\"hao\""))
        assertTrue(json.contains("\"s\":\"\""))
    }

    @Test
    fun 重复落在同一个键上只统计保留的样本() {
        val windows = Array(26) { java.util.ArrayDeque<Float>() }
        repeat(10_000) {
            windows[0].addLast(0.4f)
            if (windows[0].size > 256) windows[0].removeFirst()
        }
        windows[1].addLast(-0.2f)
        assertEquals(257, CorrectionPriors.retainedTapCount(windows))
    }

    @Test
    fun 采样已开启时私密输入从首次触摸就跳过所有事件() {
        val oldEnabled = KeyTapLogger.enabled
        val oldPermission = KeyTapLogger.editorAllowsCapture
        val oldProvider = KeyTapLogger.schemaProvider
        val fileField = KeyTapLogger::class.java.getDeclaredField("logFile").apply { isAccessible = true }
        val oldFile = fileField.get(KeyTapLogger)
        var sent = 0
        try {
            KeyTapLogger.enabled = true
            KeyTapLogger.schemaProvider = { sent++; "test" }
            // 只需非空句柄。拒绝时不得调用 schemaProvider，更不应向执行器提交任务。
            fileField.set(KeyTapLogger, java.io.File("."))
            KeyTapLogger.changeEditor(false)
            KeyTapLogger.recordTap("a", 0f, 0f, androidx.compose.ui.geometry.Rect.Zero, 1f)
            KeyTapLogger.recordComposition("a", 1, true, emptyList())
            KeyTapLogger.recordDelete("a", "b")
            KeyTapLogger.recordCommit("a", false)
            assertEquals(0, sent)
            assertFalse(KeyTapLogger.editorAllowsCapture)
            KeyTapLogger.changeEditor(true)
            assertTrue(KeyTapLogger.editorAllowsCapture)
        } finally {
            KeyTapLogger.enabled = oldEnabled
            KeyTapLogger.schemaProvider = oldProvider
            fileField.set(KeyTapLogger, oldFile)
            KeyTapLogger.changeEditor(oldPermission)
        }
    }
}

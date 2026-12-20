package com.kingzcheung.xime.rime

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.correction.CorrectionNative
import com.kingzcheung.xime.correction.CorrectionPriors
import com.kingzcheung.xime.settings.SettingsPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

private data class CorrectionCase(val raw: String, val index: Int, val dx: Float, val word: String)
private const val PHONE_PAGE = 20

/** 只在字典包测试的隔离目录中运行。直接送 JNI，不保存校准样本或修改应用偏好。 */
internal fun verifyFrostCorrection(engine: RimeEngine, testUserDir: File) {
    val full = "rime_frost"
    val flypy = listOf("rime_frost_double_pinyin_flypy", "rime_frost_mixed_flypy")
    assertEquals(PHONE_PAGE, SettingsPreferences.DEFAULT_PAGE_SIZE)
    assertEquals("xime_correction_fixture", engine.getSchemaString(full, "translator/user_dict"))
    assertEquals(PHONE_PAGE.toString(), engine.getSchemaString(full, "menu/page_size"))
    assertEquals("true", engine.getSchemaString(full, "correction/enable"))
    assertEquals("0", engine.getSchemaString(full, "correction/dead_end_len"))
    assertTrue("未注册 correction 模块", RimeEngine.isModuleRegistered("correction"))
    val manual = File(testUserDir, "handwritten").apply { mkdirs() }
    for (id in flypy + full) {
        assertEquals(id, id == full, CorrectionPriors.isCorrectionSchema(id))
        val count = engine.getSchemaTranslators(id).count { it.substringBefore('@') == "correction_translator" }
        assertEquals(id, if (id == full) 1 else 0, count)
        File(manual, "$id.schema.yaml").writeText("translator:\n  dictionary: rime_frost\n")
        val custom = File(manual, "$id.custom.yaml")
        val original = """patch:
  "engine/translators": [script_translator, lua_translator@my_tool]
  "correction/enable": false
  # correction_translator comes from my own overlay
"""
        custom.writeText(original)
        assertFalse(CorrectionNative.ensureSchemaPatch(id, manual.absolutePath))
        assertEquals("不得改写 $id 的手写翻译器", original, custom.readText())
    }

    val cases = listOf(
        CorrectionCase("juntian", 1, 0.49f, "今天"),
        CorrectionCase("tixia", 0, 0.49f, "一下"),
        CorrectionCase("xuexu", 4, 0.49f, "学习"),
        CorrectionCase("zhonghuo", 5, -0.49f, "中国"),
        CorrectionCase("nigao", 2, 0.49f, "你好"),
        CorrectionCase("xiexue", 4, 0.49f, "谢谢"),
        CorrectionCase("bihao", 0, 0.49f, "你好"),
    )
    fun RimeCandidate.isCorrection() = comment == "纠错"
    fun useSchema(id: String) {
        engine.clearComposition()
        if (engine.getCurrentSchema() != id) assertTrue(engine.switchSchema(id))
        assertEquals(id, engine.getCurrentSchema())
        listOf("ascii_mode", "traditionalization", "emoji", "chinese_english").forEach {
            engine.setOption(it, false)
        }
    }
    fun input(key: Int, raw: String): RimeProcessResult {
        val result = engine.processKeyAndGetResult(key, 0)
        assertTrue("未处理按键 $raw", result.processed)
        assertFalse(result.isAsciiMode)
        assertEquals(raw, result.inputText)
        assertEquals("", result.committedText)
        assertFalse("$raw 不应翻页", result.hasPrevPage)
        assertTrue("$raw 超出手机首屏", result.candidates.size <= PHONE_PAGE)
        return result
    }
    fun type(c: CorrectionCase, enabled: Boolean, dx: Float?): List<RimeCandidate> {
        engine.clearComposition()
        CorrectionNative.clearTaps()
        CorrectionNative.setEnabled(enabled)
        val isFull = engine.getCurrentSchema() == full
        var page = emptyList<RimeCandidate>()
        for (i in c.raw.indices) {
            val prefix = c.raw.take(i + 1)
            if (dx != null) {
                val x = FloatArray(prefix.length) { if (it == c.index) dx else 0f }
                CorrectionNative.setTaps(prefix.toByteArray(), x, FloatArray(prefix.length))
            }
            val result = input(c.raw[i].code, prefix)
            if (!enabled || dx == null || dx == 0f || !isFull) {
                assertFalse("$prefix 出现意外纠错", result.candidates.any { it.isCorrection() })
            }
            page = result.candidates.toList()
        }
        return page
    }

    val restoreEnabled = CorrectionPriors.enabled
    try {
        useSchema(full)
        CorrectionNative.setEnabled(false)
        CorrectionNative.clearTaps()
        val first = input('s'.code, "s")
        assertEquals("活跃会话的真实候选页长必须为 20", PHONE_PAGE, first.candidates.size)
        assertTrue("测试码应有后续候选", first.hasNextPage)
        val hits = linkedMapOf<CorrectionCase, Int>()
        for (c in cases) {
            val normal = type(c, false, c.dx)
            assertTrue("${c.raw} 缺少正常候选", normal.isNotEmpty())
            assertFalse(normal.any { it.isCorrection() })
            assertFalse(type(c, true, null).any { it.isCorrection() })
            assertFalse(type(c, true, 0f).any { it.isCorrection() })
            assertFalse(type(c, true, -c.dx).any { it.text == c.word && it.isCorrection() })
            val page = type(c, true, c.dx)
            assertEquals("纠错不能挤占 ${c.raw} 的正常首选", normal.first().text, page.firstOrNull()?.text)
            val index = page.indexOfFirst { it.text == c.word && it.isCorrection() }
            if (index < 0) continue
            assertTrue("纠错词排位明显后退", index in 1..3)
            assertEquals(1, page.count { it.text == c.word })
            // 当前候选栏走页内索引，不能用翻页后的全量结果代替首页。
            assertEquals(page[index], engine.getCandidatesWithComments().getOrNull(index))
            assertTrue(engine.selectCandidate(index))
            assertEquals(c.word, engine.commit())
            assertEquals("", engine.commit())
            assertEquals("", engine.getInput())
            hits[c] = index + 1
        }
        // 仅输出预定义合成用例的代号和页内位置，不输出候选内容。
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("frostCorrection", cases.mapIndexed { i, c -> "case${i + 1}=${hits[c] ?: 0}" }.joinToString())
        })
        assertEquals("纠错目标应全部进入首页", cases.toSet(), hits.keys)
        val matched = hits.keys.first()
        assertTrue(type(matched, true, matched.dx).any { it.text == matched.word && it.isCorrection() })
        CorrectionNative.clearTaps()
        val backspace = input(0xff08, matched.raw.dropLast(1))
        assertFalse(backspace.candidates.any { it.isCorrection() })
        val again = input(matched.raw.last().code, matched.raw)
        assertFalse("回删后不能沿用旧触点", again.candidates.any { it.isCorrection() })
        val disabled = type(matched, false, matched.dx)
        assertTrue(disabled.isNotEmpty())
        assertFalse("关闭后仍有纠错", disabled.any { it.isCorrection() })
        assertTrue("重新启用后未能再次命中", type(matched, true, matched.dx).any {
            it.text == matched.word && it.isCorrection()
        })

        val userCase = cases.single { it.raw == "nigao" }
        val fixture = "xime_correction_fixture"
        val personal = "旎皓"
        val longer = "旎皓吗"
        assertEquals(full, engine.getCurrentSchema())
        assertEquals(fixture, engine.getSchemaString(full, "translator/user_dict"))
        assertFalse(type(userCase, true, userCase.dx).any { it.text == personal && it.isCorrection() })
        engine.clearComposition()
        CorrectionNative.clearTaps()
        val seed = File(testUserDir, "correction-user.tsv").apply {
            writeText("$personal\tni hao\t10000\n你好\tni hao\t100\n$longer\tni hao ma\t20000\n")
        }
        // importUserDict 会重建会话，必须重选方案并恢复选项。
        assertEquals(3, engine.importUserDict(fixture, seed.absolutePath))
        assertTrue(engine.ensureSession())
        useSchema(full)
        val baseline = type(userCase, false, userCase.dx)
        val corrected = type(userCase, true, userCase.dx)
        assertTrue(baseline.isNotEmpty())
        assertEquals("用户词纠错不能抢正常首选", baseline.first().text, corrected.firstOrNull()?.text)
        val userIndex = corrected.indexOfFirst { it.isCorrection() && it.text == personal }
        assertTrue("未按 ni hao 命中双音节用户词", userIndex in 1..3)
        assertEquals(1, corrected.count { it.text == personal })
        assertEquals("静态同词必须去重", 1, corrected.count { it.text == "你好" })
        assertFalse("不得预测 ni hao ma", corrected.any { it.isCorrection() && it.text == longer })
        assertTrue(engine.selectCandidate(userIndex))
        assertEquals(personal, engine.commit())
        assertEquals("", engine.commit())

        // 用合成偏移强制验证 b→n 的邻键查询，避免因未触发纠错而假通过。
        val shortCase = CorrectionCase("bi", 0, 1.0f, "你")
        type(shortCase, true, shortCase.dx)
        // bi 有数百个同码字，短码只检查完整匹配边界，不要求纠错排在普通单字之前。
        val short = engine.getAllCandidates(2048)
        assertTrue("单音节对照未命中", short.any { it.isCorrection() && it.text == shortCase.word })
        assertFalse("ni 不应返回 ni hao 或 ni hao ma", short.any {
            it.isCorrection() && (it.text == personal || it.text == longer || it.text == "你好")
        })

        for (id in flypy) {
            useSchema(id)
            assertFalse(type(matched, true, matched.dx).any { it.isCorrection() })
        }
    } finally {
        CorrectionNative.clearTaps()
        CorrectionNative.setEnabled(restoreEnabled)
        engine.clearComposition()
    }
}

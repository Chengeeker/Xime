package com.kingzcheung.xime.rime

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.settings.DictionaryPackFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RimeDictionaryPackCompatibilityTest {
    @Test
    fun frostDictionaryPacksCompileAndQueryInAllThreeSchemas() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rimeDir = File(context.filesDir, "rime")
        val engine = RimeEngine.getInstance()
        awaitIdleEngine(engine, context)
        assertTrue("当前没有未提交输入可被测试切换丢弃", engine.getInput().isEmpty())

        val testUserDir = File(context.cacheDir, "rime-pack-compatibility")
        testUserDir.deleteRecursively()
        check(testUserDir.mkdirs())
        copyFrostBuildCache(File(rimeDir, "build"), File(testUserDir, "build"))
        val tables = "rime_frost_data/en_dicts"
        listOf("cn_en", "cn_en_flypy", "cn_en_radical").forEach { name ->
            File(rimeDir, "$tables/$name.txt").copyTo(File(testUserDir, "$tables/$name.txt"))
        }
        File(testUserDir, "default.custom.yaml").writeText(
            """patch:
  schema_list:
    - schema: rime_frost
    - schema: rime_frost_double_pinyin_flypy
    - schema: rime_frost_mixed_flypy
""",
            Charsets.UTF_8,
        )
        val preview = InstrumentationRegistry.getInstrumentation().context.assets.open("genshin.zip").use {
            DictionaryPackFormat.parse(it.readBytes(), "genshin.zip")
        }
        assertTrue("测试夹具词库解析失败", preview.canInstall)
        val packs = listOf(preview.dictName, "xime_genshin_pack_b")
        val schemaIds = listOf(
            "rime_frost",
            "rime_frost_double_pinyin_flypy",
            "rime_frost_mixed_flypy",
        )
        schemaIds.forEach { schemaId ->
            // 首轮全拼保留内置造句和正常排序。只在测试目录设置页长，避免进程级覆盖。
            File(testUserDir, "build/$schemaId.schema.yaml").delete()
            val patch = if (schemaId == "rime_frost") {
                """patch:
  "menu/page_size": 20
  "translator/user_dict": xime_correction_fixture
"""
            } else {
                """patch:
  "translator/packs/+":
    - ${packs[0]}
    - ${packs[1]}
  "translator/enable_sentence": false
  "translator/enable_user_dict": false
"""
            }
            File(testUserDir, "$schemaId.custom.yaml").writeText(patch, Charsets.UTF_8)
        }
        File(testUserDir, "${packs[0]}.dict.yaml").writeText(preview.source().trimEnd() + "\n芙宁娜\tfu ning na\t1000\n")
        writePack(testUserDir, packs[1], "珐露珊邀约任务", "fa lu shan yao yue ren wu")

        var swappedToTestData = false
        try {
            engine.destroy()
            swappedToTestData = true
            engine.initialize(testUserDir.absolutePath, rimeDir.absolutePath)

            val deployed = engine.deploy(fullCheck = true)
            assertTrue("librime 未能编译 Frost 字典扩展包", deployed)
            packs.forEach { pack ->
                val table = File(testUserDir, "build/$pack.table.bin")
                assertTrue("librime 未生成 $pack.table.bin", table.isFile && table.length() > 0)
            }
            assertTrue("Rime session 未能载入三个 Frost 方案", engine.ensureSession())
            val available = engine.getAvailableSchemas().toSet()
            assertTrue("部署后未找到所有白霜方案", available.containsAll(schemaIds))
            assertTrue("缺失方案不应出现在可用列表", "xime_missing_pack_test" !in available)

            verifyFrostCorrection(engine, testUserDir)

            val queries = mapOf(
                "rime_frost" to listOf(
                    Triple("bzhan", "B站", false),
                    Triple("upan", "U盘", false),
                    Triple("vzhan", "V站", false),
                    Triple("chengehudongtianmoben", "尘歌壶洞天摹本", true),
                    Triple("falushanyaoyuerenwu", "珐露珊邀约任务", false),
                    Triple("funingna", "芙宁娜", true),
                ),
                "rime_frost_double_pinyin_flypy" to listOf(
                    Triple("bvj", "B站", false),
                    Triple("qqybyt", "QQ音乐", false),
                    Triple("ifgehudstmmobf", "尘歌壶洞天摹本", true),
                    Triple("faluujycytrfwu", "珐露珊邀约任务", false),
                    Triple("funkna", "芙宁娜", true),
                ),
                "rime_frost_mixed_flypy" to listOf(
                    Triple("bzhan", "B站", false),
                    Triple("bvj", "B站", false),
                    Triple("qqyinyue", "QQ音乐", false),
                    Triple("qqybyt", "QQ音乐", false),
                    Triple("ifgehudongtmmoben", "尘歌壶洞天摹本", true),
                    Triple("faluujyaoytrfwu", "珐露珊邀约任务", false),
                    Triple("chengehudongtianmoben", "尘歌壶洞天摹本", true),
                    Triple("ifgehudstmmobf", "尘歌壶洞天摹本", true),
                    Triple("falushanyaoyuerenwu", "珐露珊邀约任务", false),
                    Triple("faluujycytrfwu", "珐露珊邀约任务", false),
                    Triple("funingna", "芙宁娜", true),
                    Triple("funkna", "芙宁娜", true),
                ),
            )
            for (enabled in listOf(true, false, true)) {
                (if (enabled) packs else packs.takeLast(1)).forEach { pack ->
                    listOf("table.bin", "reverse.bin").forEach { suffix -> File(testUserDir, "build/$pack.$suffix").delete() }
                }
                schemaIds.forEach { id ->
                    File(testUserDir, "$id.custom.yaml").writeText("patch:\n  \"translator/packs/+\":\n" +
                        (if (enabled) "    - ${packs[0]}\n" else "") + "    - ${packs[1]}\n" +
                        "  \"translator/enable_sentence\": false\n  \"translator/enable_user_dict\": false\n")
                    File(testUserDir, "build/$id.schema.yaml").delete()
                }
                assertTrue("重新部署扩展包失败", engine.deploy(fullCheck = true))
                assertTrue("重新部署后无法建立会话", engine.ensureSession())
                queries.forEach { (schemaId, entries) ->
                    assertTrue("不能切换到 $schemaId", engine.switchSchema(schemaId))
                    entries.forEach { (input, expected, managed) ->
                        engine.clearComposition()
                        assertTrue("$schemaId 无法输入 $input", engine.setInput(input))
                        assertTrue(
                            "$schemaId 输入 $input 候选状态不符：$expected；候选=${engine.getCandidates().toList()}",
                            engine.getCandidates().contains(expected) == (enabled || !managed),
                        )
                    }
                }
            }
            verifyMixedComposition(engine)
            verifyPrivateLearning(engine, testUserDir)
        } finally {
            engine.setPrivateInput(false)
            engine.clearComposition()
            if (swappedToTestData) {
                engine.destroy()
                engine.initialize(rimeDir.absolutePath, rimeDir.absolutePath)
                assertTrue("测试结束后未能恢复应用 Rime 数据目录", RimeConfigHelper.ensureDeployment(context))
            }
            testUserDir.deleteRecursively()
        }
    }

    private fun verifyPrivateLearning(engine: RimeEngine, userDir: File) {
        val schema = "rime_frost_mixed_flypy"
        val patch = File(userDir, "$schema.custom.yaml")
        val original = patch.readText()
        val disabled = "\"translator/enable_user_dict\": false"
        check(disabled in original)
        val dict = "xime_private_fixture"
        patch.writeText(original.replace(disabled,
            "\"translator/enable_user_dict\": true\n  \"translator/user_dict\": $dict"))
        File(userDir, "build/$schema.schema.yaml").delete()
        assertTrue(engine.deploy(fullCheck = true))
        assertTrue(engine.ensureSession())

        fun choose(code: String, target: String) {
            engine.clearComposition()
            if (engine.getCurrentSchema() != schema) assertTrue(engine.switchSchema(schema))
            listOf("ascii_mode", "traditionalization", "emoji", "chinese_english").forEach {
                engine.setOption(it, false)
            }
            assertTrue(engine.setInput(code))
            val index = engine.getAllCandidates(maxCount = 200).indexOfFirst { it.text == target }
            assertTrue("$code 缺少 $target", index >= 0)
            assertTrue(engine.selectCandidateByGlobalIndex(index))
            assertEquals(target, engine.commit())
            assertTrue(engine.getInput().isEmpty())
        }
        fun words() = engine.readUserDictText(dict).lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }.sorted().toList()

        engine.setPrivateInput(false)
        choose("nihao", "你好")
        val before = words()
        assertTrue("普通输入未写入测试词库", before.any { "你好" in it })
        engine.setPrivateInput(true)
        choose("vsgo", "中国")
        choose("nihc", "你好")
        assertEquals("私密输入不应添加新词或修改旧词频", before, words())
        engine.setPrivateInput(false)
        choose("vsgo", "中国")
        val after = words()
        assertTrue("恢复普通输入后应保留旧词且能学习新词",
            after.any { "你好" in it } && after.any { "中国" in it })
    }

    // 两个扩展包均已恢复，当前使用缓存目录内的隔离会话，关闭了用户词典和造句。
    private fun verifyMixedComposition(engine: RimeEngine) {
        val schema = "rime_frost_mixed_flypy"
        engine.clearComposition()
        if (engine.getCurrentSchema() != schema) assertTrue("无法载入混拼方案", engine.switchSchema(schema))
        listOf("ascii_mode", "traditionalization", "emoji", "chinese_english").forEach {
            engine.setOption(it, false)
        }

        fun press(key: Int, raw: String) {
            val result = engine.processKeyAndGetResult(key, 0)
            assertTrue("未处理按键 $key，期望原码 $raw", result.processed)
            assertTrue("$raw 发生提前提交", result.committedText.isEmpty())
            assertEquals("未提交组合原码不符", raw, result.inputText)
        }

        fun candidates(code: String, target: String): Int {
            val texts = engine.getAllCandidates(maxCount = 200).map { it.text }
            assertEquals("$code 候选重复", texts.size, texts.toSet().size)
            if (code == "veng") {
                assertTrue("不应把小鹤声母与全拼韵母拼成单音节 zheng", "正" !in texts)
            }
            val index = texts.indexOf(target)
            assertTrue("$code 缺少候选 $target", index >= 0)
            return index
        }

        val cases = listOf(
            "nihao" to "你好", "nihc" to "你好",
            "zhongguo" to "中国", "vsgo" to "中国",
            "zhonggo" to "中国", "vsguo" to "中国",
            "zhong'go" to "中国", "vs'guo" to "中国",
            "ulpin" to "双拼", "shuangpb" to "双拼",
            "veng" to "这能", "chuj" to "苍山",
            "zheng" to "正", "vg" to "正",
            "uuan" to "书案", "uuan" to "熟谙",
            "chengehudstianmobf" to "尘歌壶洞天摹本",
            "falushanycyuerenwu" to "珐露珊邀约任务",
        )
        for ((code, target) in cases) {
            code.forEachIndexed { i, ch -> press(ch.code, code.take(i + 1)) }
            candidates(code, target)
            press(0xff08, code.dropLast(1))
            press(code.last().code, code)
            assertEquals(schema, engine.getCurrentSchema())
            val index = candidates(code, target)
            assertTrue("$code 无法选中 $target", engine.selectCandidateByGlobalIndex(index))
            assertEquals("$code 提交结果不符", target, engine.commit())
            assertTrue("$code 提交后仍有残留", engine.getInput().isEmpty())
        }
    }

    private fun awaitIdleEngine(engine: RimeEngine, context: android.content.Context) {
        val deadline = SystemClock.elapsedRealtime() + 300_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (RimeEngine.isInitialized() && !engine.isEngineBusy()) {
                assertTrue("白霜基础词库部署失败", RimeConfigHelper.ensureDeployment(context))
                return
            }
            SystemClock.sleep(200L)
        }
        assertTrue("Xime 的 Rime 初始化/部署未在 5 分钟内结束", false)
    }

    private fun writePack(userDir: File, name: String, word: String, code: String) {
        val header = """---
name: $name
version: "1.0"
sort: by_weight
use_preset_vocabulary: false
...
"""
        val row = listOf(word, code, "1000").joinToString("\t")
        File(userDir, "$name.dict.yaml").writeText(header + row + "\n", Charsets.UTF_8)
    }

    private fun copyFrostBuildCache(source: File, target: File) {
        if (!source.isDirectory) return
        source.walkTopDown()
            .filter { file ->
                file.isFile && (
                    file.name == "last_build_time" ||
                        (file.name.startsWith("rime_frost") &&
                            (file.name.endsWith(".table.bin") ||
                                file.name.endsWith(".prism.bin") ||
                                file.name.endsWith(".schema.yaml")))
                    )
            }
            .forEach { file ->
                val destination = File(target, file.relativeTo(source).path)
                destination.parentFile?.mkdirs()
                file.copyTo(destination, overwrite = true)
            }
    }
}

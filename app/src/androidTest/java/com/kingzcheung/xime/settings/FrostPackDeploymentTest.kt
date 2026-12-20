package com.kingzcheung.xime.settings

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.NetworkType
import androidx.work.WorkManager
import com.kingzcheung.xime.dictionary.ImportedDictManager
import com.kingzcheung.xime.lexicon.LexiconCodeSystem
import com.kingzcheung.xime.lexicon.LexiconEntry
import com.kingzcheung.xime.lexicon.ParsedLexicon
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.scheme.SchemeDeployer
import com.kingzcheung.xime.scheme.SchemeStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 仅在一次性模拟器显式传入 ximeDictionaryLab，跨 APK 覆盖保留真实应用数据。
 * 测试素材为缓存目录中的 manifest.json、genshin.zip、hotwords.zip（Pages 原包）。
 */
class FrostPackDeploymentTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val engine = RimeEngine.getInstance()
    private val rime = File(context.filesDir, "rime")
    private val ids = listOf("rime_frost", "rime_frost_double_pinyin_flypy", "rime_frost_mixed_flypy")
    private val manifestUrl = "https://xime-dictionaries.pages.dev/manifest.json"
    private val marker = File(context.filesDir, "xime-dictionary-lab")

    @Test fun deploymentAcrossUpgrades() {
        val phase = args.getString("ximeDictionaryLab")
        assumeTrue(phase != null && Build.HARDWARE in setOf("ranchu", "goldfish"))
        val deadline = SystemClock.elapsedRealtime() + 300_000
        while ((!RimeEngine.isInitialized() || engine.isEngineBusy()) && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(200)
        }
        assertTrue(RimeEngine.isInitialized() && !engine.isEngineBusy())
        if (phase == "restoreReal") {
            check(marker.isFile)
            while ((!RimeConfigHelper.startupCheckDone || engine.isEngineBusy()) && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100)
            }
            check(RimeConfigHelper.startupCheckDone && !engine.isEngineBusy())
            runBlocking { restoreReal() }
            return
        }
        if (phase == "release") {
            check(marker.isFile)
            while ((!RimeConfigHelper.startupCheckDone || engine.isEngineBusy()) && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100)
            }
            assertTrue("应用启动自检没有完成", RimeConfigHelper.startupCheckDone && !engine.isEngineBusy())
            assertTrue(engine.ensureSession())
            assertTrue(engine.getInput().isEmpty())
            val original = engine.getCurrentSchema()
            try {
                verify()
            } finally {
                if (original.isNotEmpty()) engine.switchSchema(original)
            }
            return
        }
        assertTrue(RimeConfigHelper.ensureDeployment(context))
        assertTrue(engine.getInput().isEmpty())
        runBlocking {
            if (phase == "seed") {
                assertTrue(DictionaryPackManager.snapshot(context).installed.isEmpty())
                assertTrue(ImportedDictManager.list(context).isEmpty())
                assertTrue(marker.createNewFile())
                SchemaManager.setEnabledSchemas(context, (SchemaManager.getEnabledSchemas(context) + ids).distinct())
                ids.forEach { id ->
                    val custom = File(rime, "$id.custom.yaml")
                    SchemaCustomPatch.upsert(custom, SchemaCustomPatch.Block("lab", "# >>> lab", "# <<< lab"),
                        "  \"translator/enable_sentence\": false\n  \"translator/enable_user_dict\": false")
                }
                assertTrue(RimeConfigHelper.ensureDeployment(context, fullCheck = true))
                install()
            }
            check(marker.isFile) { "请先在空白测试模拟器执行 seed" }
            val installed = DictionaryPackManager.snapshot(context)
            assertNull(installed.pending)
            assertTrue(installed.installed.any { it.id == "genshin" && it.entryCount >= 1000 })
            assertTrue(installed.installed.any { it.id == "hotwords" && it.entryCount >= 4 })
            verify()
            if (phase == "coexist") coexist()
            if (phase == "local") local()
            if (phase == "excel") excel()
            if (phase == "defaults") verifyNormalInput()
            if (phase == "benchmark") benchmark()
            if (phase == "partial") verifyPartial()
            if (phase == "worker") verifyPeriodicUpdate()
            if (phase == "workerStopped") {
                val state = DictionaryCloudUpdates.state(context)
                assertFalse(state.automatic)
                assertEquals(24L, state.frequencyHours)
                assertTrue(state.lastCheck > 0)
                val work = WorkManager.getInstance(context)
                assertTrue(work.getWorkInfosForUniqueWork("xime-dictionary-updates").get(10, TimeUnit.SECONDS).all { it.state.isFinished })
            }
            if (phase == "interrupt") {
                val store = DictionaryPackStore(File(context.filesDir, "dictionary-packs"), rime)
                store.setEnabled("genshin", false)
                try {
                    store.apply({ throw SimulatedTermination() }, { _, _ -> false })
                    fail("未进入部署事务")
                } catch (_: SimulatedTermination) {
                    assertTrue(File(context.filesDir, "dictionary-packs/transaction/journal.json").isFile)
                    assertFalse(File(rime, "rime_frost.custom.yaml").readText().contains("xime_pack_genshin"))
                }
            }
            if (phase == "recovered") {
                assertTrue(installed.history.first().contains("部署中断"))
                assertFalse(File(context.filesDir, "dictionary-packs/transaction/journal.json").exists())
                assertTrue(installed.canRollback)
            }
            if (phase == "rebuild") {
                // 模拟重装内置方案后现场的源文件、编译表和补丁缺失。
                val source = File(rime, "xime_pack_genshin.dict.yaml")
                val table = File(rime, "build/xime_pack_genshin.table.bin")
                val digest = DictionaryPackFormat.sha256(source.readBytes())
                assertTrue(source.delete())
                assertTrue(table.delete())
                for (id in ids) {
                    val custom = File(rime, "$id.custom.yaml")
                    custom.writeText(ManagedDictionaryPackPatch.merge(custom.readText(), emptyList()))
                }
                assertEquals(setOf("genshin"), DictionaryPackManager.snapshot(context, true).needsRepair)
                assertTrue(SchemeDeployer.deploy(context).ok)
                assertTrue(DictionaryPackManager.snapshot(context, true).needsRepair.isEmpty())
                assertEquals(digest, DictionaryPackFormat.sha256(source.readBytes()))
                assertEquals(installed, DictionaryPackManager.snapshot(context))
                verify()
            }
            if (phase == "online") {
                assertEquals(0, DictionaryCloudUpdates.check(context, installUpdates = true))
                assertEquals(installed, DictionaryPackManager.snapshot(context))
            }
        }
    }

    // 仅一次性 seed 模拟器。相同 ID、相同读音、各一条，旧二进制表无法靠计数区分。
    private suspend fun restoreReal() {
        check(marker.isFile && RimeConfigHelper.startupCheckDone)
        check(engine.ensureSession() && engine.getInput().isEmpty())
        val before = DictionaryPackManager.snapshot(context)
        check(before.pending == null && before.installed.size == 2)
        check(before.installed.any { it.id == "genshin" && it.enabled && it.entryCount == 6016 })
        check(before.installed.any { it.id == "hotwords" && it.enabled && it.entryCount == 4 })
        val enabled = SchemaManager.getEnabledSchemas(context).toList()
        check(enabled.containsAll(ids))
        fun systemIme() = android.provider.Settings.Secure.getString(context.contentResolver,
            android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
        val ime = systemIme()
        val original = engine.getCurrentSchema()
        check(original.isNotBlank())
        val options = listOf("ascii_mode", "traditionalization", "emoji", "chinese_english")
        val originalOptions = options.associateWith(engine::getOption)
        val a = "霜鹤珐露珊珏"
        val b = "双鹤珐露珊珏"
        fun preview(word: String) = DictionaryPackFormat.parse(
            "$word\tshuang he fa lu shan jue\t100000\n".toByteArray(), "xime_restore_real_lab.tsv")
        val first = preview(a)
        val second = preview(b)
        val id = first.id
        check(first.canInstall && second.canInstall && id == second.id && first.version != second.version)
        val live = File(rime, "${first.dictName}.dict.yaml")
        val table = File(rime, "build/${first.dictName}.table.bin")
        check(!live.exists() && !table.exists() && !File(rime, "build/${first.dictName}.reverse.bin").exists())
        val basePacks = ids.associateWith(engine::getSchemaPacks)
        check(basePacks.values.none { first.dictName in it })

        suspend fun apply() {
            withTimeout(300_000) {
                while (DictionaryPackManager.snapshot(context).pending != null) {
                    DictionaryPackManager.applyPending(context)
                    if (DictionaryPackManager.snapshot(context).pending != null) delay(250)
                }
            }
        }

        suspend fun verifyStep(step: String, expected: String?, version: String?): InstalledDictionaryPack? {
            val state = DictionaryPackManager.snapshot(context, true)
            assertNull(state.pending)
            assertTrue("原有安装项或其顺序改变", state.installed.filterNot { it.id == id } == before.installed)
            assertEquals(enabled, SchemaManager.getEnabledSchemas(context))
            assertTrue("系统输入法改变", systemIme() == ime)
            val installed = state.installed.singleOrNull { it.id == id }
            assertEquals(step, version, installed?.version)
            if (installed != null) {
                assertTrue(installed.enabled && installed.entryCount == 1)
                assertEquals(installed.hash, SchemaManager.fileSha256(live))
                assertTrue("$step 表条数异常", ImportedDictManager.tableEntryCount(table) == 1)
                Log.i("FrostPackLab", "restoreReal $step source=${installed.hash.take(12)} table=${SchemaManager.fileSha256(table)?.take(12)}")
            }
            check(engine.ensureSession() && engine.getInput().isEmpty())
            for ((index, schema) in ids.withIndex()) {
                val mounted = engine.getSchemaPacks(schema)
                assertEquals(step, basePacks.getValue(schema), mounted.filterNot { it == first.dictName })
                assertEquals(step, if (expected == null) 0 else 1, mounted.count { it == first.dictName })
                assertTrue(engine.switchSchema(schema))
                val saved = options.associateWith(engine::getOption)
                try {
                    options.forEach { engine.setOption(it, false) }
                    fun ranks(code: String, words: List<String>): List<Int> {
                        try {
                            check(engine.setInput(code))
                            val candidates = engine.getAllCandidates(500).map { it.text }
                            return words.map { candidates.indexOf(it) + 1 }
                        } finally {
                            engine.clearComposition()
                        }
                    }
                    for (fly in when (index) { 0 -> listOf(false); 1 -> listOf(true); else -> listOf(false, true) }) {
                        val code = if (fly) "ulhefaluujjt" else "shuanghefalushanjue"
                        val (rankA, rankB) = ranks(code, listOf(a, b))
                        val genshin = ranks(if (fly) "funkna" else "funingna", listOf("芙宁娜")).single()
                        val hot = ranks(if (fly) "vuyu" else "zhuyu", listOf("逐玉")).single()
                        Log.i("FrostPackLab", "restoreReal $step $schema $code A=$rankA B=$rankB genshin=$genshin hot=$hot")
                        assertEquals("$step $schema $code A", expected == a, rankA > 0)
                        assertEquals("$step $schema $code B", expected == b, rankB > 0)
                        assertTrue("$step $schema 原神或热词丢失", genshin > 0 && hot > 0)
                    }
                } finally {
                    saved.forEach { (key, value) -> engine.setOption(key, value) }
                }
            }
            return installed
        }

        try {
            verifyStep("baseline", null, null)
            DictionaryPackManager.stage(context, first)
            apply()
            val pack = checkNotNull(verifyStep("A", a, first.version))
            val bytes = java.io.ByteArrayOutputStream().also { output ->
                java.util.zip.ZipOutputStream(output).use { zip ->
                    fun add(path: String, data: ByteArray) {
                        zip.putNextEntry(java.util.zip.ZipEntry(path))
                        zip.write(data)
                        zip.closeEntry()
                    }
                    val prefix = "_xime_backup/dictionary-packs/"
                    val state = org.json.JSONObject().put("packs", org.json.JSONArray().put(pack.json()))
                    add(prefix + "installed.json", state.toString().toByteArray())
                    for (path in listOf("sources/${pack.hash}.dict.yaml", "notices/${pack.noticeHash}.json")) {
                        add(prefix + path, File(context.filesDir, "dictionary-packs/$path").readBytes())
                    }
                    add(live.name, live.readBytes())
                }
            }.toByteArray()
            DictionaryPackManager.stage(context, second)
            apply()
            val newer = checkNotNull(verifyStep("B", b, second.version))
            assertNotEquals(pack.hash, newer.hash)
            check(engine.getInput().isEmpty() && !engine.isEngineBusy())
            val outcome = BackupManager.restoreArchiveOutcome(context.filesDir,
                { _, _ -> error("最小备份不得写入设置") }, bytes).getOrThrow()
            assertEquals(4, outcome.entryCount)
            assertEquals(0, outcome.dictSnapshotCount)
            check(SchemeDeployer.deploy(context, force = false).ok)
            assertTrue("恢复后元数据改变", pack == verifyStep("restored", a, first.version))
        } finally {
            try {
                val now = DictionaryPackManager.snapshot(context)
                if ((now.pending ?: now.installed).any { it.id == id }) {
                    DictionaryPackManager.uninstall(context, id)
                    apply()
                }
                verifyStep("removed", null, null)
                assertTrue("清理后安装列表已改变", DictionaryPackManager.snapshot(context).installed == before.installed)
            } finally {
                check(engine.switchSchema(original))
                originalOptions.forEach { (key, value) -> engine.setOption(key, value) }
                assertEquals(original, engine.getCurrentSchema())
                assertEquals(enabled, SchemaManager.getEnabledSchemas(context))
                assertTrue("系统输入法改变", systemIme() == ime)
            }
        }
    }

    private class SimulatedTermination : Error()

    private suspend fun verifyNormalInput() {
        val original = SchemeStore.state(context)
        val files = ids.associateWith { File(rime, "$it.custom.yaml") }
        val before = files.mapValues { it.value.readText() }
        try {
            SchemaManager.setEnabledSchemas(context, (original.enabled + "t9_pinyin" + "wubi86").distinct())
            for ((id, file) in files) {
                val block = SchemaCustomPatch.Block("lab", "# >>> lab", "# <<< lab")
                SchemaCustomPatch.write(file, SchemaCustomPatch.removeBlock(before.getValue(id), block) + "\n")
                File(rime, "build/$id.schema.yaml").delete()
            }
            assertTrue(SchemeDeployer.deploy(context).ok)
            verify()
            fun checkOtherSchemas() {
                for ((id, code) in listOf("wubi86" to "wqvb", "t9_pinyin" to "64426")) {
                    assertTrue(engine.switchSchema(id))
                    assertFalse(engine.getSchemaPacks(id).any { it.startsWith("xime_pack_") })
                    try {
                        engine.setOption("ascii_mode", false)
                        assertTrue(engine.setInput(code))
                        val values = engine.getAllCandidates(40).map { it.text }
                        Log.i("FrostPackLab", "$id $code 你好 rank=" + (values.indexOf("你好") + 1))
                        assertTrue("$id $code $values", "你好" in values)
                    } finally {
                        engine.clearComposition()
                    }
                }
            }
            checkOtherSchemas()
            DictionaryPackManager.setEnabled(context, "genshin", false)
            DictionaryPackManager.applyPending(context)
            assertTrue("xime_pack_genshin" !in engine.getSchemaPacks(ids.first()))
            checkOtherSchemas()
            DictionaryPackManager.rollback(context)
            DictionaryPackManager.applyPending(context)
            verify()
            checkOtherSchemas()
        } finally {
            SchemaManager.setEnabledSchemas(context, original.enabled)
            SchemeStore.setCurrent(context, original.current)
            for ((id, file) in files) {
                SchemaCustomPatch.write(file, before.getValue(id))
                File(rime, "build/$id.schema.yaml").delete()
            }
            val state = DictionaryPackManager.snapshot(context)
            if (state.pending != null || !state.installed.single { it.id == "genshin" }.enabled) {
                DictionaryPackManager.setEnabled(context, "genshin", true)
                DictionaryPackManager.applyPending(context)
            }
            assertTrue(SchemeDeployer.deploy(context).ok)
        }
    }

    private suspend fun verifyPartial() {
        check(args.getString("pages") == "live")
        val cloud = DictionaryCloudUpdates.state(context)
        val work = WorkManager.getInstance(context)
        fun jobs() = work.getWorkInfosForUniqueWork("xime-dictionary-updates").get(10, TimeUnit.SECONDS).filterNot { it.state.isFinished }
        check(!cloud.automatic && cloud.subscriptions == listOf(manifestUrl) && jobs().isEmpty())
        val manifest = File(context.cacheDir, "manifest.json").readBytes()
        val entry = DictionaryCatalog.parse(manifest, manifestUrl).single { it.id == "hotwords" }
        val original = DictionaryPackManager.snapshot(context, true)
        assertEquals(CatalogInstallationState.ENABLED, original.catalogState(entry))
        val full = DictionaryCatalog.verify(entry, File(context.cacheDir, "hotwords.zip").readBytes())
        val older = full.copy(version = "0.0.1+fixture", entries = full.entries.filterNot { it.word == "张凌赫" }, packageHash = "")
        assertEquals(entry.entryCount - 1, older.entries.size)

        val expired = "https://xime-dictionaries.pages.dev/no-longer-present.json"
        val urls = listOf(expired, manifestUrl)
        fun cache(url: String) = File(context.cacheDir, "dictionary-catalog/" + DictionaryPackFormat.sha256(url.toByteArray()) + ".json")
        val caches = urls.map(::cache).associateWith { if (it.isFile) it.readBytes() else null }
        val prefs = context.getSharedPreferences("xime_dictionary_updates", android.content.Context.MODE_PRIVATE)
        val saved = prefs.all.toMap()
        val previousCheck = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(7)
        try {
            // 保留过期源的真实旧缓存，清空官方目录以验证重新联网获取。
            DictionaryCloudUpdates.cacheCatalog(cache(expired), expired, manifest)
            DictionaryCloudUpdates.cacheCatalog(cache(manifestUrl), manifestUrl, """{"schema_version":1,"dictionaries":[]}""".toByteArray())
            check(prefs.edit().putString("subscriptions", org.json.JSONArray(urls).toString())
                .putLong("lastCheck", previousCheck).remove("lastAttempt").remove("error").commit())
            DictionaryPackManager.stage(context, older, manifestUrl)
            DictionaryPackManager.applyPending(context)
            val old = DictionaryPackManager.snapshot(context)
            assertEquals(older.entries.size, old.installed.single { it.id == entry.id }.entryCount)
            verify(newWord = false)
            val started = System.currentTimeMillis()
            DictionaryCloudUpdates.configure(context, true, 6)
            withTimeout(150_000) {
                while (true) {
                    val state = DictionaryCloudUpdates.state(context)
                    val job = jobs().singleOrNull()
                    if (state.lastAttempt >= started && job?.state == androidx.work.WorkInfo.State.ENQUEUED) {
                        assertEquals("部分成功不应触发重试", 0, job.runAttemptCount)
                        break
                    }
                    check(state.lastCheck == previousCheck) { "过期源被误报为检查成功" }
                    delay(300)
                }
            }
            val checked = DictionaryCloudUpdates.state(context)
            assertEquals(urls, checked.subscriptions)
            assertTrue(checked.automatic)
            assertEquals(previousCheck, checked.lastCheck)
            assertTrue(checked.error.contains("第 1 个订阅") && !checked.error.contains("https") && !checked.error.contains("pages.dev"))
            assertFalse(checked.shouldRefreshOnOpen(checked.lastAttempt))
            assertArrayEquals(manifest, cache(expired).readBytes())
            assertTrue(checked.catalog.any { it.id == entry.id && it.manifestUrl == expired })
            assertEquals(entry, checked.catalog.single { it.id == entry.id && it.manifestUrl == manifestUrl })
            val updated = DictionaryPackManager.snapshot(context, true)
            assertNull(updated.pending)
            assertEquals(CatalogInstallationState.ENABLED, updated.catalogState(entry))
            assertEquals(original.installed, updated.installed)
            assertTrue(updated.lastSuccess > old.lastSuccess)
            verify()
            Log.i("FrostPackLab", "Partial WorkManager " + older.entries.size + " -> " + entry.entryCount + ", cache preserved")
        } finally {
            try {
                DictionaryCloudUpdates.configure(context, false, cloud.frequencyHours)
                withTimeout(20_000) { while (jobs().isNotEmpty()) delay(100) }
                val current = DictionaryPackManager.snapshot(context)
                if (current.pending != null || current.installed != original.installed) {
                    DictionaryPackManager.stage(context, full, manifestUrl)
                    DictionaryPackManager.applyPending(context)
                }
            } finally {
                val restore = prefs.edit()
                for (key in listOf("subscriptions", "automatic", "hours", "lastCheck", "lastAttempt", "error")) {
                    when (val value = saved[key]) {
                        null -> restore.remove(key)
                        is String -> restore.putString(key, value)
                        is Boolean -> restore.putBoolean(key, value)
                        is Long -> restore.putLong(key, value)
                    }
                }
                check(restore.commit())
                for ((file, bytes) in caches) {
                    if (bytes != null) file.writeBytes(bytes) else if (file.exists()) check(file.delete())
                }
                assertEquals(saved, prefs.all)
                assertEquals(cloud, DictionaryCloudUpdates.state(context))
            }
        }
    }

    // 只在专用模拟器用真实 Pages 包构造少一词的旧版，交给系统 WorkManager 走首次调度。
    private suspend fun verifyPeriodicUpdate() {
        check(args.getString("pages") == "live")
        val cloud = DictionaryCloudUpdates.state(context)
        check(cloud.subscriptions == listOf(manifestUrl))
        val catalog = DictionaryCatalog.parse(File(context.cacheDir, "manifest.json").readBytes(), manifestUrl)
        val entry = catalog.single { it.id == "hotwords" }
        val full = DictionaryCatalog.verify(entry, File(context.cacheDir, "hotwords.zip").readBytes())
        val older = full.copy(version = "0.0.1+fixture", entries = full.entries.filterNot { it.word == "张凌赫" }, packageHash = "")
        assertEquals(full.entries.size - 1, older.entries.size)
        val work = WorkManager.getInstance(context)
        fun jobs() = work.getWorkInfosForUniqueWork("xime-dictionary-updates").get(10, TimeUnit.SECONDS).filterNot { it.state.isFinished }
        if (cloud.automatic) {
            DictionaryCloudUpdates.configure(context, false, 24)
            withTimeout(20_000) { while (jobs().isNotEmpty()) delay(100) }
        }
        try {
            DictionaryPackManager.stage(context, older, manifestUrl)
            DictionaryPackManager.applyPending(context)
            verify(newWord = false)
            val old = DictionaryPackManager.snapshot(context)
            DictionaryCloudUpdates.configure(context, true, 6)
            withTimeout(120_000) {
                while (true) {
                    val state = DictionaryCloudUpdates.state(context)
                    val current = DictionaryPackManager.snapshot(context)
                    if (state.lastCheck > cloud.lastCheck && current.pending == null &&
                        current.installed.single { it.id == entry.id }.packageHash == entry.sha256) break
                    if (state.error.isNotBlank() && state.lastAttempt > cloud.lastAttempt) error(state.error)
                    delay(500)
                }
            }
            val job = jobs().single()
            assertEquals(NetworkType.UNMETERED, job.constraints.requiredNetworkType)
            assertTrue(job.constraints.requiresStorageNotLow())
            assertEquals(TimeUnit.HOURS.toMillis(6), job.periodicityInfo?.repeatIntervalMillis)
            val updated = DictionaryPackManager.snapshot(context, true)
            assertEquals(old.installed.single { it.id == "genshin" }, updated.installed.single { it.id == "genshin" })
            assertEquals(entry.version, updated.installed.single { it.id == entry.id }.version)
            assertEquals(minOf(100, old.history.size + 1), updated.history.size)
            assertTrue(updated.needsRepair.isEmpty())
            assertTrue(updated.canRollback)
            verify()
            Log.i("FrostPackLab", "WorkManager ${older.entries.size} -> ${entry.entryCount} ${entry.version} ${job.state}")
            // 撤回刚下载的版本，下一轮后台检查不得装回来。手动确认可以恢复。
            DictionaryPackManager.rollback(context)
            DictionaryPackManager.applyPending(context)
            verify(newWord = false)
            val restored = DictionaryPackManager.snapshot(context, true)
            assertEquals(CatalogInstallationState.ROLLED_BACK, restored.catalogState(entry))
            assertEquals(0, DictionaryCloudUpdates.check(context, installUpdates = true))
            assertEquals(restored, DictionaryPackManager.snapshot(context, true))
            val bad = entry.copy(sha256 = "0".repeat(64))
            assertEquals(CatalogInstallationState.HASH_CONFLICT, restored.catalogState(bad))
            val refusal = runCatching { DictionaryCloudUpdates.install(context, bad) }.exceptionOrNull()
            assertTrue(refusal is IllegalArgumentException && refusal.message.orEmpty().contains("同一版本"))
            assertEquals(restored, DictionaryPackManager.snapshot(context, true))
            DictionaryCloudUpdates.install(context, entry)
            assertEquals(updated.installed, DictionaryPackManager.snapshot(context).installed)
            verify()
            Log.i("FrostPackLab", "rollback held across automatic check, conflict refused, manual update verified")
            val local = DictionaryPackManager.inspectPreview(context, older)
            assertEquals(entry.manifestUrl, local.replaces!!.sourceUrl)
            DictionaryPackManager.stagePreview(context, local)
            DictionaryPackManager.applyPending(context)
            verify(newWord = false)
            val detached = DictionaryPackManager.snapshot(context, true)
            assertEquals(CatalogInstallationState.LOCAL_COPY, detached.catalogState(entry))
            assertEquals(0, DictionaryCloudUpdates.check(context, installUpdates = true))
            assertEquals(detached, DictionaryPackManager.snapshot(context, true))
            val outdated = runCatching { DictionaryCloudUpdates.install(context, entry.copy(version = "0.0.0+stale")) }.exceptionOrNull()
            assertTrue(outdated is IllegalArgumentException && outdated.message.orEmpty().contains("目录已变更"))
            assertEquals(detached, DictionaryPackManager.snapshot(context, true))
            DictionaryCloudUpdates.install(context, entry)
            assertEquals(updated.installed, DictionaryPackManager.snapshot(context).installed)
            verify()
            Log.i("FrostPackLab", "local replacement survived automatic check, explicit subscription restored")
        } finally {
            DictionaryCloudUpdates.configure(context, false, 24)
            withTimeout(20_000) { while (jobs().isNotEmpty()) delay(100) }
            if (DictionaryPackManager.snapshot(context).installed.single { it.id == entry.id }.version != entry.version) {
                DictionaryPackManager.stage(context, full, manifestUrl)
                DictionaryPackManager.applyPending(context)
            }
        }
    }

    private fun benchmark() {
        val catalog = DictionaryCatalog.parse(File(context.cacheDir, "manifest.json").readBytes(), manifestUrl)
        val scratch = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "pack-timing").toFile()
        try {
            val store = DictionaryPackStore(scratch, rime)
            for (entry in catalog.filter { it.id == "genshin" || it.id == "hotwords" }) {
                val bytes = File(context.cacheDir, "${entry.id}.zip").readBytes()
                repeat(3) {
                    val start = SystemClock.elapsedRealtime()
                    val preview = DictionaryCatalog.verify(entry, bytes)
                    val parsed = SystemClock.elapsedRealtime()
                    store.stage(preview, manifestUrl)
                    val end = SystemClock.elapsedRealtime()
                    Log.i("FrostPackLab", "timing ${entry.id} parse=${parsed - start} stage=${end - parsed}")
                }
            }
        } finally {
            scratch.deleteRecursively()
        }
    }

    private suspend fun install() {
        val catalog = DictionaryCatalog.parse(File(context.cacheDir, "manifest.json").readBytes(), manifestUrl)
        val online = args.getString("pages") == "live"
        if (online) DictionaryCloudUpdates.check(context)
        DictionaryPackManager.setInputActive(true)
        try {
            for (id in listOf("genshin", "hotwords")) {
                val entry = catalog.single { it.id == id }
                val started = SystemClock.elapsedRealtime()
                if (online) {
                    DictionaryCloudUpdates.install(context, entry)
                } else {
                    val preview = DictionaryCatalog.verify(entry, File(context.cacheDir, "$id.zip").readBytes())
                    DictionaryPackManager.stage(context, preview, manifestUrl)
                }
                Log.i("FrostPackLab", "stage $id online=$online ms=" + (SystemClock.elapsedRealtime() - started))
                DictionaryPackManager.applyPending(context)
                assertTrue(DictionaryPackManager.snapshot(context).installed.isEmpty())
            }
        } finally {
            DictionaryPackManager.setInputActive(false)
        }
        val started = SystemClock.elapsedRealtime()
        DictionaryPackManager.applyPending(context)
        Log.i("FrostPackLab", "deploy ms=" + (SystemClock.elapsedRealtime() - started))
    }

    private suspend fun coexist() {
        val parsed = ParsedLexicon("tsv", "TSV", LexiconCodeSystem.PINYIN,
            listOf(LexiconEntry("霜鹤珐露珊珏", "shuang he fa lu shan jue", 100000)))
        val imported = ImportedDictManager.importLexicon(context, parsed, "lab.tsv", ids).getOrThrow()
        verify(imported = true)
        assertTrue(engine.setInput("ni"))
        try {
            DictionaryPackManager.setEnabled(context, "genshin", false)
            DictionaryPackManager.applyPending(context)
            assertEquals("ni", engine.getInput())
            assertNotNull(DictionaryPackManager.snapshot(context).pending)
        } finally {
            engine.clearComposition()
        }
        DictionaryPackManager.applyPending(context)
        verify(genshin = false, imported = true)
        DictionaryPackManager.rollback(context)
        DictionaryPackManager.applyPending(context)
        verify(imported = true)
        ImportedDictManager.setEnabled(context, imported.id, false).getOrThrow()
        verify()
        ImportedDictManager.setEnabled(context, imported.id, true).getOrThrow()
        assertTrue(SchemeDeployer.deploy(context).ok)
        verify(imported = true)
        ImportedDictManager.rebind(context, imported.id, listOf(ids[1])).getOrThrow()
        for (id in ids) {
            val packs = engine.getSchemaPacks(id)
            assertEquals(id, id == ids[1], imported.id in packs)
            assertTrue(packs.containsAll(listOf("xime_pack_hotwords", "xime_pack_genshin")))
        }
        ImportedDictManager.rebind(context, imported.id, ids).getOrThrow()
        verify(imported = true)
        ImportedDictManager.delete(context, imported.id).getOrThrow()
        verify()
        assertTrue(ImportedDictManager.list(context).isEmpty())
    }

    private suspend fun local() {
        val tsv = "词条\t拼音\t权重\n霜鹤珐露珊珏\tshuang he fa lu shan jue\t100000\n"
        val pack = DictionaryPackFormat.parse(tsv.toByteArray(), "原神补充.tsv")
        exerciseLocalPack(pack)
    }

    private suspend fun excel() {
        val before = DictionaryPackManager.snapshot(context)
        val file = File(context.cacheDir, "原神补充.xlsx")
        val uri = Uri.fromFile(file)
        DictionaryPackManager.saveTemplate(context, uri)
        assertArrayEquals(context.assets.open(DictionaryXlsx.ASSET).use { it.readBytes() }, file.readBytes())
        assertFalse(DictionaryPackManager.preview(context, uri).canInstall)
        InstrumentationRegistry.getInstrumentation().context.assets.open("template-filled.xlsx").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val preview = DictionaryPackManager.preview(context, uri)
        assertEquals(2, preview.entries.size)
        assertEquals(2, preview.skippedRows)
        assertEquals(1, preview.generatedReadings)
        assertEquals(1, preview.duplicates)
        assertEquals(before, DictionaryPackManager.snapshot(context))
        exerciseLocalPack(preview)
        assertEquals(before.installed, DictionaryPackManager.snapshot(context).installed)
    }

    private suspend fun exerciseLocalPack(pack: DictionaryPackPreview) {
        assertTrue(pack.canInstall)
        DictionaryPackManager.stage(context, pack)
        DictionaryPackManager.applyPending(context)
        verify(local = pack.dictName)
        DictionaryPackManager.setEnabled(context, pack.id, false)
        DictionaryPackManager.applyPending(context)
        verify()
        DictionaryPackManager.rollback(context)
        DictionaryPackManager.applyPending(context)
        verify(local = pack.dictName)
        DictionaryPackManager.uninstall(context, pack.id)
        DictionaryPackManager.applyPending(context)
        verify()
    }

    private fun verify(genshin: Boolean = true, imported: Boolean = false, local: String? = null, newWord: Boolean = true) {
        assertTrue(engine.ensureSession())
        for ((index, id) in ids.withIndex()) {
            val packs = engine.getSchemaPacks(id)
            assertEquals("$id $packs", genshin, "xime_pack_genshin" in packs)
            assertTrue("$id $packs", "xime_pack_hotwords" in packs)
            assertEquals("$id $packs", imported, packs.any { it.startsWith("xime_import_") })
            assertEquals("$id $packs", listOfNotNull(local), packs.filter { it.startsWith("xime_pack_local_") })
            assertTrue("无法切换 $id", engine.switchSchema(id))
            listOf("ascii_mode", "traditionalization", "emoji", "chinese_english").forEach { engine.setOption(it, false) }
            fun query(word: String, full: String, flypy: String, expected: Boolean = true) {
                for (code in when (index) { 0 -> listOf(full); 1 -> listOf(flypy); else -> listOf(full, flypy) }) {
                    try {
                        assertTrue("$id $code", engine.setInput(code))
                        val candidates = engine.getCandidates().toList()
                        val rank = candidates.indexOf(word) + 1
                        Log.i("FrostPackLab", "$id $code $word expected=$expected rank=$rank")
                        assertEquals("$id $code $word $candidates", expected, rank > 0)
                    } finally {
                        engine.clearComposition()
                    }
                }
            }
            query("芙宁娜", "funingna", "funkna", genshin)
            query("血红之证", "xuehongzhizheng", "xthsvivg", genshin)
            query("霜鹤珐露珊珏", "shuanghefalushanjue", "ulhefaluujjt", imported || local != null)
            query("张凌赫", "zhanglinghe", "vhlkhe", newWord)
            query("逐玉", "zhuyu", "vuyu")
            query("你好", "nihao", "nihc")
            if (index == 2) query("血红之证", "xthongzhizheng", "xuehsvivg", genshin)
        }
    }
}

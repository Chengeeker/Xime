package com.kingzcheung.xime.settings

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DictionaryPackTest {
    private fun tableData(count: Int = 1, marker: String = "") = java.nio.ByteBuffer.allocate(64)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("Rime::Table/4.0".toByteArray())
            putInt(0x28, count)
            position(0x2C)
            put(marker.toByteArray())
        }.array()

    @Test fun reopeningStorePreservesInstalledSourceAndRecoversFailedUpdate() = withStore { store, root, rime ->
        val first = preview()
        val subscription = "https://dictionaries.example/manifest.json"
        val table = java.io.File(rime, "build/${first.dictName}.table.bin").also { it.parentFile.mkdirs() }
        store.stage(first, subscription)
        store.apply({ table.writeBytes(tableData(marker = "installed")); true }, { _, _ -> true })
        val installed = store.installed().single()

        val reopened = DictionaryPackStore(root, rime)
        assertEquals(installed, reopened.installed().single())
        assertNull(reopened.pending())
        reopened.stage(preview("原神\tyuan shen\t850\n"))
        assertEquals("", reopened.pending()!!.single().sourceUrl)
        assertEquals(installed, reopened.installed().single())

        fails { reopened.apply({ false }, { _, _ -> true }) }
        val recovered = DictionaryPackStore(root, rime)
        assertEquals(installed, recovered.installed().single())
        assertNull(recovered.pending())
        assertArrayEquals(tableData(marker = "installed"), table.readBytes())
    }

    private fun preview(text: String = "原神\tyuan shen\t100\n") = DictionaryPackFormat.parse(text.toByteArray(), "原神.tsv")
    private fun fails(block: () -> Unit) {
        try { block(); fail("应拒绝不安全输入") } catch (_: IllegalArgumentException) { } catch (_: IllegalStateException) { }
    }
    private fun zip(name: String, content: String): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { it.putNextEntry(ZipEntry(name)); it.write(content.toByteArray()); it.closeEntry() }
    }.toByteArray()

    @Test fun `保留拼音空格去重并规范化带数字声调`() {
        val result = preview("原神\tyuan2 shen2\t100\n原神\tyuan shen\t200\n")
        assertTrue(result.canInstall)
        assertEquals(1, result.duplicates)
        assertEquals(DictEntry("原神", "yuan shen", 200), result.entries.single())
        assertTrue(result.source().contains("原神\tyuan shen\t200"))
    }
    @Test fun `非法行必须预览报告且禁止安装`() {
        val result = preview("原神\tyuan shen\n错误\tcuo\n")
        assertFalse(result.canInstall)
        assertEquals(1, result.entries.size)
        assertEquals(1, result.errors.size)
    }
    @Test fun `拒绝错误编码和源词典外部依赖`() {
        fails { DictionaryPackFormat.parse(byteArrayOf(0xff.toByte(), 0x81.toByte()), "a.txt") }
        fails { DictionaryPackFormat.parse("---\nname: bad\nimport_tables: [../../other]\n...\n原神\tyuan shen\n".toByteArray(), "bad.dict.yaml") }
        fails { DictionaryPackFormat.parse(("---\nname: " + "[".repeat(100) + "0" + "]".repeat(100) + "\n...\n原神\tyuan shen\n").toByteArray(), "deep.dict.yaml") }
        val deepJson = runCatching { DictionaryPackFormat.jsonObject("{\"name\":" + "[".repeat(100) + "0" + "]".repeat(100) + "}") }.exceptionOrNull()
        assertTrue(deepJson?.message.orEmpty().contains("嵌套"))
        assertEquals("[not nesting]", DictionaryPackFormat.jsonObject("{\"name\":\"[not nesting]\"}").getString("name"))
    }
    @Test fun `ZIP 拒绝路径穿越代码与压缩炸弹`() {
        fails { DictionaryPackFormat.parse(zip("../evil.dict.yaml", "x"), "a.zip") }
        fails { DictionaryPackFormat.parse(zip("evil.lua", "print(1)"), "a.zip") }
        val hiddenCode = runCatching { DictionaryPackFormat.parse(zip("LICENSES/evil.lua", "print(1)"), "a.zip") }.exceptionOrNull()
        assertTrue(hiddenCode?.message.orEmpty().contains("不接受代码文件"))
        fails { DictionaryPackFormat.parse(zip("a.txt", "字".repeat(1_000_000)), "a.zip") }
        val excessiveLines = runCatching { preview("\n".repeat(202_000)) }.exceptionOrNull()
        assertTrue(excessiveLines?.message.orEmpty().contains("行数"))
    }
    @Test fun `UTF16 BOM 可识别并显示编码`() {
        val data = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "原神\tyuan shen\n".toByteArray(Charsets.UTF_16LE)
        val result = DictionaryPackFormat.parse(data, "a.txt")
        assertTrue(result.canInstall)
        assertEquals("UTF-16LE", result.encoding)
    }
    @Test fun `小型原神 ZIP 测试夹具保留数据许可`() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("dictionary-packs/genshin.zip")!!.use { it.readBytes() }
        val result = DictionaryPackFormat.parse(bytes, "genshin.zip")
        assertTrue(result.canInstall)
        assertEquals("genshin", result.id)
        assertEquals(16, result.entries.size)
        assertEquals("CC0-1.0", result.license)
        assertTrue(result.licenseNotices.isNotEmpty())
        java.io.File("build/dictionary-pack-test/${result.dictName}.dict.yaml").also {
            it.parentFile.mkdirs()
            it.writeText(result.source())
        }
    }
    @Test fun `追加补丁保留用户 packs 和其他设置且停用可逆`() {
        val original = "patch:\n  \"translator/packs\": [custom_existing]\n  \"menu/page_size\": 9\n"
        val updated = ManagedDictionaryPackPatch.merge(original, listOf("xime_pack_genshin", "xime_pack_other"))
        assertTrue(updated.contains("[custom_existing]"))
        assertTrue(updated.contains("\"menu/page_size\": 9"))
        assertEquals(updated, ManagedDictionaryPackPatch.merge(updated, listOf("xime_pack_genshin", "xime_pack_other")))
        assertEquals(original, ManagedDictionaryPackPatch.merge(updated, emptyList()))
    }
    @Test fun `现有追加列表与托管列表共存并保留合法非托管词典`() {
        val original = "patch:\n  'translator/packs/+': [mine, another]\n"
        val updated = ManagedDictionaryPackPatch.merge(original, listOf("xime_pack_genshin"))
        val disabled = ManagedDictionaryPackPatch.merge(updated, emptyList())
        assertTrue(disabled.contains("\"mine\""))
        assertTrue(disabled.contains("\"another\""))
        assertFalse(disabled.contains("xime_pack_genshin"))
        DictionaryPackFormat.yaml.parseToYamlNode(disabled)
        fails { ManagedDictionaryPackPatch.merge("patch:\n  # xime-dictionaries:begin\n", listOf("xime_pack_genshin")) }
    }

    @Test fun `部署失败恢复配置产物与安装状态不修改UserDB`() = withStore { store, root, rime ->
        val original = "patch:\n  \"menu/page_size\": 9\n"
        java.io.File(rime, "rime_frost.custom.yaml").writeText(original)
        java.io.File(rime, "rime_frost.userdb").mkdirs()
        java.io.File(rime, "rime_frost.userdb/sentinel").writeText("personal-data")
        val compiledSchema = java.io.File(rime, "build/rime_frost.schema.yaml").also { it.parentFile.mkdirs(); it.writeText("old compiled schema") }
        val pack = preview()
        store.stage(pack)
        fails { store.apply({ assertFalse(compiledSchema.exists()); false }, { _, _ -> true }) }
        assertEquals("old compiled schema", compiledSchema.readText())
        assertEquals(original, java.io.File(rime, "rime_frost.custom.yaml").readText())
        assertFalse(java.io.File(rime, "${pack.dictName}.dict.yaml").exists())
        assertTrue(store.installed().isEmpty())
        assertEquals("personal-data", java.io.File(rime, "rime_frost.userdb/sentinel").readText())
        assertFalse(java.io.File(root, "transaction/journal.json").exists())
    }

    @Test fun `安装更新保留上一版并能回滚卸载`() = withStore { store, _, rime ->
        val first = preview()
        fun deploy(): Boolean {
            java.io.File(rime, "build").mkdirs()
            java.io.File(rime, "build/${first.dictName}.table.bin").writeBytes(tableData(marker = "test-data"))
            return true
        }
        store.stage(first)
        assertTrue(store.apply(::deploy, { _, _ -> true }))
        assertEquals(first.version, store.installed().single().version)
        val second = preview("原神\tyuan shen\t500\n")
        store.stage(second)
        assertTrue(store.apply(::deploy, { _, _ -> true }))
        store.rollback()
        assertTrue(store.apply(::deploy, { _, _ -> true }))
        assertEquals(first.version, store.installed().single().version)
        store.uninstall(first.id)
        assertTrue(store.apply(::deploy, { _, _ -> true }))
        assertTrue(store.installed().isEmpty())
        assertFalse(java.io.File(rime, "${first.dictName}.dict.yaml").exists())
    }

    @Test fun `编译返回成功但未生成新pack时拒绝旧表并回滚`() = withStore { store, _, rime ->
        val pack = preview()
        store.stage(pack)
        val table = java.io.File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile.mkdirs() }
        store.apply({ table.writeBytes(tableData(marker = "old-version")); true }, { _, _ -> true })
        store.stage(preview("原神\tyuan shen\t500\n"))
        fails { store.apply({ assertFalse(table.exists()); true }, { _, _ -> true }) }
        assertArrayEquals(tableData(marker = "old-version"), table.readBytes())
        assertEquals(pack.version, store.installed().single().version)
    }

    @Test fun `模拟进程中断后恢复事务且不采纳半成品`() = withStore { store, _, rime ->
        val pack = preview()
        store.stage(pack)
        try { store.apply({ throw AssertionError("simulated process termination") }, { _, _ -> true }) }
        catch (_: AssertionError) { }
        assertTrue(java.io.File(rime, "${pack.dictName}.dict.yaml").exists())
        store.recover()
        assertFalse(java.io.File(rime, "${pack.dictName}.dict.yaml").exists())
        assertTrue(store.installed().isEmpty())
    }

    @Test fun `拒绝不兼容主词典音节和覆盖外部修改`() = withStore { store, _, rime ->
        fails { store.stage(preview("原神\tnotreal shen\n")) }
        val pack = preview()
        java.io.File(rime, "${pack.dictName}.dict.yaml").writeText("external-user-dictionary")
        store.stage(pack)
        fails { store.apply({ true }, { _, _ -> true }) }
        assertEquals("external-user-dictionary", java.io.File(rime, "${pack.dictName}.dict.yaml").readText())
    }

    @Test fun validateReferencesAfterEarlySyllableMatchAndFollowSubtables() = withStore { store, _, rime ->
        val main = File(rime, "rime_frost.dict.yaml")
        val sub = File(rime, "sub.dict.yaml")
        main.writeText("---\nname: rime_frost\nimport_tables:\n  - sub # 字表\n...\n原\tyuan\n神\tshen\n")
        fails { store.stage(preview()) }
        sub.writeText("---\nname: sub\nimport_tables: [rime_frost]\n...\n词\tci\n条\ttiao\n")
        store.stage(preview("词条\tci tiao\t300\n原神\tyuan shen\t50\n"))
        assertEquals(2, store.pending()!!.single().entryCount)
        fails { store.stage(preview("词条\tci nonreal\n")) }
        assertEquals(2, store.pending()!!.single().entryCount)
    }

    @Test fun committedInterruptionKeepsTheNewVersionAndPreviousSnapshot() = withStore { store, root, rime ->
        val pack = preview()
        val table = File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile!!.mkdirs() }
        store.stage(pack)
        val pending = File(root, "pending.json").readBytes()
        store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true })
        val success = store.lastSuccess()
        check(File(root, "previous").renameTo(File(root, "transaction")))
        File(root, "pending.json").writeBytes(pending)
        val reopened = DictionaryPackStore(root, rime)
        reopened.recover()
        reopened.recover()
        assertTrue(reopened.canRollback())
        assertNull(reopened.pending())
        assertEquals(success, reopened.lastSuccess())
        assertEquals(pack.version, reopened.installed().single().version)
        reopened.rollback()
        assertTrue(reopened.pending()!!.isEmpty())
    }

    @Test fun uncommittedInterruptionRestoresPreviousVersionBeforeNextDeployment() = withStore { store, root, rime ->
        val pack = preview()
        val table = File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile!!.mkdirs() }
        val custom = File(rime, "rime_frost.custom.yaml")
        store.stage(pack)
        store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true })
        val original = custom.readText()
        store.setEnabled(pack.id, false)
        try {
            store.apply({
                assertFalse(store.reconcile(listOf("rime_frost")))
                assertFalse(custom.readText().contains(pack.dictName))
                throw AssertionError("interrupt")
            }, { _, _ -> true })
            fail("应模拟中断")
        } catch (error: AssertionError) { assertEquals("interrupt", error.message) }
        val reopened = DictionaryPackStore(root, rime)
        reopened.recover()
        assertTrue(reopened.installed().single().enabled)
        assertEquals(original, custom.readText())
        assertTrue(reopened.history().first().contains("部署中断"))
        assertNull(reopened.pending())
        val events = reopened.history()
        reopened.recover()
        assertEquals(events, reopened.history())
    }

    @Test fun missingFilesRebuiltFromInstalledSourceWithoutReplayingPendingOrEditingUserData() = withStore { store, root, rime ->
        val pack = preview()
        val id = "rime_frost"
        val table = File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile!!.mkdirs() }
        val source = File(rime, "${pack.dictName}.dict.yaml")
        val compiled = File(rime, "build/$id.schema.yaml")
        val custom = File(rime, "$id.custom.yaml")
        val other = File(rime, "build/wubi86.schema.yaml").also { it.writeText("wubi") }
        store.stage(pack)
        store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true })
        val success = store.lastSuccess()
        val history = store.history()
        store.setEnabled(pack.id, false)
        compiled.writeText("translator:\n  packs:\n    - stale\n")
        check(source.delete())
        val original = "patch:\n  menu/page_size: 9\n  \"translator/packs/+\":\n    - mine # 我的词库\n"
        custom.writeText(original)
        assertTrue(store.reconcile(listOf(id)))
        assertFalse(compiled.exists())
        assertEquals(pack.source(), source.readText())
        assertTrue(custom.readText().contains("    - mine # 我的词库"))
        assertTrue(custom.readText().contains(pack.dictName))
        assertEquals(history, store.history())
        assertEquals(success, store.lastSuccess())
        assertFalse(store.pending()!!.single().enabled)
        compiled.writeText("translator:\n  packs:\n    - mine\n    - ${pack.dictName}\n")
        val stamp = custom.lastModified()
        assertFalse(store.reconcile(listOf(id)))
        assertEquals(stamp, custom.lastModified())
        assertTrue(compiled.isFile)
        assertEquals("wubi", other.readText())
        table.writeBytes(tableData(0))
        assertTrue(store.reconcile(listOf(id)))
        assertFalse(table.exists())
        assertFalse(compiled.exists())
        source.writeText("external")
        custom.writeText(original)
        fails { store.reconcile(listOf(id)) }
        assertEquals(original, custom.readText())
        assertEquals("external", source.readText())
        check(source.delete())
        val saved = File(root, "sources/${store.installed().single().hash}.dict.yaml")
        saved.appendText("corrupt")
        fails { store.reconcile(listOf(id)) }
        assertFalse(source.exists())
    }

    @Test fun inputResumingBeforeCompileDefersWithoutDiscardingTheChange() = withStore { store, _, rime ->
        val pack = preview()
        store.stage(pack)
        val pending = store.pending()
        assertThrows(DictionaryDeploymentDeferred::class.java) {
            store.apply({ throw DictionaryDeploymentDeferred() }, { _, _ -> false })
        }
        assertFalse(File(rime, "${pack.dictName}.dict.yaml").exists())
        assertTrue(store.installed().isEmpty())
        assertTrue(store.history().isEmpty())
        assertEquals(pending, store.pending())
        store.apply({
            File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile!!.mkdirs(); it.writeBytes(tableData()) }
            true
        }, { _, _ -> true })
        assertNull(store.pending())
        assertEquals(pending, store.installed())
    }

    @Test fun statusRequiresAllEnabledFrostSchemasAndTheRightCompiledCount() = withStore { store, _, rime ->
        val pack = preview()
        val table = File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile!!.mkdirs() }
        val schema = File(rime, "build/rime_frost.schema.yaml")
        val ids = store.schemas(listOf("wubi86", "rime_frost"))
        assertEquals(listOf("rime_frost"), ids)
        assertTrue(store.schemas(listOf("wubi86")).isEmpty())
        store.stage(pack)
        store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true })
        val installed = store.installed()
        assertEquals(setOf(pack.id), store.missingDeployments(ids, installed))
        schema.writeText("translator:\n  dictionary: rime_frost\n  packs:\n    - ${pack.dictName}\n")
        assertTrue(store.missingDeployments(ids, installed).isEmpty())
        assertEquals(setOf(pack.id), store.missingDeployments(ids + "other_frost", installed))
        table.writeBytes(tableData(0))
        assertEquals(setOf(pack.id), store.missingDeployments(ids, installed))
        assertTrue(store.missingDeployments(ids, installed.map { it.copy(enabled = false) }).isEmpty())
    }

    @Test fun deploymentRejectsTruncatedEmptyOrIncompleteTables() = withStore { store, _, rime ->
        val pack = preview("原神\tyuan shen\t100\n元神\tyuan shen\t200\n")
        val table = File(rime, "build/${pack.dictName}.table.bin").also { it.parentFile!!.mkdirs() }
        listOf("Rime::Table/4.0".toByteArray(), tableData(0), tableData(1)).forEach { bytes ->
            store.stage(pack)
            fails { store.apply({ table.writeBytes(bytes); true }, { _, _ -> true }) }
            assertTrue(store.installed().isEmpty())
            assertFalse(table.exists())
        }
    }

    @Test fun unrelatedTableAndSourceRemainInPlaceDuringUpdate() = withStore { store, _, rime ->
        val first = preview()
        val second = first.copy(id = "another")
        val table = File(rime, "build/${first.dictName}.table.bin").also { it.parentFile!!.mkdirs() }
        val source = File(rime, "${first.dictName}.dict.yaml")
        val otherTable = File(rime, "build/${second.dictName}.table.bin")
        store.stage(first)
        store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true })
        check(source.setLastModified(1234567000))
        val time = source.lastModified()
        store.stage(second)
        store.apply({
            assertTrue(table.isFile)
            assertEquals(time, source.lastModified())
            otherTable.writeBytes(tableData())
            true
        }, { _, _ -> true })
        assertEquals(2, store.installed().size)
        store.stage(preview("原神\tyuan shen\t200\n"))
        assertEquals(store.installed().map { it.id }, store.pending()!!.map { it.id })
    }

    @Test fun invalidSyllablesBlockPreviewBeforeAnythingIsWritten() = withStore { store, root, _ ->
        val invalid = store.inspectPreview(preview("原神\txyz qqq\t800\n"))
        assertFalse(invalid.canInstall)
        assertTrue(invalid.errors.single().contains("xyz"))
        assertTrue(invalid.errors.single().contains("原神"))
        fails { store.stagePreview(invalid) }
        assertFalse(File(root, "sources").exists())
        assertNull(store.pending())
    }

    @Test fun confirmingAnOldPreviewCannotOverwriteNewerChanges() = withStore { store, _, _ ->
        val pack = preview()
        val first = store.inspectPreview(pack)
        val url = "https://dictionaries.example/manifest.json"
        store.stage(pack, url)
        fails { store.stagePreview(first) }
        val replacing = store.inspectPreview(preview("原神\tyuan shen\t800\n"))
        assertEquals(url, replacing.replaces!!.sourceUrl)
        store.setEnabled(pack.id, false)
        fails { store.stagePreview(replacing) }
        assertFalse(store.pending()!!.single().enabled)
        val disabled = store.inspectPreview(replacing)
        store.stagePreview(disabled)
        assertEquals("", store.pending()!!.single().sourceUrl)
        assertFalse(store.pending()!!.single().enabled)
        val pending = store.inspectPreview(pack)
        store.uninstall(pack.id)
        fails { store.stagePreview(pending) }
        assertTrue(store.pending()!!.isEmpty())
    }

    @Test fun explicitReplacementDetachesOnlyThisPackAndRollbackRestoresSubscription() = withStore { store, _, rime ->
        val url = "https://dictionaries.example/manifest.json"
        val original = preview()
        val table = File(rime, "build/${original.dictName}.table.bin").also { it.parentFile.mkdirs() }
        fun commit() = assertTrue(store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true }))
        store.stage(original, url)
        commit()
        val before = store.installed().single()
        store.stagePreview(store.inspectPreview(original))
        assertNull(store.pending())
        assertEquals(before, store.installed().single())
        val local = preview("原神\tyuan shen\t800\n").copy(version = original.version)
        store.stagePreview(store.inspectPreview(local))
        commit()
        assertEquals("", store.installed().single().sourceUrl)
        assertEquals(local.packageHash, store.installed().single().packageHash)
        store.rollback()
        commit()
        assertEquals(before, store.installed().single())
    }

    @Test fun unchangedLocalReimportAfterRollbackPreservesTheOtherSnapshot() = withStore { store, _, rime ->
        val first = preview()
        val second = preview("原神\tyuan shen\t800\n")
        val table = File(rime, "build/${first.dictName}.table.bin").also { it.parentFile.mkdirs() }
        fun commit() = assertTrue(store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true }))
        store.stage(first)
        commit()
        store.stage(second)
        commit()
        val saved = store.installed()
        store.rollback()
        commit()
        val history = store.history()
        for (same in listOf(first, first.copy(packageHash = "0".repeat(64)))) {
            val duplicate = store.inspectPreview(same)
            assertTrue(duplicate.unchanged)
            store.stagePreview(duplicate)
            assertNull(store.pending())
            assertEquals(history, store.history())
        }
        assertFalse(store.inspectPreview(second).unchanged)
        store.rollback()
        commit()
        assertEquals(saved, store.installed())
    }

    @Test fun downloadCannotUndoUninstallDisableOrRollback() = withStore { store, root, rime ->
        val url = "https://dictionaries.example/manifest.json"
        val old = preview()
        val next = preview("原神\tyuan shen\t800\n")
        val table = File(rime, "build/${old.dictName}.table.bin").also { it.parentFile.mkdirs() }
        fun commit() {
            assertTrue(store.apply({ table.writeBytes(tableData()); true }, { _, _ -> true }))
        }
        store.stageDownload(old, url, null)
        commit()
        val expected = store.installed().single()
        store.uninstall(old.id)
        fails { store.stageDownload(next, url, expected) }
        assertTrue(store.pending()!!.isEmpty())
        store.stage(old, url)
        store.setEnabled(old.id, false)
        fails { store.stageDownload(next, url, expected) }
        assertFalse(store.pending()!!.single().enabled)
        store.setEnabled(old.id, true)
        store.stageDownload(next, url, expected)
        commit()
        val latest = store.installed().single()
        store.rollback()
        fails { store.stageDownload(next, url, latest) }
        commit()
        val restored = DictionaryPackStore(root, rime).installed().single()
        assertEquals(expected.copy(skippedVersion = next.version, skippedHash = next.packageHash), restored)
        store.stagePreview(store.inspectPreview(old))
        assertNull(store.pending())
        assertEquals(restored, store.installed().single())
        store.stageDownload(next, url, restored)
        commit()
        assertEquals(latest, store.installed().single())
    }

    @Test fun restoredSourceWithItsOwnDigestCannotInjectAnImportTable() = withStore { store, root, rime ->
        val pack = preview()
        store.stage(pack)
        val pending = File(root, "pending.json")
        val state = JSONObject(pending.readText())
        val bytes = pack.source().replace("sort: by_weight", "import_tables: [other]").toByteArray()
        val hash = DictionaryPackFormat.sha256(bytes)
        File(root, "sources/$hash.dict.yaml").writeBytes(bytes)
        state.getJSONArray("packs").getJSONObject(0).put("hash", hash)
        pending.writeText(state.toString())
        fails { store.apply({ throw AssertionError("不能执行部署") }, { _, _ -> true }) }
        assertFalse(File(rime, "${pack.dictName}.dict.yaml").exists())
        File(root, "installed.json").writeText(state.toString())
        fails { store.reconcile(listOf("rime_frost")) }
        assertFalse(File(rime, "${pack.dictName}.dict.yaml").exists())
    }

    @Test fun forgedBackupNeverCreatesFilesOutsideTheManagedFolder() = withStore { store, root, rime ->
        val pack = preview()
        store.stage(pack)
        val state = JSONObject(File(root, "pending.json").readText())
        state.getJSONArray("packs").getJSONObject(0).put("id", "../unsafe").put("hash", "../forged")
        File(root, "installed.json").writeText(state.toString())
        fails { store.reconcile(listOf("rime_frost")) }
        assertFalse(File(rime, "rime_frost.custom.yaml").exists())
    }

    private fun withStore(block: (DictionaryPackStore, java.io.File, java.io.File) -> Unit) {
        val temp = Files.createTempDirectory("xime-pack-test").toFile()
        try {
            val rime = java.io.File(temp, "rime").also { it.mkdirs() }
            java.io.File(rime, "rime_frost.schema.yaml").writeText("schema:\n  schema_id: rime_frost\ntranslator:\n  dictionary: rime_frost\n")
            java.io.File(rime, "rime_frost.dict.yaml").writeText("---\nname: rime_frost\n...\n原神\tyuan shen\n")
            val root = java.io.File(temp, "packs")
            block(DictionaryPackStore(root, rime), root, rime)
        } finally { temp.deleteRecursively() }
    }
}

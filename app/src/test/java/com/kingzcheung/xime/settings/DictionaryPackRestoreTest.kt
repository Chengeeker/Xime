package com.kingzcheung.xime.settings

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DictionaryPackRestoreTest {
    @get:Rule val temp = TemporaryFolder()

    private class Device(val files: File) {
        val root = File(files, "dictionary-packs")
        val rime = File(files, "rime").apply { mkdirs() }
        val store = DictionaryPackStore(root, rime)
        val installed = File(root, "installed.json")
        val previous = File(root, "previous/state.json")
        val custom = File(rime, "rime_frost.custom.yaml")

        init {
            File(rime, "rime_frost.schema.yaml").writeText("schema:\n  schema_id: rime_frost\ntranslator:\n  dictionary: rime_frost\n")
            File(rime, "rime_frost.dict.yaml").writeText("---\nname: rime_frost\n...\n原神\tyuan shen\n")
        }

        fun install(weight: Int, filename: String = "测试.tsv", sourceUrl: String = "") {
            val pack = DictionaryPackFormat.parse("原神\tyuan shen\t$weight\n".toByteArray(), filename)
            store.stage(pack, sourceUrl)
            val table = File(rime, "build/${pack.dictName}.table.bin")
            check(store.apply({
                table.parentFile!!.mkdirs()
                table.writeBytes(ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).apply {
                    put("Rime::Table/4.0".toByteArray())
                    putInt(0x28, 1)
                }.array())
                true
            }, { _, _ -> true }))
        }

        fun archive(edit: (String, ByteArray) -> ByteArray? = { _, data -> data }): ByteArray =
            ByteArrayOutputStream().also { out -> writeArchive(out, edit) }.toByteArray()

        private fun writeArchive(out: ByteArrayOutputStream, edit: (String, ByteArray) -> ByteArray?) {
            ZipOutputStream(out).use { zip ->
                fun add(name: String, bytes: ByteArray) {
                    val edited = edit(name, bytes) ?: return
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(edited)
                    zip.closeEntry()
                }
                val pack = store.installed().single()
                for (path in listOf("installed.json", "sources/${pack.hash}.dict.yaml", "notices/${pack.noticeHash}.json")) {
                    add("_xime_backup/dictionary-packs/$path", File(root, path).readBytes())
                }
                add("${pack.dictName}.dict.yaml", File(rime, "${pack.dictName}.dict.yaml").readBytes())
                add("rime_frost.custom.yaml", custom.readBytes())
                add("_xime_backup/dictionary_updates.json", "{}".toByteArray())
            }
        }

        fun fingerprint() = files.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(files).invariantSeparatorsPath to DictionaryPackFormat.sha256(it.readBytes())
        }

        fun restore(bytes: ByteArray, prefs: (String, ByteArray) -> Unit = { _, _ -> }) =
            BackupManager.restoreArchive(files, prefs, bytes)
    }

    private fun device(name: String, vararg weights: Int) =
        Device(temp.newFolder(name)).also { device -> weights.forEach { device.install(it) } }

    private fun archiveOf(vararg entries: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun mixedDevice(): Device = device("mixed", 100).also { here ->
        val url = "https://local.example/manifest.json"
        here.install(400, "本机.tsv", url)
        here.install(500, "本机.tsv", url)
        val state = JSONObject(here.installed.readText())
        state.getJSONArray("packs").getJSONObject(1).put("enabled", false)
            .put("skippedVersion", "next").put("skippedHash", "a".repeat(64)).put("future", 7)
        here.installed.writeText(state.toString())
    }

    @Test fun mixedRestoreKeepsLocalOnlyMetadataAndRollbackOnlyChangesItsOwnVersion() {
        val here = mixedDevice()
        val local = here.store.installed().last()
        val old = JSONObject(here.previous.readText()).getJSONArray("packs").getJSONObject(1)
        val incoming = device("other", 300)
        val updated = incoming.store.installed().single()
        val source = File(here.root, "sources/${local.hash}.dict.yaml")
        val notice = File(here.root, "notices/${local.noticeHash}.json")
        val actual = File(here.rime, "${local.dictName}.dict.yaml")
        val before = listOf(source, notice, actual).map { it.readText() }
        val history = here.store.history() + incoming.store.history()
        val success = maxOf(here.store.lastSuccess(), incoming.store.lastSuccess())
        here.restore(incoming.archive()).getOrThrow()
        assertTrue(here.store.history().containsAll(history))
        assertTrue(here.store.history().first().contains("保留本机 1 个词库"))
        assertEquals(success, here.store.lastSuccess())
        assertEquals(listOf(updated, local), here.store.installed())
        assertEquals(7, JSONObject(here.installed.readText()).getJSONArray("packs").getJSONObject(1).getInt("future"))
        assertEquals(before, listOf(source, notice, actual).map { it.readText() })
        assertTrue(here.store.canRollback())
        here.store.rollback()
        val rolled = here.store.pending()!!
        assertEquals(updated, rolled.first())
        assertEquals(old.getString("hash"), rolled.last().hash)
        assertEquals(local.version, rolled.last().skippedVersion)
        assertEquals(local.packageHash, rolled.last().skippedHash)
    }

    @Test fun replacingALaterPackDoesNotReorderTheOthers() {
        val here = device("local")
        here.install(101, "优先.tsv")
        here.install(102)
        here.install(103, "词库.tsv")
        val before = here.store.installed()
        val remote = device("other", 500)
        here.restore(remote.archive()).getOrThrow()
        assertEquals(listOf(before.first(), remote.store.installed().single(), before.last()), here.store.installed())
        here.store.reconcile(listOf("rime_frost"))
        val text = here.custom.readText()
        for (name in before.map { it.dictName }) assertTrue(text.contains(name))
        assertTrue(text.indexOf(before.first().dictName) < text.indexOf(before[1].dictName))
    }

    @Test fun mixedFailureRestoresEveryFileIncludingGeneratedRollbackState() {
        val here = mixedDevice()
        val incoming = device("other", 300)
        val before = here.fingerprint()
        val previous = here.previous.readText()
        val failure = here.restore(incoming.archive()) { _, _ ->
            assertNotEquals(previous, here.previous.readText())
            assertEquals(2, here.store.installed().size)
            error("mixed failure")
        }.exceptionOrNull()
        assertEquals("mixed failure", failure?.message)
        assertEquals(before, here.fingerprint())
    }

    @Test fun retainedPacksCannotBeCorruptedThroughUndeclaredLiveOrOverlayEntries() {
        val here = mixedDevice()
        val local = here.store.installed().last()
        val name = "${local.dictName}.dict.yaml"
        val before = here.fingerprint()
        for (path in listOf(name, "_xime_backup/scheme-overlay/frost/$name",
            "_xime_backup/dictionary-packs/sources/${local.hash}.dict.yaml",
            "_xime_backup/dictionary-packs/notices/${local.noticeHash}.json")) {
            val archive = archiveOf("_xime_backup/dictionary-packs/installed.json" to """{"packs":[]}""", path to "wrong")
            assertTrue(path, here.restore(archive).isFailure)
            assertEquals(before, here.fingerprint())
        }
        File(here.root, "sources/${local.hash}.dict.yaml").writeText("损坏")
        val damaged = here.fingerprint()
        assertTrue(here.restore(device("incoming", 300).archive()).isFailure)
        assertEquals(damaged, here.fingerprint())
    }

    @Test fun unmanagedFileAbsentFromBothListsIsStillProtected() {
        val here = device("local", 100)
        val ownedByUser = File(here.rime, "xime_pack_personal.dict.yaml")
        ownedByUser.writeText("自备词库")
        val before = here.fingerprint()
        for (path in listOf(ownedByUser.name, "_xime_backup/scheme-overlay/frost/${ownedByUser.name}")) {
            assertTrue(here.restore(archiveOf(path to "另一份文件")).isFailure)
            assertEquals(before, here.fingerprint())
        }
    }

    @Test fun mergingMoreThanThirtyTwoIdsFailsBeforeChangingAnything() {
        val here = device("here", 100)
        val pack = here.store.installed().single()
        val incoming = JSONObject().put("packs", JSONArray((1..32).map { pack.copy(id = "backup_$it").json() }))
        val before = here.fingerprint()
        val failure = here.restore(archiveOf("_xime_backup/dictionary-packs/installed.json" to incoming.toString()))
        assertTrue(failure.exceptionOrNull()?.message.orEmpty().contains("32"))
        assertEquals(before, here.fingerprint())
    }

    @Test fun ordinaryLegacySettingsAndUserSnapshotDoNotConflictWithPending() {
        val here = device("here", 100)
        here.store.uninstall(here.store.installed().single().id)
        val before = here.fingerprint()
        val snapshot = "sync/test/rime_frost.userdb.txt"
        val incoming = archiveOf("_xime_backup/settings.json" to "{}", snapshot to "测试快照")
        val names = mutableListOf<String>()
        here.restore(incoming) { name, _ -> names += name }.getOrThrow()
        assertEquals(listOf("kime_settings"), names)
        assertEquals("测试快照", File(here.rime, snapshot).readText())
        assertEquals(before, here.fingerprint() - "rime/$snapshot")
        assertTrue(here.store.pending()!!.isEmpty())
        for (path in listOf("rime_frost.schema.yaml", "rime_frost.custom.yaml",
            "_xime_backup/scheme-overlay/frost/rime_frost.schema.yaml", "xime_pack_other.dict.yaml")) {
            val rejected = here.restore(archiveOf(path to "test"))
            assertTrue(path, rejected.exceptionOrNull()?.message.orEmpty().contains("待部署"))
        }
    }

    @Test fun mergeOnlyRetainsActiveCatalogsOfLocalOnlyPacks() {
        val retained = "https://local.example/manifest.json"
        val removed = "https://removed.example/manifest.json"
        val unrelated = "https://unrelated.example/manifest.json"
        val other = "https://other.example/manifest.json"
        fun data(urls: List<String>) = JSONObject().put("subscriptions",
            JSONObject().put("t", "s").put("v", JSONArray(urls).toString())).toString().toByteArray()
        val merged = BackupManager.mergePackSubscriptions(data(listOf(other, removed)),
            setOf(retained, removed), listOf(retained, unrelated))
        val urls = JSONObject(String(merged)).getJSONObject("subscriptions").getString("v")
        assertEquals(JSONArray(listOf(other, retained)).toString(), urls)
        assertTrue(runCatching {
            BackupManager.mergePackSubscriptions(data((1..8).map { "https://backup$it.example/index.json" }),
                setOf(retained), listOf(retained))
        }.isFailure)
    }

    @Test fun invalidBackupSubscriptionFailsBeforeAnyFileOrPreferenceIsWritten() {
        val here = device("local", 100)
        val other = device("other", 300)
        val before = here.fingerprint()
        for (url in listOf("http://other.example/catalog", "https://user@other.example/catalog", "https://127.0.0.1/")) {
            val data = JSONObject().put("subscriptions", JSONObject().put("t", "s")
                .put("v", JSONArray(listOf(url)).toString())).toString().toByteArray()
            val archive = other.archive { name, bytes -> if (name.endsWith("/dictionary_updates.json")) data else bytes }
            var writes = 0
            assertTrue(here.restore(archive) { _, _ -> writes++ }.isFailure)
            assertEquals(0, writes)
            assertEquals(before, here.fingerprint())
        }
    }

    @Test fun queuedUninstallCannotWipeRestoredPackOnNextStartup() {
        val here = device("local", 100)
        val incoming = device("other", 300).archive()
        here.store.uninstall(here.store.installed().single().id)
        val before = here.fingerprint()
        var prefs = 0
        val result = here.restore(incoming) { _, _ -> prefs++ }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("待部署"))
        assertEquals(0, prefs)
        assertEquals(before, here.fingerprint())
        assertTrue(here.store.pending()!!.isEmpty())
    }

    @Test fun interruptedAndIncompleteTransactionsArePreservedBeforeAnyWrite() {
        val incoming = device("other", 300).archive()
        for (phase in listOf("before-journal", "uncommitted", "committed")) {
            val here = device(phase, 100)
            val tx = File(here.root, "transaction").apply { mkdirs() }
            File(tx, "state.json").writeBytes(here.installed.readBytes())
            if (phase != "before-journal") {
                File(tx, "journal.json").writeText("""{"files":[],"committed":${phase == "committed"}}""")
            }
            val before = here.fingerprint()
            val result = here.restore(incoming) { _, _ -> fail("不应写设置") }
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("事务"))
            assertEquals(before, here.fingerprint())
        }
    }

    @Test fun staleRollbackIsUnavailableButOriginalSnapshotIsPreserved() {
        val here = device("local", 100, 200)
        val remote = device("other", 300)
        val old = here.previous.readBytes()
        assertTrue(here.store.canRollback())
        here.restore(remote.archive()).getOrThrow()
        assertEquals(remote.store.installed(), here.store.installed())
        assertArrayEquals(old, here.previous.readBytes())
        assertFalse(here.store.canRollback())
        assertTrue(runCatching { here.store.rollback() }.isFailure)
        assertNull(here.store.pending())
        here.install(400)
        assertTrue(here.store.canRollback())
        here.store.rollback()
        assertEquals(remote.store.installed(), here.store.pending())
    }

    @Test fun sameInstallationKeepsTheExistingRollback() {
        val here = device("local", 100, 200)
        val old = here.previous.readBytes()
        val archive = temp.newFile("duplicate.zip").apply { writeBytes(here.archive()) }
        BackupManager.restoreArchive(here.files, { _, _ -> }, archive).getOrThrow()
        assertArrayEquals(old, here.previous.readBytes())
        assertTrue(here.store.canRollback())
        here.store.rollback()
        assertEquals(1, here.store.pending()!!.size)
    }

    @Test fun failedRestoreDoesNotInvalidatePreviousOrAlterOtherFiles() {
        val here = device("local", 100, 200)
        val incoming = device("other", 300).archive()
        val before = here.fingerprint()
        val failure = here.restore(incoming) { _, _ ->
            assertFalse(here.store.canRollback())
            error("simulated prefs failure")
        }.exceptionOrNull()
        assertEquals("simulated prefs failure", failure?.message)
        assertTrue(here.store.canRollback())
        assertEquals(before, here.fingerprint())
        assertNull(here.store.pending())
    }

    @Test fun interruptedDeployCannotOverwriteAcceptedRestoreOnReopen() {
        val here = device("local", 100, 200)
        val remote = device("other", 300)
        val original = here.store.installed()
        here.store.uninstall(original.single().id)
        val killed = AssertionError("模拟进程中断")
        assertSame(killed, runCatching {
            here.store.apply({ throw killed }, { _, _ -> false })
        }.exceptionOrNull())
        val interrupted = here.fingerprint()
        val result = here.restore(remote.archive()) { _, _ -> fail("中断事务不得写设置") }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("事务"))
        assertEquals(interrupted, here.fingerprint())
        val restart = DictionaryPackStore(here.root, here.rime)
        restart.recover()
        assertEquals(original, restart.installed())
        assertNull(restart.pending())
        here.restore(remote.archive()).getOrThrow()
        val reopened = DictionaryPackStore(here.root, here.rime)
        reopened.recover()
        assertFalse(reopened.canRollback())
        assertNull(reopened.pending())
        assertEquals(remote.store.installed(), reopened.installed())
    }

    @Test fun inconsistentBackupCannotOverwriteLocalStateOrRollback() {
        val here = device("local", 100, 200)
        val remote = device("other", 300)
        val before = here.fingerprint()
        for (kind in listOf("sources/", "notices/", "installed.json", "xime_pack_")) {
            val incomplete = remote.archive { name, bytes -> if (kind in name) null else bytes }
            val changed = remote.archive { name, bytes -> if (kind in name) "damaged".toByteArray() else bytes }
            for ((mode, archive) in listOf("missing" to incomplete, "damaged" to changed)) {
                assertTrue("$mode $kind", here.restore(archive) { _, _ -> fail("$mode $kind 不应写设置") }.isFailure)
                assertEquals(before, here.fingerprint())
            }
        }
    }

    @Test fun externalLiveFileCannotBeOverwrittenByBackup() {
        val remote = device("other", 300)
        for (here in listOf(device("unmanaged"), device("owned", 100, 200))) {
            val name = remote.store.installed().single().dictName + ".dict.yaml"
            File(here.rime, name).writeText("用户手动编辑")
            val before = here.fingerprint()
            assertTrue(here.restore(remote.archive()) { _, _ -> fail("不应写设置") }.isFailure)
            assertEquals(before, here.fingerprint())
        }
    }

    @Test fun busyPackMutationRefusesWithoutBlockingOrLeakingLock() {
        val here = device("local", 100)
        val remote = device("other", 300)
        val before = here.fingerprint()
        DictionaryPackManager.withBackupRestoreLock {
            val result = here.restore(remote.archive()) { _, _ -> fail("不应写设置") }
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("正在处理"))
        }
        assertEquals(before, here.fingerprint())
        here.restore(remote.archive()).getOrThrow()
        assertEquals(remote.store.installed(), here.store.installed())
    }

    @Test fun preferencesWithoutDictionaryOrRimeFilesCanStillBeRestored() {
        val here = device("local", 100)
        here.store.uninstall(here.store.installed().single().id)
        val config = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("_xime_backup/plugin_configs/only.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
        }
        var restored = ""
        here.restore(config.toByteArray()) { name, _ -> restored = name }.getOrThrow()
        assertEquals("plugin_cfg_only", restored)
        assertTrue(here.store.pending()!!.isEmpty())
    }
}

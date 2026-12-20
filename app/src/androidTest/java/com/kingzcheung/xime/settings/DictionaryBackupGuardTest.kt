package com.kingzcheung.xime.settings

import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.rime.RimeConfigHelper
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 在一次性模拟器的独立缓存目录内验证磁盘事务，配置恢复器只计数。 */
class DictionaryBackupGuardTest {
    @Test fun restoreAroundInterruptedDeployment() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val phase = InstrumentationRegistry.getArguments().getString("ximeDictionaryLab")
        assumeTrue(phase == "backup" && Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(File(context.filesDir, "xime-dictionary-lab").isFile)
        val deadline = SystemClock.elapsedRealtime() + 300_000
        while (!RimeConfigHelper.startupCheckDone && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100)
        }
        check(RimeConfigHelper.startupCheckDone)
        fun ime() = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val originalIme = ime()
        val lab = Files.createTempDirectory(context.cacheDir.toPath(), "backup-guard-").toFile()
        try {
            val files = File(lab, "files")
            val root = File(files, "dictionary-packs")
            val rime = File(files, "rime").apply { check(mkdirs()) }
            fun reopen() = DictionaryPackStore(root, rime)
            fun fingerprints() = files.walkTopDown().filter(File::isFile).associate {
                it.relativeTo(files).path to DictionaryPackFormat.sha256(it.readBytes())
            }
            File(rime, "rime_frost.schema.yaml").writeText("schema:\n  schema_id: rime_frost\ntranslator:\n  dictionary: rime_frost\n")
            File(rime, "rime_frost.dict.yaml").writeText("---\nname: rime_frost\n...\n原神\tyuan shen\n")
            val preview = DictionaryPackFormat.parse("原神\tyuan shen\t300\n".toByteArray(), "测试.tsv")
            val source = preview.source().toByteArray()
            val pack = InstalledDictionaryPack(preview.id, preview.name, preview.version, true,
                DictionaryPackFormat.sha256(source), 1)
            val installed = org.json.JSONObject().put("packs", org.json.JSONArray().put(pack.json())).toString()
            val backup = File(lab, "synthetic.zip")
            ZipOutputStream(backup.outputStream()).use { out ->
                fun add(path: String, bytes: ByteArray) {
                    out.putNextEntry(ZipEntry(path))
                    out.write(bytes)
                    out.closeEntry()
                }
                add("_xime_backup/dictionary-packs/installed.json", installed.toByteArray())
                add("_xime_backup/dictionary-packs/sources/${pack.hash}.dict.yaml", source)
                add("${pack.dictName}.dict.yaml", source)
                add("_xime_backup/dictionary_updates.json", "{}".toByteArray())
            }
            var prefs = 0
            fun restore() = BackupManager.restoreArchive(files, { _, _ -> prefs++ }, backup)
            val store = reopen()
            store.stage(preview)
            fun rejected(reason: String) {
                val before = fingerprints()
                val failure = restore().exceptionOrNull()
                assertTrue(failure?.message, failure?.message.orEmpty().contains(reason))
                assertEquals(0, prefs)
                assertEquals(before, fingerprints())
            }
            rejected("待部署")
            val interrupted = AssertionError("模拟部署中断")
            assertSame(interrupted, runCatching {
                store.apply({ throw interrupted }, { _, _ -> false })
            }.exceptionOrNull())
            rejected("事务")
            reopen().recover()
            assertNull(reopen().pending())
            val old = File(root, "previous/state.json")
            check(old.parentFile!!.mkdirs())
            old.writeText("""{"packs":[]}""")
            val before = fingerprints()
            val failed = BackupManager.restoreArchive(files, { _, _ -> error("模拟设置写入失败") }, backup)
            assertEquals("模拟设置写入失败", failed.exceptionOrNull()?.message)
            assertEquals(before, fingerprints())
            assertTrue(reopen().canRollback())
            restore().getOrThrow()
            val after = reopen()
            after.recover()
            assertEquals(1, prefs)
            assertNull(after.pending())
            assertFalse(after.canRollback())
            assertTrue(old.isFile)
            assertEquals(listOf(pack), after.installed())
            assertArrayEquals(source, File(rime, "${pack.dictName}.dict.yaml").readBytes())
        } finally {
            check(lab.canonicalFile.parentFile == context.cacheDir.canonicalFile && lab.name.startsWith("backup-guard-"))
            lab.deleteRecursively()
            assertTrue("测试期间系统输入法发生变化", originalIme == ime())
        }
    }
}

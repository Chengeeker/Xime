package com.kingzcheung.xime.rime

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import com.kingzcheung.xime.settings.ManagedDictionaryPackPatch
import com.kingzcheung.xime.settings.PersonalDictManager
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class FrostCorrectionUpgradeTest {
    @get:Rule val temp = TemporaryFolder()

    private val full = "rime_frost.schema.yaml"
    private val oldHash = "9634a44de69488ac020d8c377368b6e493d572d8bd2e68a94bc4236fbefbebdb"
    private val oldRevision = "f1bc68b308adcca916c51bcaad25a267876e6efe-cn-en-1-mix-2"
    private val key = "rime_frost_assets_revision"
    private val ids = listOf("rime_frost", "rime_frost_double_pinyin_flypy", "rime_frost_mixed_flypy")
    private val source = ids.associate { id ->
        val name = "$id.schema.yaml"
        val file = sequenceOf("app/src/main", "src/main").map { File(it, "assets/rime-frost/$name") }.first { it.isFile }
        name to file.readText().replace("\r\n", "\n")
    }
    private val current = source.getValue(full)
    private val old = current.replace("    - correction_translator\n", "")
        .replace(Regex("""(?s)# Xime [^\n]*\ncorrection:\n.*?\n\n(?=grammar:)"""), "")
    private val managed = """  # >>> xime:correction
  "engine/translators/@before 0": correction_translator
  "correction/enable": true
  "correction/mode": append
  "correction/lambda": 1.0
  "correction/margin": 1.0
  "correction/max_candidates": 3
  "correction/min_code_length": 2
  "correction/patch_version": 2
  "correction_translator/dictionary": rime_frost
  # <<< xime:correction
"""

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun trackedUpgrade() = upgrade(oldHash)
    @Test fun missingManifest() = upgrade(null)
    @Test fun restoredOldSchemaWithNewerManifest() = upgrade(hash(current))
    @Test fun preserveEditedSource() = upgrade(oldHash, edited = true)
    @Test fun removeOnlyExactLegacyInjection() = upgrade(oldHash, block = managed)
    @Test fun preserveEditedInjection() = upgrade(oldHash, block = managed.replace("margin\": 1.0", "margin\": 1.5"))

    @Test fun legacyCorrectionBesideManagedPhrasesAndSmartPacks() {
        val dir = temp.newFolder()
        val file = dir.resolve("rime_frost.custom.yaml")
        PersonalDictManager.applyCustomPhraseTranslator(dir, "rime_frost", "rime_frost_custom_phrase")
        val phrase = file.readText().removePrefix("patch:\n")
        val packs = ManagedDictionaryPackPatch.merge("patch:\n", listOf("xime_pack_demo")).removePrefix("patch:\n")
        upgrade(oldHash, block = managed, custom = phrase + packs, removeLegacy = true)
        upgrade(oldHash, prefix = phrase, block = managed, custom = packs, removeLegacy = true)
        upgrade(oldHash, prefix = phrase, block = managed, custom = packs + "  \"engine/translators\": [script_translator]\n")
        upgrade(oldHash, prefix = phrase.replace("initial_quality: 99", "initial_quality: 55"), block = managed, custom = packs)
    }

    @Test fun preserveManualTranslators() = upgrade(
        oldHash, block = managed, custom = "  \"engine/translators\": [script_translator]\n",
    )
    @Test fun preserveOtherKeyWithPatchSuffix() = upgrade(oldHash, block = managed, header = "mypatch:")
    @Test fun preserveNestedPatch() = upgrade(oldHash, block = managed, header = "other:\n  patch:")
    @Test fun preserveCommentWhenPatchBecomesEmpty() = upgrade(oldHash, block = managed, empty = true)
    @Test fun preserveLegacyBlockForEditedSchema() = upgrade(oldHash, edited = true, block = managed)

    private fun upgrade(
        previous: String?, edited: Boolean = false, block: String = "",
        header: String = "patch:", empty: Boolean = false, custom: String? = null,
        prefix: String = "", removeLegacy: Boolean = custom == null,
    ) {
        assertEquals("3.7.2 全拼模板不匹配", oldHash, hash(old))
        val root = temp.newFolder()
        val dir = root.resolve("rime").apply { mkdirs() }
        val build = dir.resolve("build").apply { mkdirs() }
        val manifest = root.resolve("rime_frost_assets.properties")
        if (previous != null) manifest.writeText("$full=$previous\n")
        val original = if (edited) "$old# 用户保留\n" else old
        val head = "# 自定义\n$header\n$prefix"
        val tail = custom ?: if (empty) "  # 手写注释\n" else "  \"translator/packs/+\": [xime_pack_demo]\n\n  # 手写注释\n  \"menu/page_size\": 12\n"
        for (id in ids) {
            val name = "$id.schema.yaml"
            dir.resolve(name).writeText(if (name == full) original else source.getValue(name))
            dir.resolve("$id.custom.yaml").writeText(head + block + tail)
            build.resolve(name).writeText("old compiled $id")
            build.resolve("$id.prism.bin").writeText("old prism $id")
        }
        val preserved = listOf("build/rime_frost.table.bin", "build/xime_pack_demo.table.bin",
            "rime_frost.userdb/fixture", "xime.custom.yaml", "default.custom.yaml")
        for (path in preserved) {
            dir.resolve(path).apply { parentFile!!.mkdirs() }.writeText("# $path\n")
        }

        var revision = oldRevision
        val prefs = mock<SharedPreferences>()
        val editor = mock<SharedPreferences.Editor>()
        whenever(prefs.getString(key, "")).thenAnswer { revision }
        whenever(prefs.edit()).thenReturn(editor)
        whenever(editor.putString(key, RimeConfigHelper.RIME_FROST_BUNDLE_REVISION)).thenReturn(editor)
        doAnswer { revision = RimeConfigHelper.RIME_FROST_BUNDLE_REVISION; null }.whenever(editor).apply()
        val assets = mock<AssetManager>()
        whenever(assets.list("rime-frost")).thenReturn(source.keys.toTypedArray())
        for ((name, body) in source) {
            whenever(assets.list("rime-frost/$name")).thenReturn(emptyArray())
            whenever(assets.open("rime-frost/$name")).thenAnswer { body.byteInputStream() }
        }
        val context = mock<Context>()
        whenever(context.filesDir).thenReturn(root)
        whenever(context.assets).thenReturn(assets)
        whenever(context.getSharedPreferences("kime_settings", Context.MODE_PRIVATE)).thenReturn(prefs)

        assertTrue(RimeConfigHelper.syncRimeFrostAssets(context, dir))
        assertEquals(RimeConfigHelper.RIME_FROST_BUNDLE_REVISION, revision)
        val hashes = Properties().apply { manifest.inputStream().use { load(it) } }
        assertEquals(if (edited) null else hash(current), hashes.getProperty(full))
        for (id in ids) {
            val name = "$id.schema.yaml"
            val changed = name == full && !edited
            assertEquals(if (name == full && edited) original else source.getValue(name), dir.resolve(name).readText())
            val remove = removeLegacy && block == managed && header == "patch:" && !(name == full && edited)
            val actual = dir.resolve("$id.custom.yaml").readText()
            assertEquals(head + (if (remove) "" else block) + tail, actual)
            if (empty) {
                val merged = ManagedDictionaryPackPatch.merge(actual, listOf("xime_pack_demo"))
                assertTrue(merged.contains("xime_pack_demo"))
                assertTrue(merged.contains("# 手写注释"))
            }
            assertEquals(id, !(changed || remove), build.resolve(name).exists())
            if (changed) assertFalse(build.resolve("$id.prism.bin").exists())
            if (!changed && !remove) assertEquals("old prism $id", build.resolve("$id.prism.bin").readText())
        }
        for (path in preserved) assertEquals("# $path\n", dir.resolve(path).readText())

        // 模拟部署后再次启动，避免文件系统的时间戳粒度掩盖同内容写回。
        for (id in ids) {
            build.resolve("$id.schema.yaml").writeText("new compiled $id")
            build.resolve("$id.prism.bin").writeText("new prism $id")
        }
        fun snapshot() = root.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(root).path to (it.lastModified() to hash(it.readText()))
        }
        root.walkTopDown().filter { it.isFile }.forEach { assertTrue(it.setLastModified(1_600_000_000_000L)) }
        val before = snapshot()
        assertFalse(RimeConfigHelper.syncRimeFrostAssets(context, dir))
        assertEquals(before, snapshot())
    }
}

package com.kingzcheung.xime.settings

import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlScalar
import com.kingzcheung.xime.dictionary.ImportedDictManager
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FrostPackIntegrationTest {
    private val frost = File("src/main/assets/rime-frost")
    private val schemas = listOf("rime_frost", "rime_frost_double_pinyin_flypy", "rime_frost_mixed_flypy")
    private val smart = listOf("xime_pack_genshin", "xime_pack_hotwords")
    private val imported = listOf("xime_import_abcdef12")
    private val custom = "patch:\n  menu/page_size: 9\n  \"translator/packs/+\":\n    - my_dict # 用户保留\n"

    @Test fun shippedFrostSchemasUseTheMainScriptTranslatorEvenWithAuxiliaryLookup() {
        assertEquals(schemas, DictionaryPackStore(File("build/unused"), frost).schemas())
        schemas.forEach { id ->
            val text = File(frost, "$id.schema.yaml").readText()
            assertTrue(id, ImportedDictManager.isPinyinSchema(id, text))
            assertEquals(ImportedDictManager.TranslatorInfo("script_translator", "translator"),
                ImportedDictManager.parseMainTranslator(text))
        }
        assertFalse(ImportedDictManager.isPinyinSchema("wubi", "engine:\n  translators:\n    - table_translator\n    - script_translator@reverse"))
    }

    @Test fun smartFirstThenImportedKeepsBothAndUnmanagedPacks() {
        val first = ManagedDictionaryPackPatch.merge(custom, smart)
        val both = ordinary(first, imported)
        assertPacks(both, listOf("my_dict") + imported + smart)
        assertEquals(both, ordinary(both, imported))
        assertEquals(both, ManagedDictionaryPackPatch.merge(both, smart))
        assertEquals(first, ordinary(both, emptyList()))
    }

    @Test fun importedFirstThenSmartKeepsBothAfterRebuildAndSwitchOff() {
        val first = ordinary(custom, imported)
        val both = ManagedDictionaryPackPatch.merge(first, smart)
        assertPacks(ordinary(both, imported), listOf("my_dict") + imported + smart)
        assertEquals(first, ManagedDictionaryPackPatch.merge(both, emptyList()))
        assertEquals(custom, ordinary(first, emptyList()))
    }

    @Test fun olderSmartWriterMovedImportedEndBeforeItems() {
        // 旧版智能词库重写列表时把原块尾当普通注释移到首项之前。
        val legacy = """patch:
  # >>> xime-imported-dicts
  "translator/packs/+":
  # <<< xime-imported-dicts
    - "my_dict"
    - "xime_import_abcdef12"
    # xime-dictionaries:begin
    - "xime_pack_genshin"
    # xime-dictionaries:end
  menu/page_size: 9  # 用户保留
"""
        val next = ManagedDictionaryPackPatch.merge(legacy, smart)
        assertPacks(next, listOf("my_dict") + imported + smart)
        assertPacks(ordinary(next, emptyList()), listOf("my_dict") + smart)
        assertEquals(next, ordinary(legacy, imported).let { ManagedDictionaryPackPatch.merge(it, smart) })
    }

    @Test fun olderOrdinaryWriterAdoptedSmartAndUnmanagedEntries() {
        val legacy = """patch:
  # >>> xime-imported-dicts
  "translator/packs/+":
    - my_dict
    - xime_pack_genshin
    - xime_import_abcdef12
  # <<< xime-imported-dicts
  # xime-dictionaries:begin
  # xime-dictionaries:end
  menu/page_size: 9  # 用户保留
"""
        val next = ordinary(legacy, imported)
        assertPacks(next, listOf("my_dict") + imported + smart.take(1))
        assertPacks(ManagedDictionaryPackPatch.merge(next, emptyList()), listOf("my_dict") + imported)
    }

    @Test fun correctionAndUserSettingsSurviveEmptyPatchNestedBlocksAndCrlf() {
        val correction = "  # >>> xime:correction\n  \"correction/enable\": true\n  # <<< xime:correction\n"
        val original = ("patch:\n" + correction + "  menu/page_size: 9  # 用户保留\n").replace("\n", "\r\n")
        val nested = original + ("  # >>> xime-imported-dicts\n  \"translator/packs/+\":\n" +
            "    - xime_import_abcdef12\n    # xime-dictionaries:begin\n    - \"xime_pack_genshin\"\n" +
            "    # xime-dictionaries:end\n  # <<< xime-imported-dicts\n").replace("\n", "\r\n")
        val both = ManagedDictionaryPackPatch.merge(nested, smart)
        assertPacks(both, imported + smart)
        assertEquals(original, ordinary(ManagedDictionaryPackPatch.merge(both, emptyList()), emptyList()))
        val fresh = ordinary(ManagedDictionaryPackPatch.merge("patch: {} # 保留\n", smart), imported)
        assertTrue(fresh.startsWith("patch: # 保留\n"))
        assertEquals(fresh, ManagedDictionaryPackPatch.merge(ordinary(fresh, imported), smart))
        assertThrows(IllegalArgumentException::class.java) {
            ManagedDictionaryPackPatch.merge("patch:\n  translator/packs/+: [xime_pack_genshin]\n", smart)
        }
    }

    private fun ordinary(text: String, selected: List<String>): String {
        return ManagedDictionaryPackPatch.mergeImported(text, selected)
    }

    private fun assertPacks(text: String, expected: List<String>) {
        assertEquals(text, 1, Regex("translator/packs/\\+").findAll(text).count())
        val patch = (DictionaryPackFormat.yaml.parseToYamlNode(text) as YamlMap).get<YamlMap>("patch")!!
        assertEquals(text, expected, patch.get<YamlList>("translator/packs/+")!!.items.map { (it as YamlScalar).content })
        assertTrue(text, text.contains("menu/page_size: 9"))
        assertTrue(text, text.contains("# 用户保留"))
    }
}

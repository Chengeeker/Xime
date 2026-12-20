package com.kingzcheung.xime.rime

import com.kingzcheung.xime.settings.SchemaManager
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RimeFrostAssetsTest {
    private val bundle = sequenceOf(
        File("app/src/main/assets/rime-frost"),
        File("src/main/assets/rime-frost"),
    ).first { it.isDirectory }

    @Test
    fun updatePolicyPreservesUserEditsAndTracksBundledFiles() {
        assertEquals(FrostAssetSyncAction.COPY, frostAssetSyncAction(null, null, "new"))
        assertEquals(FrostAssetSyncAction.COPY, frostAssetSyncAction("old", "old", "new"))
        assertEquals(FrostAssetSyncAction.TRACK, frostAssetSyncAction(null, "new", "new"))
        assertEquals(FrostAssetSyncAction.PRESERVE, frostAssetSyncAction(null, "user", "new"))
        assertEquals(FrostAssetSyncAction.PRESERVE, frostAssetSyncAction("old", "user", "new"))
    }

    @Test
    fun freshInstallTemplateDoesNotOverrideTheFrostPreferenceDefault() {
        val template = sequenceOf(
            File("app/src/main/assets/default.custom.yaml"),
            File("src/main/assets/default.custom.yaml"),
        ).first { it.isFile }.readText()
        assertFalse(Regex("(?m)^\\s*schema_list:").containsMatchIn(template))
        val frostModes = listOf("rime_frost", "rime_frost_double_pinyin_flypy", "rime_frost_mixed_flypy")
        assertEquals(frostModes, SchemaManager.BUILTIN_SCHEMAS.take(frostModes.size))
    }

    @Test
    fun bundledDictionaryImportsResolveOffline() {
        listOf("rime_frost.dict.yaml", "rime_frost_melt_eng.dict.yaml").forEach { name ->
            val dictionary = File(bundle, name)
            for (reference in importTables(dictionary)) {
                assertTrue("Missing imported table $reference from $name", File(bundle, "$reference.dict.yaml").isFile)
            }
        }
    }

    @Test
    fun chineseEnglishTranslatorsHaveCompleteOfflineTables() {
        val resources = File(bundle, "rime_frost_data/en_dicts")
        fun rows(name: String) = File(resources, "$name.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
        val full = rows("cn_en")
        val fly = rows("cn_en_flypy")
        assertTrue(full.containsAll(listOf("B站\tbzhan", "U盘\tupan", "QQ音乐\tqqyinyue")))
        assertTrue(fly.containsAll(listOf("B站\tbvj", "U盘\tupj", "QQ音乐\tqqybyt")))
        assertEquals(
            full.filter { it.substringAfter('\t').startsWith("u") }
                .map { it.replaceFirst("\tu", "\t") },
            rows("cn_en_radical"),
        )

        val expected = mapOf(
            "rime_frost" to setOf("cn_en", "cn_en_radical"),
            "rime_frost_double_pinyin_flypy" to setOf("cn_en_flypy"),
            "rime_frost_mixed_flypy" to setOf("cn_en", "cn_en_flypy"),
        )
        expected.forEach { (schema, tables) ->
            val text = File(bundle, "$schema.schema.yaml").readText()
            val translators = Regex("""(?m)^    - table_translator@(cn_en\w*)""").findAll(text)
            val actual = translators.map { match ->
                val block = text.substringAfter("\n" + match.groupValues[1] + ":\n").substringBefore("\n\n")
                assertTrue(block.contains("db_class: stabledb"))
                assertTrue(block.contains("enable_completion: false"))
                block.substringAfter("user_dict: rime_frost_data/en_dicts/").substringBefore('\n')
            }.toList()
            assertEquals(schema, tables.sorted(), actual.sorted())
        }
    }

    @Test
    fun optionalCellPackageContainsEveryTableImportedByItsSchema() {
        val projectRoot = sequenceOf(File("app"), File("."))
            .first { File(it, "optional/rime-frost-cells").isDirectory }
        val optional = File(projectRoot, "optional/rime-frost-cells")
        val dictionary = File(optional, "rime_frost_cells.dict.yaml")
        val schema = File(optional, "rime_frost_cells.schema.yaml").readText()
        assertTrue(schema.contains("schema_id: rime_frost_cells"))
        assertTrue(schema.contains("dictionary: rime_frost_cells"))
        val imports = importTables(dictionary)
        assertEquals(23, imports.count { it.startsWith("rime_frost_data/cn_dicts_cell/") })
        imports.forEach { reference ->
            val root = if (reference.startsWith("rime_frost_data/cn_dicts_cell/")) optional else bundle
            assertTrue("Missing optional import $reference", File(root, "$reference.dict.yaml").isFile)
        }
    }

    @Test
    fun mixedSchemaPreservesCompleteSyllablesAndOfficialFlypyRulesInOrder() {
        fun algebra(lines: List<String>): List<String> = lines
            .dropWhile { it != "speller:" }.drop(1)
            .takeWhile { it.isBlank() || it.startsWith(' ') || it.startsWith('#') }
            .dropWhile { it.trim() != "algebra:" }.drop(1)
            .map { it.substringBefore('#').trim() }
            .filter { it.startsWith("- ") }
            .map { it.removePrefix("- ") }

        val official = algebra(File(bundle, "rime_frost_double_pinyin_flypy.schema.yaml").readLines())
        val mixed = File(bundle, "rime_frost_mixed_flypy.schema.yaml").readLines()
        assertEquals("erase/^xx$/", official.first())
        assertTrue(official.any { it.startsWith("xform/") })
        assertTrue(official.last().startsWith("xlit/"))
        val expected = official.toMutableList().apply {
            add(1, "derive/^([a-z]+)$/~$1~/")
            add("xform/^~([a-z]+)~$/$1/")
        }
        assertEquals(expected, algebra(mixed))
        assertEquals(1, mixed.count { it.trim() == "- script_translator" })
        assertTrue(mixed.any { it.trimStart().startsWith("- uniquifier") })
    }

    private fun importTables(file: File): List<String> {
        var inImports = false
        return file.readLines().mapNotNull { line ->
            if (line.trim() == "import_tables:") {
                inImports = true
                return@mapNotNull null
            }
            if (inImports && line.trim() == "...") inImports = false
            if (inImports && line.trimStart().startsWith("- ")) {
                line.trim().removePrefix("- ").substringBefore('#').trim()
            } else null
        }
    }
}

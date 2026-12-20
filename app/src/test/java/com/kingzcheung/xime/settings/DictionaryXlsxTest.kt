package com.kingzcheung.xime.settings

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DictionaryXlsxTest {
    private val titles = listOf("词条", "拼音", "权重", "审核状态", "更新时间")
    private val approved = "已核对，可发布"
    private fun resource(name: String) = checkNotNull(javaClass.classLoader!!.getResourceAsStream(name))
    private fun parse(data: ByteArray, name: String = "专题.xlsx") =
        DictionaryPackFormat.parseLocal(data, name, phraseSource = { resource(DictionaryTable.FROST_BASE) }) {
            DictionaryTable.frostReadings(resource(DictionaryTable.FROST))
        }

    private fun row(n: Int, vararg fields: String) = buildString {
        append("""<row r="$n">""")
        fields.forEachIndexed { index, value ->
            val ref = ('A' + index).toString() + n
            if (value.isNotEmpty()) append("""<c r="$ref" t="inlineStr"><is><t>$value</t></is></c>""")
        }
        append("</row>")
    }

    private val header = row(1, *titles.toTypedArray())
    private val valid = row(2, "芙宁娜", "fu ning na", "", approved, "2026-10-14")
    private fun sheet(
        body: String, first: String = header, extra: Map<String, String> = emptyMap(),
        target: String = "worksheets/sheet2.xml", before: String = "", date1904: Boolean = false,
    ): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            fun part(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            part("xl/workbook.xml", """<workbook xmlns:r="urn:rel"><workbookPr date1904="$date1904"/><sheets>
                <sheet name="填写说明" r:id="a"/><sheet name="词条" r:id="b"/></sheets></workbook>""")
            part("xl/_rels/workbook.xml.rels", """<Relationships><Relationship Type="urn:rel/worksheet" Id="b" Target="$target"/></Relationships>""")
            part("xl/worksheets/sheet1.xml", "<worksheet/>")
            part("xl/worksheets/sheet2.xml", "$before<worksheet><sheetData>$first$body</sheetData></worksheet>")
            extra.forEach(::part)
        }
    }.toByteArray()

    private fun rejected(content: ByteArray, name: String = "导入.xlsx") {
        val result = runCatching { parse(content, name) }
        if (result.isSuccess) assertFalse("unexpected acceptance", result.getOrThrow().canInstall)
        else assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is IllegalArgumentException ||
            result.exceptionOrNull() is IllegalStateException)
    }

    @Test fun bundledTemplateHasNoSampleWordsAndExplainsApproval() {
        val result = parse(resource(DictionaryXlsx.ASSET).use { it.readBytes() })
        assertFalse(result.canInstall)
        assertTrue(result.entries.isEmpty())
        assertTrue(result.errors.single().contains(approved))
    }

    @Test fun realWorkbookUsesTheSameLocalPackAndPreservesHighestWeight() {
        val bytes = resource("dictionary-packs/template-filled.xlsx").use { it.readBytes() }
        val result = parse(bytes)
        assertTrue(result.errors.toString(), result.canInstall)
        assertEquals(2, result.entries.size)
        assertEquals(1, result.duplicates)
        assertEquals(1, result.generatedReadings)
        assertEquals(2, result.skippedRows)
        assertEquals("chen ge hu", result.entries.first { it.word == "尘歌壶" }.code)
        assertEquals(500, result.entries.first { it.word == "尘歌壶" }.weight)
        assertEquals(99000, result.entries.first { it.word == "霜鹤珐露珊珏" }.weight)
        assertEquals(DictionaryPackFormat.sha256(bytes), result.packageHash)
        assertEquals(result.entries, DictionaryPackFormat.parse(result.source().toByteArray(), "x.dict.yaml").entries)
        assertEquals(result.id, parse(sheet(valid)).id)
        assertNotEquals(result.id, parse(bytes, "另一个专题.xlsx").id)
        rejected(bytes, "cloud.zip")
    }

    @Test fun supportsReorderedSharedStringsRichTextSparseCellsAndSerialDates() {
        val strings = mapOf("xl/sharedStrings.xml" to "<sst><si><r><t>芙</t></r><r><t>宁娜</t></r><rPh><t>fu</t></rPh></si></sst>")
        val body = """<row r="5"><c r="A5" t="str"><v>approved</v></c><c r="B5" t="s"><v>0</v></c>
            <c r="D5"><v>44197</v></c></row>"""
        val first = row(3, "审核状态", "词条", "权重", "更新时间", "拼音")
        for (epoch in listOf(false, true)) {
            val result = parse(sheet(body, first, strings, "/xl/worksheets/sheet2.xml", date1904 = epoch))
            assertTrue(result.errors.toString(), result.canInstall)
            assertEquals("fu ning na", result.entries.single().code)
            assertEquals(1, result.generatedReadings)
        }
        rejected(sheet(body.replace(">0<", ">5<"), first, strings))
        val inline = parse(sheet(valid.replace("芙宁娜</t>", "芙宁娜</t><rPh><t>fu</t></rPh>")))
        assertEquals("芙宁娜", inline.entries.single().word)
    }

    @Test fun reviewStatusAlsoAppliesToWebsiteTsvWithoutChangingPlainText() {
        val text = titles.joinToString("\t") + "\n原神\tyuan shen\t500\tapproved\t\n重云\tchong yun\t500\tcandidate\t\n" +
            "尘歌壶\tchen ge hu\t500\trejected\t\n八重堂\tba chong tang\t500\t\t\n"
        val p = parse(text.toByteArray(), "审核表.tsv")
        assertTrue(p.canInstall)
        assertEquals(3, p.skippedRows)
        assertEquals("原神", p.entries.single().word)
        val plain = parse("词条\t拼音\t权重\n原神\tyuan shen\t71\n".toByteArray(), "原神.tsv")
        assertEquals(71, plain.entries.single().weight)
        rejected("词条\t拼音\t审核状态\n重云\tchong yun\trejected\n".toByteArray(), "审核.tsv")
        val empty = parse(text.replace("approved", "candidate").toByteArray(), "审核表.tsv")
        assertFalse(empty.canInstall)
        assertTrue(empty.errors.single().contains(approved))
    }

    @Test fun partialArchivesAndMismatchedDirectoryCannotReplaceExistingPacks() {
        val book = sheet(valid)
        val plain = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.setComment("专题")
                zip.putNextEntry(ZipEntry("原神.tsv"))
                zip.write("芙宁娜\tfu ning na\t230".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        for ((bytes, file) in listOf(book to "词条.xlsx", plain to "词条.zip")) {
            assertTrue(parse(bytes, file).canInstall)
            rejected(bytes.copyOf(bytes.size - 1), file)
            rejected(bytes.copyOf(bytes.size - 22), file)
            val crc = bytes.indices.first { bytes[it] == 0x50.toByte() && bytes[it + 1] == 0x4b.toByte() &&
                bytes[it + 2] == 1.toByte() && bytes[it + 3] == 2.toByte() } + 16
            rejected(bytes.copyOf().apply { this[crc] = (this[crc].toInt() xor 1).toByte() }, file)
        }
    }

    @Test fun ambiguousBlankPinyinRequiresCorrectionAndRetainsOriginalRowNumbers() {
        val result = parse(sheet(valid + row(9, "重云", "", "", "已审核") + row(14, "原神", "yuan shen", "2", "错误")))
        assertFalse(result.canInstall)
        assertEquals("芙宁娜", result.entries.single().word)
        assertTrue(result.errors.first().contains("第 9 行") && result.errors.first().contains("重云"))
        assertTrue(result.errors.last().contains("第 14 行"))
        val corrected = parse(sheet(row(9, "重云", "chong2 yun2", "2", "已审核")))
        assertTrue(corrected.canInstall)
        assertEquals("chong yun", corrected.entries.single().code)
    }

    @Test fun automaticReadingsPreferUniqueFrostWordsOverIndividualCharacters() {
        val expected = mapOf("了解" to "liao jie", "角色" to "jue se", "目的" to "mu di", "睡觉" to "shui jiao",
            "银行" to "yin hang", "萝卜" to "luo bo", "芙宁娜" to "fu ning na", "均订" to "jun ding")
        val body = expected.keys.mapIndexed { index, word -> row(index + 2, word, "", "", approved) }.joinToString("")
        val result = parse(sheet(body))
        assertTrue(result.errors.toString(), result.canInstall)
        assertEquals(expected, result.entries.associate { it.word to it.code })
        assertEquals(expected.size, result.generatedReadings)
        val ambiguous = parse(sheet(row(7, "铁爪", "", "", approved) + row(8, "一行", "", "", approved)))
        assertFalse(ambiguous.canInstall)
        assertEquals(0, ambiguous.generatedReadings)
        assertTrue(ambiguous.errors[0].contains("第 7 行") && ambiguous.errors[0].contains("铁爪"))
        assertTrue(ambiguous.errors[1].contains("第 8 行") && ambiguous.errors[1].contains("一行"))
    }

    @Test fun explicitReadingsAndSkippedRowsNeverOpenFrostDictionaries() {
        val data = sheet(row(2, "角色", "jiao se", "300", approved) + row(3, "重云", "", "", "待审核"))
        val result = DictionaryPackFormat.parseLocal(data, "自选.xlsx", phraseSource = { error("unexpected word scan") }) {
            error("unexpected character scan")
        }
        assertTrue(result.canInstall)
        assertEquals("jiao se", result.entries.single().code)
        assertEquals(0, result.generatedReadings)
        assertEquals(1, result.skippedRows)
    }

    @Test fun archiveSharesOneScanAndNeverFallsBackForAmbiguousWords() {
        val archive = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for (i in 1..128) {
                    zip.putNextEntry(ZipEntry("词表$i.tsv"))
                    val tsv = titles.joinToString("\t") + "\n角色\t\t$i\tapproved\t\n芙宁娜\t\t$i\tapproved\t\n"
                    zip.write(tsv.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        var wordScans = 0
        var charScans = 0
        val result = DictionaryPackFormat.parseLocal(archive, "合集.zip", phraseSource = {
            wordScans++
            "角色\tjue se\t1\n角色\tjue se\t50\n错误\tcuo wu\t20\n".byteInputStream()
        }) {
            charScans++
            mapOf('芙' to "fu", '宁' to "ning", '娜' to "na")
        }
        assertTrue(result.errors.toString(), result.canInstall)
        assertEquals(1, wordScans)
        assertEquals(1, charScans)
        assertEquals(256, result.generatedReadings)
        assertEquals(254, result.duplicates)
        assertEquals(2, result.entries.size)
        assertTrue(result.entries.all { it.weight == 128 })
        val matches = DictionaryTable.frostPhrases(
            "角色\tjue se\t1\n错误\tcuo wu\t20\n角色\tjiao se\t2\n角色\tjue se\t3\n".byteInputStream(), setOf("角色")
        )
        assertEquals(setOf("角色"), matches.keys)
        assertNull(matches["角色"])
    }

    @Test fun highFrequencyAlternativesCannotOverflowTheAmbiguityThreshold() {
        val source = "角\tjue\t150000000\n角\tjiao\t200000000\n".byteInputStream()
        assertFalse(DictionaryTable.frostReadings(source).containsKey('角'))
    }

    @Test fun rejectsMissingHeadersInvalidRowsAndMalformedContainers() {
        rejected(sheet(valid, row(1, "词条", "拼音", "拼音", "审核状态", "更新时间")))
        rejected(sheet(valid.replace("2026-10-14", "2999-01-01")))
        rejected(sheet(valid.replace("2026-10-14", "2026-02-29")))
        rejected(sheet(valid.replace("2026-10-14", "60")))
        rejected(sheet(row(2, "原神", "yuan shen", "NaN", approved)))
        rejected(sheet(row(2, "原神", "yuan shen", "100000", approved)))
        rejected(sheet(row(2, "原神", "yuan shen", "0", approved)))
        rejected(sheet(row(2, "原神", "yuan shen", "500", "待审核")))
        rejected(sheet(valid.replace("A2", "Z2")))
        rejected(sheet(valid.replace("B2", "A2")))
        rejected(sheet(valid.replace("A2", "A3")))
        rejected(sheet(valid.replace("fu ning na", "fu\tning\nna").replace("芙宁娜", "非法\n词条")))
        rejected(sheet(valid.replace("芙宁娜", "原".repeat(2049))))
        rejected(sheet(row(10021, "原神", "yuan shen", "2", approved)))
        rejected(sheet(valid.replace("<t>芙宁娜", "<f>1+2</f><t>芙宁娜")))
        rejected(sheet(valid, before = "<!DOCTYPE worksheet [<!ENTITY x '禁止'>]>"))
        rejected(sheet(valid, target = "https://example.invalid/sheet.xml"))
        rejected(sheet(valid, target = "../xl/worksheets/sheet2.xml"))
        for (extra in listOf("xl/vbaProject.bin", "xl/test.lua", "xl/../outside.xml", "xl/WORKBOOK.xml", "/outside.xml")) {
            rejected(sheet(valid, extra = mapOf(extra to "code")))
        }
        rejected(sheet(valid, extra = mapOf("xl/large.xml" to "z".repeat(2_000_000))))
        rejected(ByteArray(DictionaryXlsx.LIMIT + 1))
        rejected(byteArrayOf(0x50, 0x4b))
        rejected("XLS".toByteArray(), "old.xls")
    }

    @Test fun fullTenThousandRowsAreProcessedWithoutSilentTruncation() {
        val rows = buildString {
            for (i in 2..10001) append(row(i, "原神", "yuan shen", i.toString(), approved))
        }
        val result = parse(sheet(rows))
        assertTrue(result.errors.toString(), result.canInstall)
        assertEquals(9999, result.duplicates)
        assertEquals(10001, result.entries.single().weight)
        rejected(sheet(rows + row(10002, "原神", "yuan shen", "1", approved)))
    }
}

package com.kingzcheung.xime.settings

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/** 仅将 XLSX 词条表的单元格读成纯文本，不解压到磁盘，也不解析外部关系。 */
internal object DictionaryXlsx {
    const val MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val ASSET = "dictionary-template.xlsx"
    const val LIMIT = 4 * 1024 * 1024
    private const val RELS = "xl/_rels/workbook.xml.rels"
    private const val BOOK = "xl/workbook.xml"
    private const val STRINGS = "xl/sharedStrings.xml"
    private val sheetPath = Regex("xl/worksheets/[a-zA-Z0-9_-]+\\.xml")
    private val address = Regex("([A-J])([1-9][0-9]{0,5})")

    private fun unpack(input: ByteArray): Map<String, ByteArray> {
        require(input.size <= LIMIT) { "Excel 文件超过 4 MiB" }
        val index = DictionaryPackFormat.ArchiveIndex(input, 256)
        val files = mutableMapOf<String, ByteArray>()
        val seen = hashSetOf<String>()
        var total = 0
        ZipInputStream(input.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val path = entry.name
                require(path.length in 1..256 && path.first() != '/' && '\\' !in path && ':' !in path &&
                    path.split('/').none { it == ".." || it == "." } && seen.add(path.lowercase()) &&
                    seen.size <= 256) { "Excel 文件路径重复、异常或文件数超过限制" }
                val part = DictionaryPackFormat.readBounded(zip, minOf(8 * 1024 * 1024, 16 * 1024 * 1024 - total))
                index.check(entry, part.size)
                total += part.size
                require(part.size <= 1024 * 1024 || part.size <= entry.compressedSize * 200L) { "Excel 压缩比过高" }
                if (entry.isDirectory && part.isEmpty()) continue
                require(path.endsWith(".xml", true) || path.endsWith(".rels", true)) {
                    "仅支持纯表格 .xlsx，请移除宏、附件或图片"
                }
                if (path == BOOK || path == RELS || path == STRINGS || sheetPath.matches(path)) files[path] = part
            }
        }
        index.finish()
        require(BOOK in files && RELS in files) { "不是有效的 .xlsx 工作簿，请另存为 Excel 工作簿" }
        return files
    }

    private fun xml(
        bytes: ByteArray, root: String, start: (String, Attributes) -> Unit,
        end: (String) -> Unit = {}, text: (String) -> Unit = {},
    ) {
        // 固定按 UTF-8 字符流解析，先拒绝 DTD，避免不同 Android 版本的实体解析行为有差异。
        val content = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        require('\u0000' !in content && "<!DOCTYPE" !in content && "<!ENTITY" !in content) { "Excel XML 不允许外部实体或 DTD" }
        val handler = object : DefaultHandler() {
            private var depth = 0
            private var events = 0
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = error("禁止引用外部内容")
            override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                require(++depth <= 32 && ++events <= 400_000 && attributes.length <= 64 &&
                    (depth != 1 || localName == root)) { "Excel XML 结构异常或过于复杂" }
                start(localName, attributes)
            }
            override fun endElement(uri: String, localName: String, qName: String) {
                end(localName)
                depth--
            }
            override fun characters(ch: CharArray, offset: Int, length: Int) = text(String(ch, offset, length))
        }
        SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            .newSAXParser().parse(InputSource(StringReader(content)), handler)
    }

    private fun Attributes.attr(key: String): String? =
        (0 until length).firstOrNull { getLocalName(it) == key }?.let { getValue(it) }

    private fun strings(bytes: ByteArray?): List<String> {
        if (bytes == null) return emptyList()
        val values = mutableListOf<String>()
        var collecting = false
        var phonetic = false
        val value = StringBuilder()
        xml(bytes, "sst", start = { tag, _ ->
            if (tag == "si") value.clear()
            if (tag == "rPh") phonetic = true
            if (tag == "t") collecting = !phonetic
        }, end = { tag ->
            if (tag == "rPh") phonetic = false
            if (tag == "t") collecting = false
            if (tag == "si") {
                require(values.size < 100_000) { "Excel 共享文本数超限" }
                values.add(value.toString())
            }
        }, text = {
            if (collecting) {
                require(value.length + it.length <= 2048) { "单元格内容过长" }
                value.append(it)
            }
        })
        return values
    }

    fun read(bytes: ByteArray, row: (Int, List<String>, Boolean) -> Unit) {
        try {
            val files = unpack(bytes)
            val sheets = linkedMapOf<String, String>()
            var date1904 = false
            xml(files.getValue(BOOK), "workbook", start = { tag, attrs ->
                if (tag == "workbookPr") date1904 = attrs.attr("date1904") in setOf("true", "1")
                if (tag == "sheet") {
                    val name = attrs.attr("name") ?: error("缺少工作表名称")
                    require(name !in sheets && sheets.size < 64) { "工作表重复或过多" }
                    sheets[name] = attrs.attr("id") ?: error("缺少工作表编号")
                }
            })
            val selected = sheets["词条"] ?: sheets.values.firstOrNull() ?: error("Excel 没有工作表")
            var sheet: String? = null
            xml(files.getValue(RELS), "Relationships", start = { tag, attrs ->
                if (tag == "Relationship" && attrs.attr("Id") == selected) {
                    require(sheet == null && attrs.attr("Type")?.endsWith("/worksheet") == true &&
                        attrs.attr("TargetMode") != "External") { "词条表关系无效" }
                    val target = attrs.attr("Target").orEmpty()
                    sheet = if (target.startsWith('/')) target.drop(1) else "xl/$target"
                    require(sheetPath.matches(sheet.orEmpty())) { "词条表路径无效" }
                }
            })
            val content = files[sheet] ?: error("找不到词条工作表")
            val shared = strings(files[STRINGS])
            val cells = MutableList(10) { "" }
            var number = 0
            var index = -1
            var kind = ""
            var reading = false
            var phonetic = false
            var inRow = false
            var inCell = false
            var chars = 0
            val value = StringBuilder()
            xml(content, "worksheet", start = { tag, attrs ->
                when (tag) {
                    "row" -> {
                        val next = attrs.attr("r")?.toIntOrNull() ?: number + 1
                        require(!inRow && next > number && next <= 10_020) { "表格行号异常或超过 10000 条" }
                        cells.fill("")
                        number = next
                        index = -1
                        inRow = true
                    }
                    "c" -> {
                        val ref = address.matchEntire(attrs.attr("r").orEmpty())
                        require(inRow && !inCell && ref != null && ref.groupValues[2].toInt() == number) {
                            "第 $number 行单元格地址无效，请使用 A 到 J 列"
                        }
                        val col = ref.groupValues[1][0] - 'A'
                        require(col > index) { "第 $number 行单元格重复或乱序" }
                        index = col
                        inCell = true
                        kind = attrs.attr("t") ?: "n"
                        require(kind in setOf("n", "s", "inlineStr", "str", "d", "b")) { "第 $number 行有错误值或未知单元格" }
                        value.clear()
                    }
                    "rPh" -> phonetic = true
                    "v", "t" -> reading = inCell && !phonetic
                    "f" -> error("第 $number 行含有公式，请复制并粘贴为值")
                }
            }, end = { tag ->
                when (tag) {
                    "rPh" -> phonetic = false
                    "v", "t" -> reading = false
                    "c" -> {
                        val raw = value.toString().trim()
                        val cell = if (kind == "s") {
                            shared.getOrNull(raw.toIntOrNull() ?: -1)?.trim() ?: error("第 $number 行共享文本索引无效")
                        } else raw
                        chars += cell.length
                        require(chars <= LIMIT) { "Excel 有效文本超过限制" }
                        cells[index] = cell
                        inCell = false
                    }
                    "row" -> {
                        if (cells.any { it.isNotBlank() }) row(number, cells, date1904)
                        inRow = false
                    }
                }
            }, text = {
                if (reading) {
                    require(value.length + it.length <= 2048) { "第 $number 行单元格过长" }
                    value.append(it)
                }
            })
        } catch (error: java.io.IOException) {
            throw IllegalArgumentException("Excel 文件损坏或已加密，请另存为不加密的 .xlsx 文件", error)
        } catch (error: org.xml.sax.SAXException) {
            throw IllegalArgumentException("Excel 工作表格式损坏，请重新另存为 .xlsx 文件", error)
        }
    }
}

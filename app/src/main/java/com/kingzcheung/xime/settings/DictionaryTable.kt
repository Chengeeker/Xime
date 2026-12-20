package com.kingzcheung.xime.settings

import java.io.InputStream
import java.time.LocalDate
import kotlin.math.roundToInt

/** 网页与 Excel 共用的审核列。普通两列、三列词表仍走原有导入路径。 */
internal class DictionaryTable {
    companion object {
        const val FROST = "rime-frost/rime_frost_data/cn_dicts/8105.dict.yaml"
        const val FROST_BASE = "rime-frost/rime_frost_data/cn_dicts/base.dict.yaml"
        private val required = listOf("词条", "拼音", "权重", "审核状态", "更新时间")
        private val wordPattern = Regex("[\\u3400-\\u9fff\\uf900-\\ufaff]{2,12}")
        private val excelEpoch = LocalDate.of(1899, 12, 30)
        private val excel1904 = LocalDate.of(1904, 1, 1)

        fun isTable(columns: List<String>): Boolean = "审核状态" in columns && "词条" in columns

        // 白霜按音序排列，同一词的另一个读音可能出现在文件末尾。null 表示整词有歧义。
        fun frostPhrases(source: InputStream, wanted: Set<String>): Map<String, String?> {
            val matches = mutableMapOf<String, String?>()
            val initials = wanted.mapTo(hashSetOf()) { it.first() }
            source.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line[0] !in initials) continue
                    val split = line.indexOf('\t')
                    if (split !in 2..12) continue
                    val word = line.substring(0, split)
                    if (word !in wanted) continue
                    val end = line.indexOf('\t', split + 1).let { if (it < 0) line.length else it }
                    val code = line.substring(split + 1, end).trim()
                    if (code.isEmpty() || code.count { it == ' ' } + 1 != word.length) continue
                    if (word !in matches) matches[word] = code
                    else if (matches[word] != code) matches[word] = null
                }
            }
            return matches
        }

        // 只用白霜高频字表中读音明确的字。多种常用读音并存时请用户填写。
        fun frostReadings(source: InputStream): Map<Char, String> {
            val best = mutableMapOf<Char, Pair<String, Int>>()
            val alternate = mutableMapOf<Char, Int>()
            source.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.getOrNull(1) != '\t') continue
                    val cells = line.split('\t')
                    val weight = cells.getOrNull(2)?.toIntOrNull() ?: continue
                    val char = line.first()
                    val old = best[char]
                    if (old == null || weight > old.second) {
                        best[char] = cells[1] to weight
                        if (old != null) alternate[char] = old.second
                    } else if (cells[1] != old.first) {
                        alternate[char] = maxOf(alternate[char] ?: 0, weight)
                    }
                }
            }
            return best.filter { (char, code) -> char !in alternate || alternate.getValue(char) * 20L < code.second }
                .mapValues { it.value.first }
        }
    }

    private val today = LocalDate.now()
    private var columns: List<Int>? = null
    private var count = 0
    var skipped = 0
        private set

    fun read(number: Int, cells: List<String>, date1904: Boolean = false): List<String>? {
        val indices = columns
        if (indices == null) {
            if (!required.all { it in cells } && number < 20 && !isTable(cells)) return null
            require(required.all { title -> cells.count { it == title } == 1 }) { "请使用 Excel 模板的五列表头，不能缺列或重复" }
            columns = required.map(cells::indexOf)
            return null
        }
        require(++count <= 10_000) { "表格超过 10000 条，请拆成多份" }
        val (word, code, weight, status, date) = indices.map { cells.getOrNull(it).orEmpty().trim() }
        when (status) {
            "", "待审核", "不收录", "candidate", "rejected" -> {
                skipped++
                return null
            }
            "已核对，可发布", "已审核", "approved" -> Unit
            else -> error("审核状态不正确")
        }
        require(wordPattern.matches(word)) { "词条需为 2 到 12 个汉字" }
        val score = weight.ifEmpty { "500" }.toDoubleOrNull()
        require(score != null && score in 1.0..99999.0) { "权重应在 1 到 99999 之间" }
        if (date.isNotEmpty()) {
            val day = runCatching {
                val serial = date.toDoubleOrNull()
                if (serial == null) LocalDate.parse(date)
                else {
                    require(serial in 0.0..2958465.0 && (date1904 || serial.toLong() != 60L))
                    if (date1904) excel1904.plusDays(serial.toLong())
                    else excelEpoch.plusDays(serial.toLong() + if (serial < 60) 1 else 0)
                }
            }.getOrNull()
            require(day != null && day <= today) { "日期无效或在未来，请填写 yyyy-mm-dd 或留空" }
        }
        return listOf(word, code, score.roundToInt().toString())
    }

    fun checkHeader() = require(columns != null) { "未找到词条、拼音、权重、审核状态、更新时间，请用 Excel 模板" }
}

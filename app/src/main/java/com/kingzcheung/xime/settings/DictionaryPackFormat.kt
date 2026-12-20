package com.kingzcheung.xime.settings

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlScalar
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry

data class DictionaryPackPreview(
    val id: String,
    val name: String,
    val version: String,
    val entries: List<DictEntry>,
    val duplicates: Int,
    val errors: List<String>,
    val encoding: String,
    val license: String = "未声明",
    val licenseNotices: Map<String, String> = emptyMap(),
    val packageHash: String = "",
    val skippedRows: Int = 0,
    val generatedReadings: Int = 0,
    val replaces: InstalledDictionaryPack? = null,
    val unchanged: Boolean = false,
) {
    val dictName: String get() = "xime_pack_$id"
    val canInstall: Boolean get() = entries.isNotEmpty() && errors.isEmpty()

    internal fun notices(): ByteArray = JSONObject(licenseNotices.toSortedMap()).toString().toByteArray()

    fun source(): String = buildString {
        append("---\nname: $dictName\nversion: \"$version\"\nsort: by_weight\n")
        append("use_preset_vocabulary: false\ncolumns: [text, code, weight]\n...\n")
        entries.forEach { append("${it.word}\t${it.code}\t${it.weight ?: 100}\n") }
    }
}

object DictionaryPackFormat {
    const val MAX_DOWNLOAD = 12 * 1024 * 1024
    const val MAX_EXPANDED = 32 * 1024 * 1024
    private const val MAX_ENTRIES = 100_000
    internal val yaml = Yaml(configuration = YamlConfiguration(strictMode = false))
    internal fun jsonObject(text: String): JSONObject {
        var depth = 0
        var quoted = false
        var escaped = false
        text.forEach { char ->
            if (quoted) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == '"') quoted = false
            } else when (char) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 16) { "JSON 嵌套过深" } }
                '}', ']' -> depth--
            }
        }
        return JSONObject(text)
    }
    private val safeId = Regex("[a-z][a-z0-9_-]{0,63}")
    private val whitespace = Regex("\\s+")
    private val tone = Regex("[1-5]$")
    private val syllable = Regex("[a-z]{1,8}")

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(out.size().toLong() + count <= limit) { "文件超过大小限制（${limit / 1024 / 1024} MiB）" }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    // ZipInputStream 可以在缺少文件尾时正常结束。核对目录，避免半份表格覆盖已安装的专题。
    internal class ArchiveIndex(bytes: ByteArray, maxEntries: Int) {
        private val entries = mutableMapOf<String, Pair<Long, Long>>()

        init {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun short(at: Int) = buf.getShort(at).toInt() and 0xffff
            fun uint(at: Int) = buf.getInt(at).toLong() and 0xffffffffL
            val end = (bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 65535)).firstOrNull {
                buf.getInt(it) == 0x06054b50 && it + 22 + short(it + 20) == bytes.size
            } ?: error("压缩文件不完整，请重新下载或导出")
            val count = short(end + 10)
            val offset = uint(end + 16)
            require(uint(end + 4) == 0L && short(end + 8) == count && count in 1..maxEntries &&
                offset + uint(end + 12) == end.toLong()) { "压缩文件目录异常、分卷或文件数超限" }
            var pos = offset.toInt()
            repeat(count) {
                require(pos <= end - 46 && buf.getInt(pos) == 0x02014b50) { "压缩文件目录损坏" }
                val length = short(pos + 28)
                val next = pos + 46 + length + short(pos + 30) + short(pos + 32)
                require(next <= end && length in 1..1024 && uint(pos + 42) < offset) { "压缩文件目录越界" }
                val path = bytes.decodeToString(pos + 46, pos + 46 + length, throwOnInvalidSequence = true)
                require(entries.put(path, uint(pos + 16) to uint(pos + 24)) == null) { "压缩文件路径重复" }
                pos = next
            }
            require(pos == end) { "压缩文件目录长度异常" }
        }

        fun check(entry: ZipEntry, size: Int) {
            require(entries.remove(entry.name) == (entry.crc to size.toLong())) { "压缩文件目录和内容不一致" }
        }

        fun finish() = require(entries.isEmpty()) { "压缩文件缺少部分内容" }
    }

    fun parse(bytes: ByteArray, fileName: String): DictionaryPackPreview = parse(bytes, fileName, MAX_DOWNLOAD)

    internal fun parseLocal(
        bytes: ByteArray, fileName: String, phraseSource: (() -> InputStream)? = null, readings: () -> Map<Char, String>,
    ): DictionaryPackPreview = parse(bytes, fileName, MAX_DOWNLOAD, readings, phraseSource)

    internal fun parseStoredSource(bytes: ByteArray, fileName: String): DictionaryPackPreview =
        parse(bytes, fileName, MAX_EXPANDED)

    private fun parse(
        bytes: ByteArray, fileName: String, limit: Int, readings: () -> Map<Char, String> = { emptyMap() },
        phraseSource: (() -> InputStream)? = null,
    ): DictionaryPackPreview {
        require(bytes.size <= limit) { "词库文件过大" }
        val sources = mutableListOf<Pair<String, ByteArray>>()
        var metadata: JSONObject? = null
        val notices = linkedMapOf<String, String>()
        val excel = fileName.endsWith(".xlsx", true)
        if (excel) {
            sources += fileName to bytes
        } else if (fileName.endsWith(".zip", true) || bytes.take(2) == listOf(0x50.toByte(), 0x4b.toByte())) {
            val index = ArchiveIndex(bytes, 128)
            var expanded = 0L
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val path = entry.name
                    require(path.isNotEmpty() && !path.startsWith('/') && '\\' !in path && ':' !in path &&
                        path.split('/').none { it == ".." || it == "." }) { "ZIP 路径非法：$path" }
                    val data = readBounded(zip, MAX_EXPANDED - expanded.toInt())
                    index.check(entry, data.size)
                    expanded += data.size
                    require(expanded <= MAX_EXPANDED && expanded <= bytes.size.toLong().coerceAtLeast(1) * 300) { "ZIP 解压体积或压缩比超过限制" }
                    if (entry.isDirectory) {
                        require(data.isEmpty()) { "ZIP 目录不应包含文件内容" }
                        continue
                    }
                    val base = path.substringAfterLast('/')
                    when {
                        path == "metadata.json" -> {
                            require(data.size <= 256 * 1024) { "元数据文件过大" }
                            metadata = jsonObject(decode(data).first)
                        }
                        base.startsWith("LICENSE", true) || path.startsWith("LICENSES/") -> {
                            require('.' !in base || base.substringAfterLast('.').lowercase() in setOf("txt", "md")) { "许可证目录不接受代码文件" }
                            require(data.size <= 256 * 1024) { "许可证文件过大" }
                            notices[path] = decode(data).first
                            require(notices.values.sumOf { it.length } <= 1024 * 1024) { "来源声明总大小超过限制" }
                        }
                        base.equals("README.md", true) -> Unit
                        base.endsWith(".dict.yaml", true) || base.endsWith(".tsv", true) || base.endsWith(".txt", true) -> sources += path to data
                        else -> error("ZIP 含不允许的文件：$path；只接受词典源文件与说明/许可证")
                    }
                }
            }
            index.finish()
        } else {
            require(fileName.endsWith(".txt", true) || fileName.endsWith(".tsv", true) || fileName.endsWith(".dict.yaml", true)) { "仅支持 XLSX、TXT、TSV、dict.yaml 和 ZIP" }
            sources += fileName to bytes
        }
        require(sources.isNotEmpty()) { "未找到词典源文件" }
        val entries = linkedMapOf<Pair<String, String>, DictEntry>()
        data class MissingCode(val path: String, val number: Int, val word: String, val weight: String)
        data class Issue(val path: String, val number: Int, val message: String)
        val missing = mutableListOf<MissingCode>()
        val issues = mutableListOf<Issue>()
        val encodings = linkedSetOf<String>()
        var duplicates = 0
        var invalid = 0
        var skipped = 0
        var generated = 0

        fun problem(path: String, number: Int, reason: String) {
            invalid++
            if (issues.size < 50) issues += Issue(path, number, "$path 第 $number 行：$reason")
        }
        fun add(path: String, number: Int, parts: List<String>) {
            val word = Normalizer.normalize(parts.first(), Normalizer.Form.NFC)
            val pinyin = parts.getOrNull(1)?.lowercase()?.replace("ü", "v")?.replace("u:", "v")
                ?.split(whitespace)?.map { it.replace(tone, "") }.orEmpty()
            val weight = parts.getOrNull(2)?.takeIf(String::isNotBlank)?.toIntOrNull() ?: 100
            val hanCount = word.codePoints().count().toInt()
            val valid = hanCount in 1..64 && word.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN } &&
                pinyin.size == hanCount && pinyin.all(syllable::matches) &&
                weight in 1..1_000_000_000 && (parts.getOrNull(2).isNullOrBlank() || parts[2].toIntOrNull() != null)
            if (!valid) {
                problem(path, number, "词条、逐字空格拼音或权重格式错误")
                return
            }
            val entry = DictEntry(word, pinyin.joinToString(" "), weight)
            val key = word to entry.code
            val existing = entries[key]
            if (existing != null) duplicates++
            if (existing == null || weight > (existing.weight ?: 100)) entries[key] = entry
            require(entries.size <= MAX_ENTRIES) { "词条超过 $MAX_ENTRIES 条限制" }
        }

        for ((path, data) in sources) {
            val table = DictionaryTable()
            fun readRow(number: Int, fields: List<String>, date1904: Boolean = false) {
                val parts = try {
                    table.read(number, fields, date1904)
                } catch (failure: IllegalArgumentException) {
                    problem(path, number, failure.message ?: "表格格式不正确")
                    return
                } catch (failure: IllegalStateException) {
                    problem(path, number, failure.message ?: "表格格式不正确")
                    return
                }
                if (parts == null) return
                if (parts[1].isNotEmpty()) add(path, number, parts)
                else {
                    require(missing.size < MAX_ENTRIES) { "待补拼音的词条超过 $MAX_ENTRIES 条限制" }
                    missing += MissingCode(path, number, parts[0], parts[2])
                }
            }
            if (excel) {
                DictionaryXlsx.read(data, ::readRow)
                table.checkHeader()
                skipped += table.skipped
                encodings += "Excel"
                continue
            }
            val (text, encoding) = decode(data)
            encodings += encoding
            val lines = text.lineSequence().take(MAX_ENTRIES * 2 + 1025).toList()
            require(lines.size <= MAX_ENTRIES * 2 + 1024 && lines.all { it.length <= 2048 }) { "文本行数或单行长度超过限制" }
            val first = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith('#') }
            if (!path.endsWith(".dict.yaml", true) && first >= 0 && DictionaryTable.isTable(lines[first].split('\t').map(String::trim))) {
                for (index in first until lines.size) {
                    if (lines[index].isBlank() || lines[index].trimStart().startsWith('#')) continue
                    readRow(index + 1, lines[index].split('\t').map(String::trim))
                }
                table.checkHeader()
                skipped += table.skipped
                continue
            }
            var offset = 0
            if (path.endsWith(".dict.yaml", true)) {
                val end = lines.indexOfFirst { it.trim() == "..." }
                require(end >= 0) { "$path 缺少 Rime 词典头结束标记 ..." }
                val headerLines = lines.take(end)
                val headerText = headerLines.joinToString("\n")
                require(end <= 64 && headerText.length <= 16384 && headerText.count { it == '[' || it == '{' } <= 4 &&
                    headerLines.all { it.takeWhile(Char::isWhitespace).length <= 8 } &&
                    !Regex("(^|\\s)[&*][A-Za-z0-9_]+", RegexOption.MULTILINE).containsMatchIn(headerText)) { "$path 词典头过大或含复杂 YAML 引用" }
                val header = yaml.parseToYamlNode(headerText) as? YamlMap
                    ?: error("$path 词典头格式错误")
                val allowed = setOf("name", "version", "sort", "use_preset_vocabulary", "columns")
                require(header.entries.keys.all { it.content in allowed }) { "$path 包含外部依赖或不支持的词典指令；请导出独立词条表" }
                val columns = header["columns"] as? YamlList
                require(columns == null || columns.items.map { (it as? YamlScalar)?.content } in
                    listOf(listOf("text", "code", "weight"), listOf("text", "code"))) { "$path 的 columns 必须为 text, code[, weight]" }
                offset = end + 1
            }
            for (index in offset until lines.size) {
                val line = lines[index].trim()
                if (line.isEmpty() || line.startsWith('#')) continue
                val parts = line.split('\t').map(String::trim).let {
                    if (it.size == 1) line.split(whitespace, limit = 2) else it
                }
                if (index == offset && parts.first().lowercase() in setOf("phrase", "text", "词条", "词语") &&
                    parts.getOrNull(1)?.lowercase() in setOf("code", "pinyin", "拼音", "编码")) continue
                add(path, index + 1, parts)
            }
        }
        if (missing.isNotEmpty()) {
            val phrases = phraseSource?.let { open ->
                DictionaryTable.frostPhrases(open(), missing.mapTo(hashSetOf()) { it.word })
            }.orEmpty()
            val characters by lazy(readings)
            for ((path, number, word, weight) in missing) {
                val code = if (word in phrases) phrases[word] else {
                    val parts = word.mapNotNull { characters[it] }
                    if (parts.size == word.length) parts.joinToString(" ") else null
                }
                if (code == null) {
                    problem(path, number, "「$word」有多种读音或缺少字音，请填写完整拼音")
                    continue
                }
                generated++
                add(path, number, listOf(word, code, weight))
            }
            val sourceOrder = sources.mapIndexed { index, source -> source.first to index }.toMap()
            issues.sortWith(compareBy({ sourceOrder[it.path] }, { it.number }))
        }
        val errors = issues.mapTo(mutableListOf()) { it.message }
        if (invalid > errors.size) errors += "另有 ${invalid - errors.size} 行格式错误"
        if (entries.isEmpty() && errors.isEmpty() && (excel || skipped > 0)) errors += "没有可安装的词条，请填写词条并将审核状态选为「已核对，可发布」。"
        val sorted = entries.values.sortedWith(compareBy<DictEntry> { it.word }.thenBy { it.code })
        val digest = sha256(sorted.joinToString("\n") { "${it.word}\t${it.code}\t${it.weight}" }.toByteArray())
        fun meta(key: String): String? = metadata?.opt(key)?.let { it as? String }?.takeIf(String::isNotBlank)
        metadata?.let { notices["SOURCE-NOTICES.json"] = it.toString() }
        val id = meta("id")?.also { require(it.matches(safeId)) { "词库 ID 不合法" } }
            ?: "local_${sha256(fileName.lowercase().toByteArray()).take(16)}"
        val version = meta("version")?.also { require(it.matches(Regex("[A-Za-z0-9.+_-]{1,96}"))) { "词库版本格式不合法" } } ?: digest.take(16)
        return DictionaryPackPreview(id, meta("name")?.take(100) ?: fileName.substringBeforeLast('.'), version,
            sorted, duplicates, errors, encodings.joinToString(" / "), meta("license")?.take(128) ?: "未声明", notices, sha256(bytes), skipped, generated)
    }

    private fun decode(bytes: ByteArray): Pair<String, String> {
        val (charset, offset) = when {
            bytes.take(3) == listOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) -> Charsets.UTF_8 to 3
            bytes.take(2) == listOf(0xff.toByte(), 0xfe.toByte()) -> Charsets.UTF_16LE to 2
            bytes.take(2) == listOf(0xfe.toByte(), 0xff.toByte()) -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        val text = try {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            error("编码错误：请使用 UTF-8 或带 BOM 的 UTF-16 文本")
        }
        require('\u0000' !in text) { "文本含空字符，可能使用了无 BOM 的 UTF-16 或二进制文件" }
        return text to charset.name()
    }
}

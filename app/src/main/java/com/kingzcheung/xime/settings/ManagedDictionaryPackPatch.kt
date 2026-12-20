package com.kingzcheung.xime.settings

import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import org.json.JSONObject

/** 白霜只有一个 translator/packs/+ 键。两个来源的标记只包围各自的项，不能互相嵌套。 */
internal object ManagedDictionaryPackPatch {
    private val smart = SchemaCustomPatch.Block("smart", "# xime-dictionaries:begin", "# xime-dictionaries:end")
    private val imported = SchemaCustomPatch.IMPORTED_DICTS
    private val smartName = Regex("xime_pack_[a-z][a-z0-9_-]{0,63}")
    private val importName = Regex("xime_import_[a-zA-Z0-9_-]+")
    private const val KEY = "translator/packs/+"
    private val header = Regex("""^  ["']?translator/packs/\+["']?\s*:\s*(.*)$""")
    private val item = Regex("""^-\s+["']?([a-zA-Z0-9_-]+)["']?\s*$""")
    private val emptyPatch = Regex("""patch:\s*\{\s*\}\s*(#.*)?""")

    fun merge(original: String, names: List<String>, ownedNames: Set<String> = names.toSet()): String {
        require(names.all(smartName::matches)) { "非法托管词典名" }
        return update(original, names, null, ownedNames)
    }

    fun mergeImported(original: String, names: List<String>): String {
        require(names.all(importName::matches)) { "非法导入词典名" }
        return update(original, null, names, names.toSet())
    }

    private class Sections {
        val smartPacks = linkedSetOf<String>()
        val imports = linkedSetOf<String>()
        val external = linkedSetOf<String>()

        // 兼容旧版本把整个键包入块、两种标记嵌套，或误把其他词典收进普通导入块的情况。
        fun detach(text: String, owned: Set<String>): MutableList<String> {
            val lines = mutableListOf<String>()
            val stack = mutableListOf<SchemaCustomPatch.Block>()
            val hasSmart = text.lineSequence().any { it.trim() == smart.begin }
            val importsShareKey = SchemaCustomPatch.readBlock(text, imported)?.let { body ->
                body.lineSequence().none { it.trimStart().startsWith('"') && !header.matches(it) }
            } != false
            val blocks = if (importsShareKey) listOf(smart, imported) else listOf(smart)
            val input = text.lines()
            var displaced = false
            for ((index, line) in input.withIndex()) {
                val trimmed = line.trim()
                val start = blocks.find { it.begin == trimmed }
                val end = blocks.find { it.end == trimmed }
                // 旧版重新排版时会把普通词库的结束注释移到键和首项之间。
                if (displaced) {
                    val name = item.matchEntire(trimmed)?.groupValues?.get(1)
                    if (name != null && line.startsWith("    ")) {
                        if (importName.matches(name)) imports += name else external += name
                        continue
                    }
                    displaced = false
                }
                when {
                    start != null -> { require(start !in stack) { "托管补丁标记重复" }; stack += start }
                    end != null -> {
                        require(stack.removeLastOrNull() == end) { "托管补丁标记损坏" }
                        displaced = hasSmart && end == imported && header.matches(input[index - 1])
                    }
                    stack.isEmpty() -> lines += line
                    trimmed.isBlank() || header.matchEntire(line)?.groupValues?.get(1) == "" -> Unit
                    else -> {
                        val name = item.matchEntire(trimmed)?.groupValues?.get(1)
                            ?: error("词库托管块中有未知配置，拒绝覆盖")
                        when {
                            stack.last() == smart && smartName.matches(name) -> smartPacks += name
                            stack.last() == imported && importName.matches(name) -> imports += name
                            stack.last() == imported && smartName.matches(name) && (hasSmart || name in owned) -> smartPacks += name
                            stack.last() == imported -> external += name
                            else -> error("托管词库名称不合法")
                        }
                    }
                }
            }
            require(stack.isEmpty()) { "托管补丁未完整写入，拒绝覆盖自定义配置" }
            while (lines.lastOrNull()?.isBlank() == true) lines.removeAt(lines.lastIndex)
            return lines
        }
    }

    private fun update(original: String, smartNames: List<String>?, importedNames: List<String>?, owned: Set<String>): String {
        val newline = if (original.contains("\r\n")) "\r\n" else "\n"
        val sections = Sections()
        val lines = sections.detach(original, owned)
        val imports = importedNames?.distinct() ?: sections.imports.toList()
        val packs = smartNames?.distinct() ?: sections.smartPacks.toList()
        if (lines.isEmpty() && packs.isEmpty() && imports.isEmpty() && sections.external.isEmpty()) return ""
        if (lines.all { it.isBlank() || it.trimStart().startsWith('#') }) lines += "patch:"
        val empty = lines.indexOfFirst { emptyPatch.matches(it) }
        if (empty >= 0) lines[empty] = "patch:" + lines[empty].substringAfter('}')
        val root = DictionaryPackFormat.yaml.parseToYamlNode(lines.joinToString("\n")) as? YamlMap
            ?: error("自定义配置不是 YAML 对象")
        val node = root.get<YamlNode>("patch")
        require(node == null || node is YamlMap || node is YamlNull) { "patch 必须是 YAML 对象" }
        val patch = node as? YamlMap
        var start = lines.indexOfFirst { it.matches(Regex("patch:\\s*(#.*)?")) }
        if (start < 0) {
            require(node == null) { "请将内联 patch 展开为标准块式 YAML 后再导入" }
            start = lines.indexOfFirst { it.trim() == "..." }.let { if (it < 0) lines.size else it }
            lines.add(start, "patch:")
        }
        val end = (start + 1 until lines.size).firstOrNull {
            lines[it].isNotBlank() && !lines[it].startsWith('#') && !lines[it].first().isWhitespace()
        } ?: lines.size
        val plus = patch?.get<YamlNode>(KEY)
        val user = when (plus) {
            null, is YamlNull -> emptyList()
            is YamlList -> plus.items.map { (it as? YamlScalar)?.content ?: error("现有 packs 列表含非字符串元素") }
            else -> error("现有 translator/packs/+ 必须是列表")
        }
        val direct = listOf<YamlNode?>(patch?.get("translator/packs"), (patch?.get("translator") as? YamlMap)?.get("packs"))
            .filterIsInstance<YamlList>().flatMap { it.items }.mapNotNull { (it as? YamlScalar)?.content }
        val reserved = owned + imports + packs
        require((user + direct).none { it in reserved }) { "现有非托管补丁已引用同名词典，请先为该词典调整 ID" }

        val key = (start + 1 until end).firstOrNull { header.matches(lines[it]) }
        require(key != null || plus == null) { "无法安全定位现有 packs 补丁" }
        val extra = sections.external - user.toSet() - direct.toSet()
        val body = mutableListOf<String>()
        fun addGroup(block: SchemaCustomPatch.Block, names: List<String>) {
            if (names.isEmpty()) return
            val ownsKey = key == null && body.isEmpty()
            val indent = if (ownsKey) "  " else "    "
            body += indent + block.begin
            if (ownsKey) body += "  \"$KEY\":"
            names.forEach { body += "    - " + if (block == smart) JSONObject.quote(it) else it }
            body += indent + block.end
        }
        if (extra.isNotEmpty() && key == null) body += "  \"$KEY\":"
        extra.forEach { body += "    - " + JSONObject.quote(it) }
        addGroup(imported, imports)
        addGroup(smart, packs)
        if (body.isNotEmpty()) {
            var insert = end
            if (key != null) {
                val tail = header.matchEntire(lines[key])!!.groupValues[1]
                if (tail.startsWith("[")) {
                    val comment = tail.substringAfterLast(']', "").trim()
                    require(']' in tail && (comment.isEmpty() || comment.startsWith('#'))) { "请先展开多行内联 packs 列表" }
                    lines[key] = lines[key].substringBefore(':') + ":" + if (comment.isEmpty()) "" else " $comment"
                    body.addAll(0, user.map { "    - " + JSONObject.quote(it) })
                    insert = key + 1
                } else {
                    require(tail.isEmpty() || tail.startsWith('#')) { "无法安全合并现有 packs 补丁" }
                    insert = (key + 1 until end).firstOrNull {
                        val line = lines[it]
                        line.isNotBlank() && !line.trimStart().startsWith('#') &&
                            line.takeWhile(Char::isWhitespace).length <= 2 && !line.trimStart().startsWith('-')
                    } ?: end
                }
            }
            lines.addAll(insert, body)
        }
        val result = lines.joinToString(newline).trimEnd() + newline
        val parsed = DictionaryPackFormat.yaml.parseToYamlNode(result) as YamlMap
        val actual = ((parsed.get<YamlNode>("patch") as? YamlMap)?.get<YamlNode>(KEY) as? YamlList)
            ?.items.orEmpty().map { (it as YamlScalar).content }
        require(actual == user + extra + imports + packs) { "词库补丁合并后条目不一致，拒绝写入" }
        return result
    }
}

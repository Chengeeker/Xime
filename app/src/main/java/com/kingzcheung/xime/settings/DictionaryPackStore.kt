package com.kingzcheung.xime.settings

import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlScalar
import com.kingzcheung.xime.dictionary.ImportedDictManager
import com.kingzcheung.xime.dictionary.SyllableForms
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class InstalledDictionaryPack(
    val id: String, val name: String, val version: String, val enabled: Boolean,
    val hash: String, val entryCount: Int, val sourceUrl: String = "", val license: String = "未声明", val noticeHash: String = "", val packageHash: String = "",
    val skippedVersion: String = "", val skippedHash: String = "",
) {
    val dictName: String get() = "xime_pack_$id"
    internal fun json(): JSONObject = JSONObject().put("id", id).put("name", name)
        .put("version", version).put("enabled", enabled).put("hash", hash)
        .put("entryCount", entryCount).put("sourceUrl", sourceUrl).put("license", license).put("noticeHash", noticeHash).put("packageHash", packageHash)
        .put("skippedVersion", skippedVersion).put("skippedHash", skippedHash)

    companion object {
        internal fun from(json: JSONObject) = InstalledDictionaryPack(json.getString("id"), json.getString("name"),
            json.getString("version"), json.getBoolean("enabled"), json.getString("hash"),
            json.getInt("entryCount"), json.optString("sourceUrl", ""), json.optString("license", "未声明"), json.optString("noticeHash", ""), json.optString("packageHash", ""),
            json.optString("skippedVersion", ""), json.optString("skippedHash", ""))
    }
}

internal class DictionaryDeploymentDeferred : Exception()

/** 只管理 xime_pack_* 源词典、Frost custom 补丁及相应部署产物，永不访问 UserDB。 */
internal class DictionaryPackStore(private val root: File, private val rime: File) {
    private val stateFile = File(root, "installed.json")
    private val pendingFile = File(root, "pending.json")
    private val transaction = File(root, "transaction")
    private val journal = File(transaction, "journal.json")
    private val previous = File(root, "previous")

    fun installed(): List<InstalledDictionaryPack> = packs(read(stateFile))
    fun pending(): List<InstalledDictionaryPack>? = pendingFile.takeIf(File::exists)?.let { packs(read(it)) }
    fun history(): List<String> = history(read(stateFile))
    private fun history(state: JSONObject): List<String> = state.optJSONArray("history")?.let { array ->
        (0 until minOf(array.length(), 100)).map(array::getString)
    }.orEmpty()
    private val restoreMarker = File(previous, "superseded-by-restore")
    fun canRollback(): Boolean = File(previous, "state.json").isFile && !restoreMarker.exists()

    private fun validateBackupFiles(pack: InstalledDictionaryPack) {
        source(pack)
        if (pack.noticeHash.isEmpty()) return // 旧版本没有单独保存许可文件。
        require(pack.noticeHash.matches(Regex("[a-f0-9]{64}"))) { "词库许可标识无效" }
        val path = "notices/${pack.noticeHash}.json"
        val file = File(root, path)
        require(file.canonicalFile == File(root.canonicalFile, path) && file.isFile &&
            SchemaManager.fileSha256(file) == pack.noticeHash) { "词库许可缺失或损坏" }
    }

    // 只修改临时目录。保留未出现在备份中的本机包，返回它们可能仍需使用的目录地址。
    internal fun prepareBackupRestore(stagedRoot: File): Set<String> {
        check(!transaction.exists()) { "词库部署事务尚未恢复，请重启 Xime 后重试" }
        check(!pendingFile.exists()) { "智能词库有待部署变更，请先在词库中心完成部署，再恢复备份" }
        val staged = DictionaryPackStore(stagedRoot, File(stagedRoot.parentFile, "rime"))
        fun entries(state: JSONObject): Map<String, JSONObject> {
            require(!state.has("packs") || state.optJSONArray("packs") != null) { "词库列表无效" }
            val list = state.optJSONArray("packs") ?: return emptyMap()
            return packs(state).mapIndexed { index, pack -> pack.id to list.getJSONObject(index) }.toMap()
        }
        val state = read(staged.stateFile)
        val localState = read(stateFile)
        val local = entries(localState)
        val incoming = entries(state)
        val extras = local - incoming.keys
        // 同名词库原位更新，避免改变现有 packs 的优先顺序。
        val merged = local + incoming
        require(merged.size <= 32) { "合并后专题词库超过 32 个，已停止恢复" }
        val current = local.mapValues { InstalledDictionaryPack.from(it.value) }
        val restored = merged.mapValues { InstalledDictionaryPack.from(it.value) }
        val overlays = File(stagedRoot.parentFile, "scheme-overlay").listFiles().orEmpty()
        // 旧备份或跨版本导出可能夹带清单以外的文件，不得改变同名的本机词典。
        val managed = restored.values.mapTo(hashSetOf()) { it.dictName + ".dict.yaml" }
        for (dir in listOf(staged.rime) + overlays) {
            for (file in dir.listFiles().orEmpty()) {
                if (!file.name.startsWith("xime_pack_") || !file.name.endsWith(".dict.yaml") || file.name in managed) continue
                val live = target(file.name)
                if (live.exists()) {
                    require(file.isFile && live.isFile && SchemaManager.fileSha256(file)?.let {
                        it == SchemaManager.fileSha256(live)
                    } == true) { "备份中的非托管同名词典与本机内容不同" }
                }
            }
        }
        for ((id, pack) in restored) {
            if (staged.stateFile.isFile) {
                (if (id in incoming) staged else this).validateBackupFiles(pack)
            }
            val path = "${pack.dictName}.dict.yaml"
            val replacement = staged.target(path)
            val live = target(path)
            if (replacement.exists()) staged.checkOwnership(replacement, pack)
            for (overlay in overlays) {
                val file = File(overlay, path)
                if (file.exists()) staged.checkOwnership(file, pack)
            }
            if (live.exists() && (staged.stateFile.isFile || replacement.exists())) {
                checkOwnership(live, if (replacement.exists()) current[id] ?: pack else pack)
            }
        }
        // 导出可能包含其他版本的文件，不能借同名散列覆盖本机回退材料。
        for (kind in listOf("sources", "notices")) {
            File(stagedRoot, kind).listFiles().orEmpty().forEach { file ->
                if (File(root, "$kind/${file.name}").exists()) {
                    require(SchemaManager.fileSha256(file) == file.name.substringBefore('.')) { "备份词库文件校验失败" }
                }
            }
        }
        if (!staged.stateFile.isFile) return emptySet()
        if (extras.isNotEmpty()) {
            val events = (history(localState) + history(state)).distinct()
                .sortedByDescending { it.substringBefore(' ').toLongOrNull() ?: 0L }.take(100)
            state.put("history", JSONArray(events))
            state.put("lastSuccess", maxOf(localState.optLong("lastSuccess", 0), state.optLong("lastSuccess", 0)))
            if (restored != current) addHistory(state, "从备份恢复 ${incoming.size} 个词库，保留本机 ${extras.size} 个词库")
        }
        if (merged.keys.toList() != incoming.keys.toList()) {
            staged.stateFile.writeText(state.put("packs", JSONArray(merged.values.toList())).toString())
        }
        if (canRollback() && restored != current) {
            val old = read(File(previous, "state.json"))
            val previousExtras = entries(old).filterKeys { it in extras }
            val back = merged + previousExtras
            check(staged.previous.mkdirs()) { "无法暂存词库回退状态" }
            if (back.mapValues { InstalledDictionaryPack.from(it.value) } == restored) {
                staged.restoreMarker.writeText("1")
            } else {
                // 回退仅切换保留包的旧版本，刚恢复的包保持原样。
                previousExtras.values.forEach { validateBackupFiles(InstalledDictionaryPack.from(it)) }
                File(staged.previous, "state.json").writeText(old.put("packs", JSONArray(back.values.toList())).toString())
            }
        }
        return extras.keys.mapNotNull { current.getValue(it).sourceUrl.takeIf(String::isNotBlank) }.toSet()
    }
    fun lastSuccess(): Long = read(stateFile).optLong("lastSuccess", 0)

    private fun unchanged(old: InstalledDictionaryPack?, preview: DictionaryPackPreview, hash: String, noticeHash: String): Boolean =
        old != null && old.version == preview.version && old.hash == hash && old.noticeHash == noticeHash &&
            old.license == preview.license && (old.sourceUrl.isBlank() ||
            (old.packageHash.isNotEmpty() && old.packageHash == preview.packageHash))

    fun inspectPreview(preview: DictionaryPackPreview): DictionaryPackPreview {
        val target = (pending() ?: installed()).find { it.id == preview.id }
        val inspected = preview.copy(replaces = target, unchanged = false)
        if (!preview.canInstall) return inspected
        return try {
            validateSyllables(preview.entries)
            if (target == null || target.version != preview.version) inspected else inspected.copy(
                unchanged = unchanged(target, preview, DictionaryPackFormat.sha256(preview.source().toByteArray()),
                    DictionaryPackFormat.sha256(preview.notices())),
            )
        } catch (failure: IllegalArgumentException) {
            inspected.copy(errors = listOf(failure.message ?: "白霜音节校验失败"))
        }
    }

    // 用户确认前不持锁，安装时再核对其看到的版本和启停状态。
    fun stagePreview(preview: DictionaryPackPreview) {
        val current = (pending() ?: installed()).find { it.id == preview.id }
        check(current == preview.replaces) { "预览后词库已更改，本次安装已取消。请重新导入并核对。" }
        stage(preview)
    }

    // 下载时不持有部署锁。重新进入词库互斥区后，尊重下载期间的卸载、停用或回退。
    fun stageDownload(preview: DictionaryPackPreview, url: String, expected: InstalledDictionaryPack?) {
        val actual = (pending() ?: installed()).find { it.id == preview.id }
        check(actual == expected) { "下载期间词库状态已更改，本次安装已取消" }
        stage(preview, url)
    }

    fun stage(preview: DictionaryPackPreview, sourceUrl: String = "") {
        require(preview.canInstall) { "导入包含非法行，不能安装" }
        validateSyllables(preview.entries)
        val source = preview.source().toByteArray(Charsets.UTF_8)
        require(rime.usableSpace >= source.size * 3L + 8L * 1024 * 1024) { "可用存储不足，已停止词库暂存" }
        val hash = DictionaryPackFormat.sha256(source)
        val notices = preview.notices()
        val noticeHash = DictionaryPackFormat.sha256(notices)
        val list = (pending() ?: installed()).toMutableList()
        val old = list.find { it.id == preview.id }
        // 手动替换的内容只归本地管理。重复选择原包时保留订阅、回退记录与上一版本。
        if (sourceUrl.isBlank() && unchanged(old, preview, hash, noticeHash)) return
        val next = InstalledDictionaryPack(preview.id, preview.name, preview.version, old?.enabled ?: true,
            hash, preview.entries.size, sourceUrl, preview.license, noticeHash, preview.packageHash)
        if (old == null) list += next else list[list.indexOf(old)] = next
        require(list.size <= 32) { "专题词库最多安装 32 个" }
        atomic(File(root, "sources/$hash.dict.yaml"), source)
        atomic(File(root, "notices/$noticeHash.json"), notices)
        stageList(list, "暂存 ${preview.name} ${preview.version}")
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val list = pending() ?: installed()
        require(list.any { it.id == id }) { "词库不存在" }
        stageList(list.map { if (it.id == id) it.copy(enabled = enabled) else it }, if (enabled) "启用 $id" else "停用 $id")
    }

    fun uninstall(id: String) {
        val list = pending() ?: installed()
        require(list.any { it.id == id }) { "词库不存在" }
        stageList(list.filterNot { it.id == id }, "卸载 $id")
    }

    fun rollback() {
        require(canRollback()) { "没有可恢复的上一版本" }
        val current = installed().associateBy { it.id }
        val restored = packs(read(File(previous, "state.json"))).map { old ->
            val removed = current[old.id]
            if (removed != null && old.sourceUrl.isNotEmpty() && removed.sourceUrl == old.sourceUrl && removed.version != old.version) {
                old.copy(skippedVersion = removed.version, skippedHash = removed.packageHash)
            } else old
        }
        stageList(restored, "恢复上一版本")
    }

    private fun stageList(list: List<InstalledDictionaryPack>, action: String) {
        require(!journal.exists()) { "有未恢复的部署事务，请重新启动 Xime" }
        list.forEach {
            require(it.id.matches(Regex("[a-z][a-z0-9_-]{0,63}")) && it.hash.matches(Regex("[a-f0-9]{64}"))) { "托管词库状态损坏" }
            require(File(root, "sources/${it.hash}.dict.yaml").isFile) { "暂存词典源文件缺失" }
            require(it.noticeHash.isEmpty() || (it.noticeHash.matches(Regex("[a-f0-9]{64}")) && File(root, "notices/${it.noticeHash}.json").isFile)) { "词库许可文件缺失" }
        }
        atomic(pendingFile, JSONObject().put("packs", JSONArray(list.map { it.json() })).put("action", action).toString().toByteArray())
    }

    fun schemas(only: Collection<String>? = null): List<String> = rime.listFiles().orEmpty().filter {
        it.name.endsWith(".schema.yaml") && (only == null || it.name.removeSuffix(".schema.yaml") in only)
    }.mapNotNull { file ->
        val config = runCatching { DictionaryPackFormat.yaml.parseToYamlNode(file.readText()) as? YamlMap }.getOrNull()
        val translator = config?.get<YamlNode>("translator") as? YamlMap ?: return@mapNotNull null
        if ((translator.get<YamlNode>("dictionary") as? YamlScalar)?.content != "rime_frost") return@mapNotNull null
        val schema = config.get<YamlNode>("schema") as? YamlMap ?: return@mapNotNull null
        val id = (schema.get<YamlNode>("schema_id") as? YamlScalar)?.content ?: return@mapNotNull null
        id.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) && file.name == "$it.schema.yaml" }
    }.sorted()

    private fun source(pack: InstalledDictionaryPack): ByteArray {
        val file = File(root, "sources/${pack.hash}.dict.yaml")
        require(file.canonicalFile == File(root.canonicalFile, "sources/${pack.hash}.dict.yaml") && file.isFile) { "托管词典源文件缺失或路径异常" }
        val bytes = file.inputStream().use { DictionaryPackFormat.readBounded(it, DictionaryPackFormat.MAX_EXPANDED) }
        require(DictionaryPackFormat.sha256(bytes) == pack.hash) { "托管词典源文件校验失败" }
        // 私有源文件也能来自备份，写回前只接受本机转换能产生的独立词条表。
        val preview = DictionaryPackFormat.parseStoredSource(bytes, file.name).copy(id = pack.id, version = pack.version)
        require(preview.canInstall && preview.entries.size == pack.entryCount &&
            preview.source().toByteArray().contentEquals(bytes)) { "备份词典内容不符合托管格式" }
        return bytes
    }

    private fun checkOwnership(file: File, pack: InstalledDictionaryPack) {
        require(file.isFile && file.length() <= DictionaryPackFormat.MAX_EXPANDED &&
            SchemaManager.fileSha256(file) == pack.hash) { "${file.name} 已被外部修改，拒绝覆盖或重新挂载" }
    }

    private fun validTable(pack: InstalledDictionaryPack): Boolean =
        ImportedDictManager.tableEntryCount(target("build/${pack.dictName}.table.bin")) == pack.entryCount

    fun missingDeployments(ids: List<String>, installed: List<InstalledDictionaryPack>): Set<String> {
        val active = installed.filter { it.enabled }
        if (ids.isEmpty() || active.isEmpty()) return emptySet()
        val mounted = ids.map { id ->
            val file = target("build/$id.schema.yaml")
            val text = if (file.isFile) file.readText() else ""
            if (SyllableForms.parseDictionaryName(text) == "rime_frost") ImportedDictManager.parsePacks(text, "translator")
            else emptyList()
        }
        return active.filter { pack ->
            !target("${pack.dictName}.dict.yaml").isFile || !validTable(pack) || mounted.any { pack.dictName !in it }
        }.mapTo(linkedSetOf()) { it.id }
    }

    /** 方案重建只恢复已提交状态。正在部署时由事务负责，不能把旧版本重新写回。 */
    fun reconcile(enabled: Collection<String>): Boolean {
        if (!stateFile.isFile || journal.exists()) return false
        val committed = installed()
        if (committed.isEmpty()) return false
        val ids = schemas()
        if (ids.isEmpty()) return false
        val active = committed.filter { it.enabled }
        val names = active.map { it.dictName }
        val owned = committed.map { it.dictName }.toSet()
        var changed = false
        for (pack in active) {
            val live = target("${pack.dictName}.dict.yaml")
            if (!live.exists()) {
                atomic(live, source(pack))
                changed = true
            } else checkOwnership(live, pack)
        }
        val missingTable = ids.any { it in enabled } && active.any { !validTable(it) }
        for (id in ids) {
            val file = target("$id.custom.yaml")
            val original = if (file.exists()) file.readText() else ""
            val next = ManagedDictionaryPackPatch.merge(original, names, owned)
            val compiled = target("build/$id.schema.yaml")
            val stale = id in enabled && (!compiled.isFile ||
                ImportedDictManager.parsePacks(compiled.readText(), "translator").filter { it in owned } != names)
            if (next != original || stale || (missingTable && id in enabled)) {
                Files.deleteIfExists(compiled.toPath())
                if (next != original) SchemaCustomPatch.write(file, next)
                changed = true
            }
        }
        if (missingTable) active.filterNot(::validTable).forEach {
            Files.deleteIfExists(target("build/${it.dictName}.table.bin").toPath())
        }
        return changed
    }

    fun apply(deploy: () -> Boolean, verify: (List<String>, List<InstalledDictionaryPack>) -> Boolean): Boolean {
        if (!pendingFile.exists()) return false
        require(!journal.exists()) { "部署事务尚未恢复" }
        val desiredState = read(pendingFile)
        val desired = packs(desiredState)
        val current = installed()
        val schemaIds = schemas()
        require(schemaIds.isNotEmpty()) { "未安装使用 rime_frost 主词典的白霜方案" }
        val active = desired.filter { it.enabled }
        val changedSources = desired.filter { pack ->
            current.none { it.id == pack.id && it.hash == pack.hash } || !target("${pack.dictName}.dict.yaml").isFile
        }
        val rebuild = active.filter { it in changedSources || current.none { old -> old.id == it.id && old.enabled } || !validTable(it) }
        val patches = schemaIds.associateWith { id ->
            val file = target("$id.custom.yaml")
            ManagedDictionaryPackPatch.merge(if (file.exists()) file.readText() else "", active.map { it.dictName }, (current + desired).map { it.dictName }.toSet())
        }
        (current + desired).distinctBy { it.id }.forEach { pack ->
            val live = target("${pack.dictName}.dict.yaml")
            if (live.exists()) {
                val installed = current.find { it.id == pack.id } ?: error("已有非托管同名源词典：${live.name}")
                checkOwnership(live, installed)
            }
        }
        val paths = linkedSetOf<String>()
        (current + desired).distinctBy { it.id }.forEach {
            paths += "${it.dictName}.dict.yaml"
            paths += "build/${it.dictName}.table.bin"
            paths += "build/${it.dictName}.reverse.bin"
        }
        schemaIds.forEach { paths += "$it.custom.yaml"; paths += "build/$it.schema.yaml"; paths += "build/$it.prism.bin" }
        paths += "build/rime_frost.prism.bin"
        val spaceNeeded = paths.sumOf { target(it).length() } + desired.sumOf { File(root, "sources/${it.hash}.dict.yaml").length() } + 16L * 1024 * 1024
        require(rime.usableSpace >= spaceNeeded) { "存储空间不足以保留回退快照，已停止部署" }
        transaction.mkdirs()
        atomic(File(transaction, "state.json"), read(stateFile).toString().toByteArray())
        val files = JSONArray()
        paths.forEach { path ->
            val original = target(path)
            files.put(JSONObject().put("path", path).put("exists", original.exists()))
            if (original.exists()) original.copyTo(File(transaction, "files/$path").also { it.parentFile?.mkdirs() }, overwrite = true)
        }
        atomic(journal, JSONObject().put("files", files).put("committed", false).toString().toByteArray())
        try {
            current.filter { it.id !in desired.map { pack -> pack.id } }.forEach {
                target("${it.dictName}.dict.yaml").delete()
                target("build/${it.dictName}.table.bin").delete()
                target("build/${it.dictName}.reverse.bin").delete()
            }
            changedSources.forEach { pack -> atomic(target("${pack.dictName}.dict.yaml"), source(pack)) }
            patches.forEach { (id, text) ->
                val file = target("$id.custom.yaml")
                if (text != (if (file.exists()) file.readText() else "")) SchemaCustomPatch.write(file, text)
            }
            // librime 的配置时间戳精确到秒；仅移除目标编译配置，避免快速启停复用旧 packs。
            schemaIds.forEach { id ->
                val compiled = target("build/$id.schema.yaml")
                check(!compiled.exists() || compiled.delete()) { "无法更新方案编译配置：$id" }
            }
            // pack 编译出错可能仍返回 true；移除旧托管产物，避免把旧表误判为新版本。
            rebuild.forEach { pack ->
                listOf("table.bin", "reverse.bin").forEach { suffix ->
                    val compiled = target("build/${pack.dictName}.$suffix")
                    check(!compiled.exists() || compiled.delete()) { "无法更新词库编译产物：${pack.id}" }
                }
            }
            require(deploy()) { "Rime 未完成增量部署" }
            require(active.all(::validTable) && verify(schemaIds, active)) { "扩展词典编译条数或方案挂载校验失败" }
            val newState = read(stateFile).put("packs", JSONArray(desired.map { it.json() }))
                .put("lastSuccess", System.currentTimeMillis())
            addHistory(newState, desiredState.optString("action", "词库变更") + "：部署成功")
            atomic(stateFile, newState.toString().toByteArray())
            atomic(journal, JSONObject().put("files", files).put("committed", true).toString().toByteArray())
            pendingFile.delete()
            previous.deleteRecursively()
            check(transaction.renameTo(previous)) { "无法保存上一版本回退快照" }
            pruneSources()
            return true
        } catch (failure: Exception) {
            restore(transaction)
            if (failure is DictionaryDeploymentDeferred) {
                transaction.deleteRecursively()
                throw failure
            }
            pendingFile.delete()
            val state = read(stateFile)
            addHistory(state, "部署失败并恢复原文件：${failure.message}")
            atomic(stateFile, state.toString().toByteArray())
            transaction.deleteRecursively()
            pruneSources()
            throw failure
        }
    }

    fun recover() {
        if (!journal.exists()) {
            if (transaction.exists()) transaction.deleteRecursively()
            return
        }
        if (!read(journal).optBoolean("committed", false)) {
            restore(transaction)
            val state = read(stateFile)
            addHistory(state, "上次部署中断，已恢复原词库")
            atomic(stateFile, state.toString().toByteArray())
            Files.deleteIfExists(pendingFile.toPath())
            transaction.deleteRecursively()
        } else {
            Files.deleteIfExists(pendingFile.toPath())
            previous.deleteRecursively()
            check(transaction.renameTo(previous)) { "无法恢复已提交的词库快照" }
        }
        pruneSources()
    }

    private fun restore(directory: File) {
        val files = read(File(directory, "journal.json")).getJSONArray("files")
        for (index in 0 until files.length()) {
            val record = files.getJSONObject(index)
            val path = record.getString("path")
            val live = target(path)
            if (record.getBoolean("exists")) atomic(live, File(directory, "files/$path").readBytes()) else live.delete()
        }
        atomic(stateFile, File(directory, "state.json").readBytes())
    }

    private fun target(relative: String): File {
        require(relative.matches(Regex("(?:xime_pack_[a-z][a-z0-9_-]*\\.dict\\.yaml|[A-Za-z0-9_-]+\\.custom\\.yaml|build/[A-Za-z0-9_-]+\\.(?:schema\\.yaml|prism\\.bin|table\\.bin|reverse\\.bin))"))) { "非法托管文件路径" }
        return File(rime, relative).also {
            require(it.canonicalFile == File(rime.canonicalFile, relative)) { "托管路径不能指向其他文件" }
        }
    }

    private fun validateSyllables(entries: List<DictEntry>) {
        val missing = linkedSetOf<String>()
        entries.forEach { missing.addAll(it.code.split(' ')) }
        val seen = hashSetOf<String>()
        val base = rime.canonicalPath + File.separator
        fun collect(name: String, depth: Int) {
            if (!seen.add(name)) return
            require(depth <= 16 && seen.size <= 256) { "主词典引用过多" }
            val source = File(rime, "$name.dict.yaml")
            require(source.canonicalPath.startsWith(base) && source.isFile) { "白霜主词典来源缺失：$name" }
            val header = StringBuilder()
            source.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: error("白霜主词典头部未结束：$name")
                    if (line.trim() == "...") break
                    require(header.length + line.length <= 65536) { "主词典头部异常" }
                    header.appendLine(line)
                }
                // 通常第一张字表即可覆盖。仍检查后续引用存在，不再扫描无关的词条。
                while (missing.isNotEmpty()) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank() || line.startsWith('#')) continue
                    val first = line.indexOf('\t')
                    if (first < 0) continue
                    val end = line.indexOf('\t', first + 1).let { if (it < 0) line.length else it }
                    val code = line.substring(first + 1, end).trim()
                    if (' ' in code) code.split(' ').forEach { missing.remove(it) } else missing.remove(code)
                }
            }
            DictionaryHelper.parseImportTables(header.toString()).forEach { collect(it, depth + 1) }
        }
        collect("rime_frost", 0)
        require(missing.isEmpty()) {
            val examples = entries.asSequence().filter { it.code.split(' ').any(missing::contains) }
                .take(4).joinToString("、") { "「${it.word}」" }
            "拼音不在本机白霜主词典音节表中：${missing.take(20).joinToString()}。请核对${examples}的拼音。"
        }
    }

    private fun pruneSources() {
        val referenced = (installed() + packs(read(File(previous, "state.json")))).map { it.hash }.toSet()
        File(root, "sources").listFiles().orEmpty().filter { it.name.removeSuffix(".dict.yaml") !in referenced }.forEach(File::delete)
        val noticeHashes = (installed() + packs(read(File(previous, "state.json")))).map { it.noticeHash }.toSet()
        File(root, "notices").listFiles().orEmpty().filter { it.name.removeSuffix(".json") !in noticeHashes }.forEach(File::delete)
    }

    private fun packs(state: JSONObject): List<InstalledDictionaryPack> = state.optJSONArray("packs")?.let { list ->
        require(list.length() <= 32) { "托管词库数量异常" }
        val seen = mutableSetOf<String>()
        (0 until list.length()).map {
            val pack = InstalledDictionaryPack.from(list.getJSONObject(it))
            require(pack.id.matches(Regex("[a-z][a-z0-9_-]{0,63}")) && seen.add(pack.id) &&
                pack.hash.matches(Regex("[a-f0-9]{64}")) && pack.version.matches(Regex("[A-Za-z0-9.+_-]{1,96}")) &&
                pack.entryCount in 1..100_000) { "托管词库状态损坏" }
            pack
        }
    }.orEmpty()

    private fun read(file: File): JSONObject = if (file.exists()) JSONObject(file.readText()) else JSONObject()
    private fun addHistory(state: JSONObject, event: String) {
        val old = state.optJSONArray("history") ?: JSONArray()
        val history = JSONArray().put("${System.currentTimeMillis()} $event")
        for (index in 0 until minOf(old.length(), 99)) history.put(old.getString(index))
        state.put("history", history)
    }

    private fun atomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        java.io.FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

}

package com.kingzcheung.xime.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.scheme.SchemeDeployer
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class DictionaryPackSnapshot(
    val installed: List<InstalledDictionaryPack>,
    val pending: List<InstalledDictionaryPack>?,
    val history: List<String>,
    val canRollback: Boolean,
    val lastSuccess: Long = 0,
    val enabledFrostSchemas: List<String>? = null,
    val currentSchema: String = "",
    val needsRepair: Set<String> = emptySet(),
) {
    internal val needsSchema get() = enabledFrostSchemas?.isEmpty() == true
    internal val usingOtherSchema get() = !enabledFrostSchemas.isNullOrEmpty() &&
        currentSchema.isNotBlank() && currentSchema !in enabledFrostSchemas.orEmpty()

    internal fun hasPendingChange(id: String): Boolean = pending?.let { desired ->
        desired.find { it.id == id } != installed.find { it.id == id }
    } ?: false

    internal fun catalogState(entry: CloudDictionary): CatalogInstallationState {
        if (hasPendingChange(entry.id)) return if (needsSchema) CatalogInstallationState.NEEDS_SCHEMA
            else CatalogInstallationState.WAITING_DEPLOYMENT
        val current = installed.find { it.id == entry.id } ?: return CatalogInstallationState.AVAILABLE
        if (current.sourceUrl.isBlank()) return CatalogInstallationState.LOCAL_COPY
        if (current.sourceUrl == entry.manifestUrl) {
            if (DictionaryCatalog.hashConflict(entry, current)) return CatalogInstallationState.HASH_CONFLICT
            if (current.skippedVersion == entry.version) return CatalogInstallationState.ROLLED_BACK
        } else return CatalogInstallationState.OTHER_SOURCE
        if (current.version != entry.version || current.packageHash != entry.sha256) {
            return CatalogInstallationState.UPDATE_AVAILABLE
        }
        return when {
            !current.enabled -> CatalogInstallationState.DISABLED
            needsSchema -> CatalogInstallationState.NEEDS_SCHEMA
            current.id in needsRepair -> CatalogInstallationState.NEEDS_REPAIR
            else -> CatalogInstallationState.ENABLED
        }
    }
}

internal enum class CatalogInstallationState {
    AVAILABLE, UPDATE_AVAILABLE, WAITING_DEPLOYMENT, NEEDS_SCHEMA, NEEDS_REPAIR, ENABLED, DISABLED,
    ROLLED_BACK, HASH_CONFLICT, OTHER_SOURCE, LOCAL_COPY,
}

object DictionaryPackManager {
    private val mutex = Mutex()
    private val revision = MutableStateFlow(0L)
    internal val stateRevision = revision.asStateFlow()
    @Volatile private var inputActive = false

    internal fun onSchemasDeployed() {
        revision.value += 1
    }

    fun setInputActive(active: Boolean) { inputActive = active }
    private fun store(context: Context) = DictionaryPackStore(File(context.filesDir, "dictionary-packs"), SchemaManager.getRimeDir(context))

    // 恢复落盘与词库暂存、部署共用锁顺序。繁忙时让本次恢复安全退出。
    internal fun <T> withBackupRestoreLock(block: () -> T): T {
        check(mutex.tryLock()) { "智能词库正在处理变更，请稍后再恢复备份" }
        try {
            return RimeConfigHelper.withDeploymentLock(block)
        } finally {
            mutex.unlock()
        }
    }

    fun recoverBeforeInitialization(context: Context) {
        RimeConfigHelper.withDeploymentLock {
            if (!RimeEngine.isInitialized()) store(context).recover()
        }
    }

    internal fun reconcileBeforeDeployment(context: Context): Boolean {
        return try {
            store(context).reconcile(SchemaManager.getEnabledSchemas(context))
        } catch (failure: Exception) {
            FileLogger.w("DictionaryPacks", "无法重建托管词库，保留原文件", failure)
            false
        }
    }

    suspend fun snapshot(context: Context, inspectDeployment: Boolean = false): DictionaryPackSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            val store = store(context)
            val snapshot = DictionaryPackSnapshot(store.installed(), store.pending(), store.history(), store.canRollback(), store.lastSuccess())
            if (!inspectDeployment) return@withLock snapshot
            RimeConfigHelper.withDeploymentLock {
                val enabled = store.schemas(SchemaManager.getEnabledSchemas(context))
                snapshot.copy(enabledFrostSchemas = enabled, currentSchema = SettingsPreferences.getCurrentSchema(context),
                    needsRepair = store.missingDeployments(enabled, snapshot.installed))
            }
        }
    }

    suspend fun preview(context: Context, uri: Uri): DictionaryPackPreview = withContext(Dispatchers.IO) {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        val excel = name.endsWith(".xlsx", true) || context.contentResolver.getType(uri) == DictionaryXlsx.MIME
        val limit = if (excel) DictionaryXlsx.LIMIT else DictionaryPackFormat.MAX_DOWNLOAD
        val bytes = context.contentResolver.openInputStream(uri)?.use { DictionaryPackFormat.readBounded(it, limit) }
            ?: error("无法读取所选文件")
        val fileName = if (excel && !name.endsWith(".xlsx", true)) "$name.xlsx" else name
        val parsed = DictionaryPackFormat.parseLocal(bytes, fileName, phraseSource = { context.assets.open(DictionaryTable.FROST_BASE) }) {
            DictionaryTable.frostReadings(context.assets.open(DictionaryTable.FROST))
        }
        inspectPreview(context, parsed)
    }

    internal suspend fun inspectPreview(context: Context, preview: DictionaryPackPreview) = withContext(Dispatchers.IO) {
        mutex.withLock {
            RimeConfigHelper.withDeploymentLock { store(context).inspectPreview(preview) }
        }
    }

    internal suspend fun stagePreview(context: Context, preview: DictionaryPackPreview) = withContext(Dispatchers.IO) {
        mutex.withLock {
            RimeConfigHelper.withDeploymentLock { store(context).stagePreview(preview) }
            revision.value += 1
        }
    }

    suspend fun saveTemplate(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        context.assets.open(DictionaryXlsx.ASSET).use { source ->
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入所选位置")
            output.use { source.copyTo(it) }
        }
    }

    suspend fun stage(context: Context, preview: DictionaryPackPreview, sourceUrl: String = "") = withContext(Dispatchers.IO) {
        mutex.withLock { store(context).stage(preview, sourceUrl); revision.value += 1 }
    }
    internal suspend fun stageDownload(
        context: Context, preview: DictionaryPackPreview, url: String, expected: InstalledDictionaryPack?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            store(context).stageDownload(preview, url, expected)
            revision.value += 1
        }
    }
    suspend fun setEnabled(context: Context, id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock { store(context).setEnabled(id, enabled); revision.value += 1 }
    }
    suspend fun uninstall(context: Context, id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { store(context).uninstall(id); revision.value += 1 }
    }
    suspend fun rollback(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock { store(context).rollback(); revision.value += 1 }
    }

    suspend fun applyPending(context: Context): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            RimeConfigHelper.withDeploymentLock { applyWhenIdle(context) }
        }
    }

    private fun applyWhenIdle(context: Context): String {
        val store = store(context)
        val pending = store.pending() ?: return "没有待部署变更"
        if (!RimeEngine.isInitialized()) return "已暂存，等待输入法引擎初始化"
        if (inputActive) return "已暂存，输入会话结束后部署"
        val enabledFrostSchemas = store.schemas(SchemaManager.getEnabledSchemas(context))
        if (enabledFrostSchemas.isEmpty()) return "已暂存，启用白霜方案后返回这里即可部署"
        val engine = RimeEngine.getInstance()
        if (!RimeEngine.rimeLock.tryLock()) return "已暂存，等待输入法引擎空闲"
        try {
            if (inputActive || engine.isMaintaining() || engine.getInput().isNotEmpty()) return "已暂存，输入会话结束后部署"
            val schema = engine.getCurrentSchema()
            val managedNames = (store.installed() + pending).map { it.dictName }.toSet()
            var attempted = false
            try {
                store.apply(deploy = {
                    if (inputActive) throw DictionaryDeploymentDeferred()
                    attempted = true
                    SchemeDeployer.deploy(context, force = false).ok
                }, verify = { _, active ->
                    enabledFrostSchemas.all { id ->
                        engine.getSchemaDictionary(id) == "rime_frost" &&
                            engine.getSchemaPacks(id).filter { it in managedNames } == active.map { it.dictName }
                    }
                })
                return "词库已编译并部署"
            } catch (_: DictionaryDeploymentDeferred) {
                return "已暂存，输入会话结束后部署"
            } catch (failure: Exception) {
                // 编译通过但校验失败时，磁盘已恢复，内存会话也必须重新加载旧词库。
                if (attempted && !inputActive && !engine.isMaintaining() && store.pending() == null) {
                    runCatching { SchemeDeployer.deploy(context) }.onFailure(failure::addSuppressed)
                }
                throw failure
            } finally {
                revision.value += 1
                if (attempted && !inputActive && schema.isNotBlank() && !engine.isMaintaining()) engine.switchSchema(schema)
            }
        } finally {
            RimeEngine.rimeLock.unlock()
        }
    }
}

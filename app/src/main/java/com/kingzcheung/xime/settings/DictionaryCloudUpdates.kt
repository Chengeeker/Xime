package com.kingzcheung.xime.settings

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.net.ProxySelector
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

data class DictionaryCloudState(
    val subscriptions: List<String>, val automatic: Boolean, val frequencyHours: Long,
    val catalog: List<CloudDictionary>, val lastCheck: Long, val error: String,
    val lastAttempt: Long = 0,
) {
    internal fun shouldRefreshOnOpen(now: Long): Boolean {
        if (subscriptions.isEmpty()) return false
        if (lastAttempt > 0 && error.isNotEmpty() && now - lastAttempt in 0 until TimeUnit.MINUTES.toMillis(15)) return false
        return lastCheck <= 0 || now < lastCheck || now - lastCheck >= TimeUnit.HOURS.toMillis(6) ||
            subscriptions.any { url -> catalog.none { it.manifestUrl == url } }
    }
}

object DictionaryCloudUpdates {
    private const val WORK = "xime-dictionary-updates"
    private val mutex = Mutex()
    private fun prefs(context: Context) = context.getSharedPreferences("xime_dictionary_updates", Context.MODE_PRIVATE)
    internal fun subscriptions(context: Context): List<String> = JSONArray(prefs(context).getString("subscriptions", "[\"https://xime-dictionaries.pages.dev/manifest.json\"]")).let { array ->
        (0 until array.length()).map(array::getString)
    }
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }

    internal fun fetch(url: String, limit: Int): ByteArray {
        var current = DictionaryCatalog.httpsUrl(url).toString()
        repeat(4) { hop ->
            val uri = DictionaryCatalog.httpsUrl(current)
            require(Dns.SYSTEM.lookup(uri.host).all(DictionaryCatalog::publicAddress)) { "词库域名指向私有网络，已拒绝下载" }
            val proxyHosts = ProxySelector.getDefault()?.select(uri).orEmpty().mapNotNull { (it.address() as? InetSocketAddress)?.hostString }.toSet()
            val requestClient = client.newBuilder().dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(hostname).also { addresses ->
                    if (hostname !in proxyHosts && addresses.any { !DictionaryCatalog.publicAddress(it) }) {
                        throw UnknownHostException("词库域名指向私有网络，已拒绝连接")
                    }
                }
            }).build()
            requestClient.newCall(Request.Builder().url(current).header("User-Agent", "Xime-Dictionaries-Android/1.0").get().build()).execute().use { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    require(hop < 3) { "词库下载重定向次数过多" }
                    val location = response.header("Location") ?: error("词库服务器重定向缺少地址")
                    current = DictionaryCatalog.httpsUrl(java.net.URI(current).resolve(location).toString()).toString()
                } else {
                    require(response.isSuccessful) { "词库服务器返回 HTTP ${response.code}；本次更新已停止" }
                    require(response.body.contentLength() <= limit) { "服务器文件超过下载限制" }
                    return response.body.byteStream().use { DictionaryPackFormat.readBounded(it, limit) }
                }
            }
        }
        error("词库下载失败")
    }

    internal fun readCatalog(file: File, url: String): List<CloudDictionary> = try {
        if (!file.isFile || file.length() > DictionaryCatalog.MAX_MANIFEST) emptyList() else
            DictionaryCatalog.parse(file.inputStream().use { DictionaryPackFormat.readBounded(it, DictionaryCatalog.MAX_MANIFEST) }, url)
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun state(context: Context): DictionaryCloudState = withContext(Dispatchers.IO) {
        val urls = subscriptions(context)
        val catalog = urls.flatMap { url -> readCatalog(cacheFile(context, url), url) }
        val prefs = prefs(context)
        DictionaryCloudState(urls, prefs.getBoolean("automatic", false), prefs.getLong("hours", 24), catalog,
            prefs.getLong("lastCheck", 0), prefs.getString("error", "").orEmpty(), prefs.getLong("lastAttempt", 0))
    }

    suspend fun subscribe(context: Context, rawUrl: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val url = DictionaryCatalog.httpsUrl(rawUrl.trim()).toString()
            val list = (subscriptions(context) + url).distinct()
            require(list.size <= 8) { "最多订阅 8 个词库目录" }
            val bytes = fetch(url, DictionaryCatalog.MAX_MANIFEST)
            cacheCatalog(cacheFile(context, url), url, bytes)
            check(prefs(context).edit().putString("subscriptions", JSONArray(list).toString()).remove("error").commit()) {
                "无法保存词库订阅"
            }
            schedule(context)
        }
    }

    suspend fun unsubscribe(context: Context, url: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(prefs(context).edit().putString("subscriptions", JSONArray(subscriptions(context).filterNot { it == url }).toString())
                .remove("error").commit()) { "无法保存词库订阅" }
            cacheFile(context, url).delete()
            schedule(context)
        }
    }

    suspend fun configure(context: Context, automatic: Boolean, hours: Long) = withContext(Dispatchers.IO) {
        require(hours in setOf(6L, 24L, 168L))
        check(prefs(context).edit().putBoolean("automatic", automatic).putLong("hours", hours).commit()) {
            "无法保存自动更新设置"
        }
        schedule(context)
    }

    fun schedule(context: Context) {
        val prefs = prefs(context)
        val work = WorkManager.getInstance(context)
        if (!prefs.getBoolean("automatic", false) || subscriptions(context).isEmpty()) { work.cancelUniqueWork(WORK); return }
        val hours = prefs.getLong("hours", 24).takeIf { it in setOf(6L, 24L, 168L) } ?: 24L
        val request = PeriodicWorkRequestBuilder<DictionaryUpdateWorker>(hours, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    // 解析成功后才原子替换缓存。网络、格式或存储异常均保留上次可用目录。
    internal fun cacheCatalog(file: File, url: String, bytes: ByteArray): List<CloudDictionary> {
        val catalog = DictionaryCatalog.parse(bytes, url)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        return catalog
    }

    internal data class CheckResult(val changes: Int, val warning: String = "", val retry: Boolean = false)

    internal suspend fun checkSources(
        urls: List<String>, automatic: Boolean,
        load: suspend (String) -> List<CloudDictionary>,
        snapshot: suspend () -> DictionaryPackSnapshot,
        download: suspend (CloudDictionary, InstalledDictionaryPack) -> Unit,
        deploy: suspend () -> Unit,
    ): CheckResult {
        require(urls.isNotEmpty()) { "请先添加 HTTPS 词库目录订阅" }
        val unavailable = mutableListOf<Int>()
        var changes = 0
        var conflicts = 0
        var failures = 0
        var attempts = 0
        var reserved = 0L
        for ((index, url) in urls.withIndex()) {
            currentCoroutineContext().ensureActive()
            val catalog = try {
                load(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unavailable += index + 1
                continue
            }
            currentCoroutineContext().ensureActive()
            val state = snapshot()
            val installed = state.pending ?: state.installed
            for (entry in catalog) {
                // 优先完成已确认的安装、启停或回退，旧目录不能覆盖待部署的版本。
                if (state.hasPendingChange(entry.id)) continue
                val current = installed.find { it.id == entry.id && it.sourceUrl == url } ?: continue
                if (DictionaryCatalog.hashConflict(entry, current)) {
                    conflicts++
                    continue
                }
                if (!DictionaryCatalog.needsUpdate(entry, current, automatic)) continue
                changes++
                if (!automatic || attempts >= 4 || reserved + entry.size > 24L * 1024 * 1024) continue
                // 即使校验或下载失败也消耗本轮预算，避免在错误源上反复下载。
                currentCoroutineContext().ensureActive()
                attempts++
                reserved += entry.size
                try {
                    download(entry, current)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failures++
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val checked = urls.size - unavailable.size
        if (automatic && checked > 0) deploy()
        if (unavailable.isEmpty() && conflicts == 0 && failures == 0) return CheckResult(changes)
        val warning = buildString {
            if (unavailable.isNotEmpty()) append("第 ${unavailable.joinToString("、")} 个订阅未能刷新，保留原缓存。")
            if (conflicts > 0) append("$conflicts 个词库同一版本的包校验值发生变化，已拒绝。")
            if (failures > 0) append("$failures 个词库下载、校验或暂存失败。")
            if (checked == 0) append("请检查网络和订阅地址。已安装的词库仍可离线使用。")
            else if (!automatic && changes > 0) append("另发现 $changes 个可用更新。")
        }
        val retry = checked == 0 || (attempts > 0 && failures == attempts)
        return CheckResult(changes, warning, retry)
    }

    suspend fun check(context: Context, installUpdates: Boolean = false, onOpen: Boolean = false): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (onOpen && !state(context).shouldRefreshOnOpen(System.currentTimeMillis())) return@withLock 0
            val preferences = prefs(context)
            val result = try {
                checkSources(
                    subscriptions(context), installUpdates,
                    load = { url ->
                        val bytes = fetch(url, DictionaryCatalog.MAX_MANIFEST)
                        currentCoroutineContext().ensureActive()
                        cacheCatalog(cacheFile(context, url), url, bytes)
                    },
                    snapshot = { DictionaryPackManager.snapshot(context) },
                    download = { entry, current ->
                        if (!preferences.getBoolean("automatic", false)) throw CancellationException("已关闭自动更新")
                        downloadAndStage(context, entry, current, automatic = true)
                    },
                    deploy = {
                        if (preferences.getBoolean("automatic", false)) DictionaryPackManager.applyPending(context)
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = if (failure is IOException) "词库读写失败，请检查可用空间。"
                    else failure.message ?: "词库检查失败"
                preferences.edit().putLong("lastAttempt", System.currentTimeMillis()).putString("error", message).commit()
                if (failure is IOException) throw IOException(message, failure)
                throw failure
            }
            val now = System.currentTimeMillis()
            if (result.warning.isNotEmpty()) {
                check(preferences.edit().putLong("lastAttempt", now).putString("error", result.warning).commit()) {
                    "无法保存词库检查结果"
                }
                // 手动检查不能提示“没有更新”。后台仅在整轮失败时重试。
                if (!installUpdates || result.retry) error(result.warning)
            } else {
                check(preferences.edit().putLong("lastCheck", now).remove("error").remove("lastAttempt").commit()) {
                    "无法保存上次检查时间"
                }
            }
            result.changes
        }
    }

    suspend fun install(context: Context, entry: CloudDictionary): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(entry.manifestUrl in subscriptions(context)) { "词库订阅已移除，请重新添加后再安装" }
            val snapshot = DictionaryPackManager.snapshot(context)
            val current = (snapshot.pending ?: snapshot.installed).find { it.id == entry.id }
            require(!snapshot.hasPendingChange(entry.id)) { "此词库已有待部署变更，请稍后再试" }
            require(current == null || current.sourceUrl.isBlank() || current.sourceUrl == entry.manifestUrl) {
                "另一订阅已安装同名词库，请先卸载后再切换来源"
            }
            if (current?.sourceUrl == entry.manifestUrl && !DictionaryCatalog.needsUpdate(entry, current)) {
                return@withLock "已安装此版本"
            }
            val cache = cacheFile(context, entry.manifestUrl)
            require(entry in readCatalog(cache, entry.manifestUrl)) {
                "目录已变更，请重新检查更新后选择词库"
            }
            downloadAndStage(context, entry, current, automatic = false)
            DictionaryPackManager.applyPending(context)
        }
    }

    suspend fun previewDirect(url: String, hash: String): DictionaryPackPreview = withContext(Dispatchers.IO) {
        require(hash.matches(Regex("[a-fA-F0-9]{64}"))) { "从 ZIP URL 导入必须提供 SHA-256" }
        val bytes = fetch(url, DictionaryPackFormat.MAX_DOWNLOAD)
        require(DictionaryPackFormat.sha256(bytes).equals(hash, true)) { "ZIP SHA-256 不匹配，已拒绝导入" }
        DictionaryPackFormat.parse(bytes, "url-${hash.take(16)}.zip")
    }

    private suspend fun downloadAndStage(
        context: Context, entry: CloudDictionary, expected: InstalledDictionaryPack?, automatic: Boolean,
    ) {
        val bytes = fetch(entry.url, minOf(entry.size, DictionaryPackFormat.MAX_DOWNLOAD))
        currentCoroutineContext().ensureActive()
        val preview = DictionaryCatalog.verify(entry, bytes)
        if (automatic && !prefs(context).getBoolean("automatic", false)) {
            throw CancellationException("已关闭自动更新")
        }
        DictionaryPackManager.stageDownload(context, preview, entry.manifestUrl, expected)
    }

    private fun cacheFile(context: Context, url: String) = File(context.cacheDir, "dictionary-catalog/${DictionaryPackFormat.sha256(url.toByteArray())}.json")
}

class DictionaryUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        if (DictionaryCloudUpdates.state(applicationContext).automatic) DictionaryCloudUpdates.check(applicationContext, installUpdates = true)
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        if (runAttemptCount < 2) Result.retry() else Result.failure()
    }
}

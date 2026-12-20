package com.kingzcheung.xime.settings

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class DictionaryCatalogTest {
    @Test fun missingCorruptOrOutdatedCatalogCannotAuthorizeAManualDownload() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        val file = java.io.File.createTempFile("dictionary-catalog", ".json")
        try {
            file.writeBytes(manifest())
            assertEquals(listOf(entry), DictionaryCloudUpdates.readCatalog(file, manifestUrl))
            assertFalse(entry.copy(version = "stale") in DictionaryCloudUpdates.readCatalog(file, manifestUrl))
            file.writeText("{broken")
            assertTrue(DictionaryCloudUpdates.readCatalog(file, manifestUrl).isEmpty())
            file.writeBytes(ByteArray(DictionaryCatalog.MAX_MANIFEST + 1))
            assertTrue(DictionaryCloudUpdates.readCatalog(file, manifestUrl).isEmpty())
        } finally {
            file.delete()
        }
        assertTrue(DictionaryCloudUpdates.readCatalog(file, manifestUrl).isEmpty())
    }

    @Test fun catalogStateRequiresCommittedCompilation() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        val pack = InstalledDictionaryPack(entry.id, entry.name, entry.version, true, "a".repeat(64), entry.entryCount,
            sourceUrl = manifestUrl, packageHash = entry.sha256)
        fun snapshot(installed: List<InstalledDictionaryPack>, pending: List<InstalledDictionaryPack>? = null) =
            DictionaryPackSnapshot(installed, pending, emptyList(), false)

        assertEquals(CatalogInstallationState.AVAILABLE, snapshot(emptyList()).catalogState(entry))
        assertEquals(CatalogInstallationState.WAITING_DEPLOYMENT, snapshot(emptyList(), listOf(pack)).catalogState(entry))
        assertEquals(CatalogInstallationState.ENABLED, snapshot(listOf(pack)).catalogState(entry))
        assertEquals(CatalogInstallationState.DISABLED, snapshot(listOf(pack.copy(enabled = false))).catalogState(entry))
        assertEquals(CatalogInstallationState.UPDATE_AVAILABLE, snapshot(listOf(pack.copy(version = "old"))).catalogState(entry))
        assertEquals(CatalogInstallationState.WAITING_DEPLOYMENT, snapshot(listOf(pack), emptyList()).catalogState(entry))
        assertEquals(CatalogInstallationState.ENABLED, snapshot(listOf(pack), listOf(pack, pack.copy(id = "other"))).catalogState(entry))
        val inactive = snapshot(listOf(pack)).copy(enabledFrostSchemas = emptyList(), currentSchema = "wubi86")
        assertEquals(CatalogInstallationState.NEEDS_SCHEMA, inactive.catalogState(entry))
        assertEquals(CatalogInstallationState.NEEDS_SCHEMA, inactive.copy(installed = emptyList(), pending = listOf(pack)).catalogState(entry))
        val other = inactive.copy(enabledFrostSchemas = listOf("rime_frost"))
        assertTrue(other.usingOtherSchema)
        assertFalse(other.copy(currentSchema = "rime_frost").usingOtherSchema)
        assertEquals(CatalogInstallationState.NEEDS_REPAIR, other.copy(needsRepair = setOf(pack.id)).catalogState(entry))
        assertEquals(CatalogInstallationState.DISABLED, inactive.copy(installed = listOf(pack.copy(enabled = false))).catalogState(entry))
    }

    @Test fun onlyAutomaticUpdatesSkipTheExactVersionRolledBackByTheUser() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        val pack = InstalledDictionaryPack(entry.id, entry.name, "old", true, "a".repeat(64), entry.entryCount,
            sourceUrl = manifestUrl, skippedVersion = entry.version, skippedHash = entry.sha256)
        val snapshot = DictionaryPackSnapshot(listOf(pack), null, emptyList(), true)
        assertEquals(CatalogInstallationState.ROLLED_BACK, snapshot.catalogState(entry))
        assertFalse(DictionaryCatalog.needsUpdate(entry, pack, automatic = true))
        assertTrue(DictionaryCatalog.needsUpdate(entry, pack))
        assertTrue(DictionaryCatalog.needsUpdate(entry.copy(version = "next"), pack, automatic = true))
        val changed = entry.copy(sha256 = "b".repeat(64))
        fails { DictionaryCatalog.needsUpdate(changed, pack, automatic = true) }
        fails { DictionaryCatalog.needsUpdate(changed, pack) }
        assertEquals(CatalogInstallationState.HASH_CONFLICT, snapshot.catalogState(changed))
        assertEquals(CatalogInstallationState.OTHER_SOURCE, snapshot.catalogState(entry.copy(manifestUrl = "https://other.example")))
        val installed = pack.copy(skippedVersion = "", version = entry.version, packageHash = entry.sha256)
        assertEquals(CatalogInstallationState.HASH_CONFLICT, snapshot.copy(installed = listOf(installed)).catalogState(changed))
    }

    @Test fun openingUsesFreshCompleteCatalogWithoutBlockingExplicitChecks() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        val cached = DictionaryCloudState(listOf(manifestUrl), false, 24, listOf(entry), 100, "")
        assertFalse(cached.shouldRefreshOnOpen(101))
        assertTrue(cached.shouldRefreshOnOpen(100 + 6 * 3_600_000))
        assertTrue(cached.shouldRefreshOnOpen(99))
        assertTrue(cached.copy(catalog = emptyList()).shouldRefreshOnOpen(101))
        assertTrue(cached.copy(subscriptions = listOf(manifestUrl, "https://other.example")).shouldRefreshOnOpen(101))
        assertFalse(cached.copy(subscriptions = emptyList(), lastCheck = 0).shouldRefreshOnOpen(101))
        val failed = cached.copy(lastCheck = 0, lastAttempt = 100, error = "网络不可用")
        assertFalse(failed.shouldRefreshOnOpen(101))
        assertTrue(failed.shouldRefreshOnOpen(100 + 15 * 60_000))
        assertTrue(failed.shouldRefreshOnOpen(99))
    }

    @Test fun localImportNeedsAnExplicitCloudInstallationBeforeAutomaticUpdates() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        val local = InstalledDictionaryPack(entry.id, entry.name, entry.version, true, "a".repeat(64), entry.entryCount,
            packageHash = entry.sha256)
        val snapshot = DictionaryPackSnapshot(listOf(local), null, emptyList(), false)
        assertEquals(CatalogInstallationState.LOCAL_COPY, snapshot.catalogState(entry))
        assertEquals(CatalogInstallationState.LOCAL_COPY, snapshot.copy(installed = listOf(local.copy(version = "0.1.0"))).catalogState(entry))
        assertFalse(snapshot.hasPendingChange(entry.id))
        assertTrue(snapshot.copy(pending = listOf(local.copy(enabled = false))).hasPendingChange(entry.id))
    }

    private val manifestUrl = "https://dictionaries.example/manifest.json"
    private fun manifest(): ByteArray = javaClass.classLoader!!.getResourceAsStream("dictionary-catalog.json")!!.use { it.readBytes() }
    private fun sample(): ByteArray = javaClass.classLoader!!.getResourceAsStream("dictionary-packs/genshin.zip")!!.use { it.readBytes() }
    private fun fails(block: () -> Unit) {
        try { block(); fail("应拒绝不安全目录或下载") } catch (_: IllegalArgumentException) { } catch (_: IllegalStateException) { }
    }
    @Test fun `云端目录解析与实际 ZIP 完整校验一致`() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        assertTrue(entry.url.startsWith("https://dictionaries.example/dictionaries/"))
        val preview = DictionaryCatalog.verify(entry, sample())
        assertEquals(16, preview.entries.size)
        assertEquals("genshin", preview.id)
        assertEquals(entry.sha256, preview.packageHash)
    }
    @Test fun `下载被篡改或目录与包不一致不能安装`() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        fails { DictionaryCatalog.verify(entry, sample().also { it[10] = (it[10].toInt() xor 1).toByte() }) }
        fails { DictionaryCatalog.verify(entry.copy(id = "other"), sample()) }
        fails { DictionaryCatalog.verify(entry.copy(entryCount = 999), sample()) }
    }
    @Test fun `拒绝非HTTPS地址凭据和私有网络`() {
        listOf("http://example.com/a.zip", "https://user:secret@example.com/manifest.json", "https://127.0.0.1/a", "https://10.0.0.1/a", "https://[fd00::1]/a").forEach { url ->
            fails { DictionaryCatalog.httpsUrl(url) }
        }
        assertFalse(DictionaryCatalog.publicAddress(InetAddress.getByName("100.64.0.1")))
        assertTrue(DictionaryCatalog.publicAddress(InetAddress.getByName("8.8.8.8")))
    }
    @Test fun `目录重复ID超限包及降级链接会被拒绝`() {
        fun change(block: (JSONObject) -> Unit): ByteArray = JSONObject(String(manifest())).also(block).toString().toByteArray()
        fails { DictionaryCatalog.parse(change { it.getJSONArray("dictionaries").put(it.getJSONArray("dictionaries").getJSONObject(0)) }, manifestUrl) }
        fails { DictionaryCatalog.parse(change { it.getJSONArray("dictionaries").getJSONObject(0).put("size", 99_000_000) }, manifestUrl) }
        fails { DictionaryCatalog.parse(change { it.getJSONArray("dictionaries").getJSONObject(0).put("url", "http://example.com/a.zip") }, manifestUrl) }
    }
    @Test fun `版本不变跳过更新同版本更换包则拒绝`() {
        val entry = DictionaryCatalog.parse(manifest(), manifestUrl).single()
        val current = InstalledDictionaryPack(entry.id, entry.name, entry.version, true, "a".repeat(64), entry.entryCount, packageHash = entry.sha256)
        assertFalse(DictionaryCatalog.needsUpdate(entry, current))
        assertTrue(DictionaryCatalog.needsUpdate(entry.copy(version = "2.0.0+new"), current))
        fails { DictionaryCatalog.needsUpdate(entry.copy(sha256 = "b".repeat(64)), current) }
    }
}

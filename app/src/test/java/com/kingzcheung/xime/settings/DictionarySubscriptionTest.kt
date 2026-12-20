package com.kingzcheung.xime.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DictionarySubscriptionTest {
    @get:Rule val temp = TemporaryFolder()
    private val broken = "https://broken.example/manifest.json?key=private-value"
    private val healthy = "https://good.example/manifest.json"
    private val entry = CloudDictionary("hotwords", "网络热词", "2", "https://good.example/2.zip",
        "b".repeat(64), 1024, 4, "CC0-1.0", healthy, "审核表")

    private fun installed(e: CloudDictionary) = InstalledDictionaryPack(e.id, e.name, "1", true, "", 3,
        sourceUrl = e.manifestUrl, packageHash = "a".repeat(64))
    private fun snapshot(vararg packs: InstalledDictionaryPack) = DictionaryPackSnapshot(packs.toList(), null, emptyList(), false)

    @Test fun failedCatalogBeforeOrAfterHealthyCatalogDoesNotBlockDeployment() = runTest {
        for (urls in listOf(listOf(broken, healthy), listOf(healthy, broken))) {
            val events = mutableListOf<String>()
            val result = DictionaryCloudUpdates.checkSources(urls, true,
                load = { url ->
                    events += url
                    if (url == broken) throw IOException("unreachable $url")
                    listOf(entry)
                },
                snapshot = { snapshot(installed(entry)) },
                download = { e, old -> assertEquals(installed(e), old); events += "stage" },
                deploy = { events += "deploy" },
            )
            assertEquals(urls, events.filter { it.startsWith("https:") })
            assertEquals(listOf("stage", "deploy"), events.filterNot { it.startsWith("https:") })
            assertEquals("deploy", events.last())
            assertEquals(1, result.changes)
            assertFalse(result.retry)
            assertTrue(result.warning.contains("第 ${urls.indexOf(broken) + 1} 个订阅"))
            assertFalse(result.warning.contains("broken.example") || result.warning.contains("private-value"))
        }
    }

    @Test fun healthySourceStillAppliesPreviouslyStagedChangesWithoutAnotherDownload() = runTest {
        val pending = installed(entry).copy(version = entry.version, packageHash = entry.sha256)
        val state = snapshot(installed(entry)).copy(pending = listOf(pending))
        var deployed = 0
        val result = DictionaryCloudUpdates.checkSources(listOf(healthy), true,
            load = { listOf(entry) }, snapshot = { state },
            download = { _, _ -> fail("pending version already downloaded") }, deploy = { deployed++ },
        )
        assertEquals(DictionaryCloudUpdates.CheckResult(0), result)
        assertEquals(1, deployed)
    }

    @Test fun staleCatalogCannotReplaceAPendingVersionOrUndoAToggle() = runTest {
        val old = installed(entry)
        val other = entry.copy(id = "other")
        val catalog = listOf(entry.copy(version = old.version, sha256 = old.packageHash), other)
        val pending = old.copy(version = entry.version, packageHash = entry.sha256)
        for (staged in listOf(pending, pending.copy(enabled = false))) {
            val state = snapshot(old, installed(other)).copy(pending = listOf(staged, installed(other)))
            val events = mutableListOf<String>()
            val result = DictionaryCloudUpdates.checkSources(listOf(healthy), true,
                load = { catalog }, snapshot = { state },
                download = { pack, _ -> events += pack.id }, deploy = { events += "deploy" },
            )
            assertEquals(listOf(other.id, "deploy"), events)
            assertEquals(DictionaryCloudUpdates.CheckResult(1), result)
        }
    }

    @Test fun manualPartialCheckCountsOnlyTheSelectedSourceAndNeverDownloads() = runTest {
        val result = DictionaryCloudUpdates.checkSources(listOf(healthy, broken), false,
            load = { if (it == broken) error("bad $broken") else listOf(entry, entry.copy(id = "other")) },
            snapshot = { snapshot(installed(entry), installed(entry).copy(id = "other", sourceUrl = broken)) },
            download = { _, _ -> fail("manual download") }, deploy = { fail("manual deployment") },
        )
        assertEquals(1, result.changes)
        assertTrue(result.warning.contains("1 个可用更新"))
        assertFalse(result.warning.contains("private-value"))
    }

    @Test fun allCatalogsUnavailableCannotClaimSuccessOrTouchPendingState() = runTest {
        val result = DictionaryCloudUpdates.checkSources(listOf(broken, healthy), true,
            load = { throw IOException("offline $it") },
            snapshot = { error("no valid catalog") }, download = { _, _ -> fail() }, deploy = { fail() },
        )
        assertTrue(result.retry)
        assertEquals(0, result.changes)
        assertTrue(result.warning.contains("离线"))
        assertFalse(result.warning.contains("https"))
    }

    @Test fun packageFailuresConflictsAndRollbacksDoNotBlockOtherPackages() = runTest {
        val conflict = entry.copy(id = "conflict")
        val skipped = entry.copy(id = "skipped")
        val bad = entry.copy(id = "bad")
        val state = snapshot(installed(conflict).copy(version = conflict.version),
            installed(skipped).copy(skippedVersion = skipped.version, skippedHash = skipped.sha256),
            installed(bad), installed(entry))
        val events = mutableListOf<String>()
        val result = DictionaryCloudUpdates.checkSources(listOf(healthy), true,
            load = { listOf(conflict, skipped, bad, entry) }, snapshot = { state },
            download = { e, _ -> events += e.id; if (e == bad) error("invalid $broken") },
            deploy = { events += "deploy" },
        )
        assertEquals(listOf(bad.id, entry.id, "deploy"), events)
        assertEquals(2, result.changes)
        assertFalse(result.retry)
        assertTrue(result.warning.contains("校验值") && result.warning.contains("暂存失败"))
        assertFalse(result.warning.contains("private-value"))
    }

    @Test fun failedAttemptsConsumeTheSharedDownloadBudget() = runTest {
        for ((size, limit) in listOf(1024 to 4, 12 * 1024 * 1024 to 2)) {
            val entries = List(8) { entry.copy(id = "item$it", size = size, manifestUrl = if (it == 0) broken else healthy) }
            val state = snapshot(*entries.map(::installed).toTypedArray())
            var attempts = 0
            var deployments = 0
            val result = DictionaryCloudUpdates.checkSources(listOf(broken, healthy), true,
                load = { url -> entries.filter { it.manifestUrl == url } }, snapshot = { state },
                download = { _, _ -> attempts++; throw IOException("failed") },
                deploy = { deployments++ },
            )
            assertEquals(limit, attempts)
            assertTrue(result.retry)
            assertEquals(1, deployments)
        }
    }

    @Test fun cancellationAbortsTheBatchWithoutApplyingPendingChanges() = runTest {
        for (cancelAtFetch in listOf(true, false)) {
            val cancelled = CancellationException("stopped")
            var loads = 0
            try {
                DictionaryCloudUpdates.checkSources(listOf(healthy, broken), true,
                    load = { loads++; if (cancelAtFetch) throw cancelled else listOf(entry) },
                    snapshot = { snapshot(installed(entry)) },
                    download = { _, _ -> throw cancelled }, deploy = { fail("must not deploy") },
                )
                fail("must propagate cancellation")
            } catch (e: CancellationException) {
                assertSame(cancelled, e)
            }
            assertEquals(1, loads)
        }
    }

    @Test fun malformedRefreshKeepsThePreviousCatalogFile() {
        val original = javaClass.classLoader!!.getResourceAsStream("dictionary-catalog.json")!!.use { it.readBytes() }
        val file = temp.newFile("catalog.json")
        DictionaryCloudUpdates.cacheCatalog(file, healthy, original)
        assertTrue(runCatching { DictionaryCloudUpdates.cacheCatalog(file, healthy, "{}".toByteArray()) }.isFailure)
        assertArrayEquals(original, file.readBytes())
        assertEquals("genshin", DictionaryCatalog.parse(file.readBytes(), healthy).single().id)
    }
}

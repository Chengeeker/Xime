package com.kingzcheung.xime.password

import com.kingzcheung.xime.password.VaultBrowseFilter.Kind
import org.junit.Assert.*
import org.junit.Test

class VaultCatalogTest {
    private val one = BitwardenVaultEntry(
        id = "1", title = "Beta", favorite = true, folderId = "a", revision = "2025-08-10T10:00:00Z",
        values = mapOf("username" to "Delta", "password" to "private-field", "totp" to "opaque-key"),
        notes = "private-note", uris = listOf("https://user:pass@site.test/path?q=special#fragment"),
    )
    private val rows = listOf(
        one, one.copy(deleted = true, archived = true), one.copy(archived = true),
        BitwardenVaultEntry("2", 3, "Alpha", folderId = "lost", revision = "2026-08-31T09:00:00Z"),
        BitwardenVaultEntry("3", 101, "中文", unavailableReason = "unknown"),
        BitwardenVaultEntry("4", 1, "Restricted", unavailableReason = "locked", values = mapOf("username" to "Delta")),
    )
    private val catalog = VaultCatalog(VaultContents(4L, rows, mapOf("a" to "常用", "b" to "常用")))

    @Test fun inventoryAndBrowsableRowsAgreeEvenWithUnavailableData() {
        val filters = listOf(allEntries, favorites, codes, archive, trash) + catalog.types + catalog.folders
        filters.forEach { f ->
            assertEquals(rows.count(f::accepts), catalog.count(f))
            assertEquals(catalog.count(f), catalog.results(f, "", VaultOrder.Name).size)
        }
        assertEquals(4, catalog.count(allEntries))
        assertEquals(2, catalog.count(catalog.types.first { it.type == 1 }))
        assertEquals(1, catalog.count(codes))
        assertEquals(1, catalog.count(trash))
        assertEquals(1, catalog.count(archive))
        assertEquals(setOf("a", "b", "", "lost"), catalog.folders.map { it.folderId }.toSet())
        assertTrue(catalog.folders.all { it.kind == Kind.Folder })
    }

    @Test fun searchSkipsSecretFieldsAndHiddenRows() {
        for (q in listOf("bETA ", " delta", "SITE.TEST", "path")) {
            assertEquals(listOf(one), catalog.results(allEntries, q, VaultOrder.Name))
        }
        for (q in listOf("private-field", "private-note", "opaque-key", "special", "fragment", "user:pass")) {
            assertTrue(catalog.results(allEntries, q, VaultOrder.Name).isEmpty())
        }
        assertEquals(1, catalog.results(trash, "beta", VaultOrder.Name).size)
        assertEquals("Alpha", catalog.results(allEntries, "", VaultOrder.Name).first().title)
        assertEquals("Alpha", catalog.results(allEntries, "", VaultOrder.Recent).first().title)
        assertEquals("Beta", catalog.results(allEntries, "", VaultOrder.Favorite).first().title)
    }

    @Test fun initialsRespectSupplementaryCodePoints() {
        assertEquals("😀", "  😀 App".vaultInitial())
        assertEquals("A", "abc".vaultInitial())
        assertEquals("", " ".vaultInitial())
    }

    @Test fun lockAndBackgroundDiscardDecryptedViewAndSearch() {
        val state = VaultEditorState()
        state.status = BitwardenVaultStatus(email = "fixture", configured = true, unlocked = true)
        state.contents = VaultContents(4, rows, mapOf("a" to "A"))
        state.filter = catalog.folders.first()
        state.viewingEntry = one
        state.draft = one
        state.tab = 1
        state.query = "q"
        state.codeQuery = "qq"
        state.message = "stale"
        state.busy = true
        state.invalidate(4)
        assertTrue(state.unlocked)
        state.invalidate(5)
        assertNull(state.contents)
        assertNull(state.filter)
        assertNull(state.viewingEntry)
        assertNull(state.draft)
        assertFalse(state.unlocked)
        assertFalse(state.busy)
        assertTrue(state.status.configured)
        assertEquals("", state.status.email + state.query + state.message + state.codeQuery)
        assertEquals(0, state.tab)
        val previous = state.generation
        state.stop()
        assertTrue(state.generation > previous)
    }

    @Test fun newDraftRespectsFilterAndDoesNotAssignAnUnknownFolder() {
        assertTrue(newVaultDraft(favorites, emptyMap()).favorite)
        assertEquals(3, newVaultDraft(catalog.types.single { it.type == 3 }, emptyMap()).type)
        val folder = catalog.folders.single { it.folderId == "a" }
        assertEquals("", newVaultDraft(folder, emptyMap()).folderId)
        val draft = newVaultDraft(folder, mapOf("a" to "常用"))
        val key = BitwardenCrypto.Key(ByteArray(32) { 7 }, ByteArray(32) { 8 })
        try {
            val encoded = BitwardenEntryCodec.encode(draft.copy(title = "Fixture"), null, key)
            assertEquals("a", encoded.getString("folderId"))
            val original = encoded.put("id", "test").put("folderId", "other")
            val edited = BitwardenEntryCodec.encode(draft.copy(title = "Changed"), original, key)
            assertEquals("other", edited.getString("folderId"))
        } finally {
            key.clear()
        }
    }
}

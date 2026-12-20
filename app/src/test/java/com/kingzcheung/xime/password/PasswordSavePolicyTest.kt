package com.kingzcheung.xime.password

import org.junit.Assert.*
import org.junit.Test

class PasswordSavePolicyTest {
    private val source = checkNotNull(CredentialOrigins.web("org.example.browser", "https://example.org"))
    private val id = "796331bf-e517-4018-a150-dc9baa1768ff"
    private val login = BitwardenLoginItem(id, "Example", "alice", "previous", listOf("https://example.org/profile"))
    private val stored = BitwardenVaultEntry(
        id = id, title = "Example", values = mapOf("username" to "alice", "password" to "previous", "totp" to "existing"),
        notes = "preserve", favorite = true, uris = login.uris + "https://secondary.example.org",
        revision = "2026-11-12T00:01:02Z", folderId = "f",
    )

    @Test fun updatesRequireTheExactVerifiedOriginAndLogin() {
        val policy = PasswordSavePolicy
        assertTrue(policy.accepts(source, "alice", login))
        assertTrue(policy.accepts(source, "", login))
        assertFalse(policy.accepts(source, "Alice", login))
        assertFalse(policy.accepts(source, "bob", login))
        for (uri in listOf("https://example.org.attacker.test", "https://other.example.org", "https://example.org:4430", "http://example.org")) {
            assertFalse(policy.accepts(source, "alice", login.copy(uris = listOf(uri))))
        }
    }

    @Test fun staleArchivedLockedOrDisallowedRowsCannotBeSelected() {
        fun accepts(entry: BitwardenVaultEntry, indexed: BitwardenLoginItem = login) =
            PasswordSavePolicy.eligible(source, "alice", indexed, entry)
        assertTrue(accepts(stored))
        assertFalse(accepts(stored.copy(type = 2)))
        assertFalse(accepts(stored.copy(deleted = true)))
        assertFalse(accepts(stored.copy(archived = true)))
        assertFalse(accepts(stored.copy(unavailableReason = "locked")))
        assertFalse(accepts(stored.copy(revision = "")))
        assertFalse(accepts(stored.copy(uris = listOf("https://example.net"))))
        assertFalse(accepts(stored, login.copy(uris = emptyList())))
        assertFalse(accepts(stored, login.copy(password = "outdated")))
    }

    @Test fun absentUsernameDoesNotEraseExistingAccountOrOtherFields() {
        val draft = PasswordSavePolicy.draft(source, "", "updated", stored)
        assertEquals(stored.copy(values = stored.values + ("password" to "updated")), draft)
        assertThrows(IllegalArgumentException::class.java) {
            PasswordSavePolicy.draft(source, "bob", "updated", stored)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordSavePolicy.draft(source, "alice", "updated", stored.copy(uris = listOf("https://example.net")))
        }
    }

    @Test fun newEntriesUseOnlyTheVerifiedUriIncludingNonDefaultPortOrPackage() {
        val website = checkNotNull(CredentialOrigins.web("org.example.browser", "https://example.org:9443"))
        val app = checkNotNull(CredentialOrigins.android("com.example.test", ByteArray(32)))
        for (caller in listOf(website, app)) {
            val draft = PasswordSavePolicy.draft(caller, "new", "fixture", null)
            assertTrue(draft.id.isEmpty())
            assertEquals(listOf(caller.uri), draft.uris)
            assertTrue(caller.matches(draft.uris))
            assertFalse(source.matches(draft.uris))
            assertEquals("new", draft.values["username"])
        }
        assertEquals("androidapp://com.example.test", app.uri)
        assertEquals("https://example.org:9443", website.uri)
    }

    @Test fun userCanCompleteMissingUsernameAndSecretsAreNotDisplayed() {
        val blank = login.copy(username = "")
        val missing = stored.copy(values = stored.values - "username")
        assertTrue(PasswordSavePolicy.eligible(source, "alice", blank, missing))
        assertEquals("alice", PasswordSavePolicy.draft(source, "alice", "updated", missing).values["username"])
        assertNull(PasswordSavePolicy.masked(""))
        for (value in listOf("x", "ab", "abc", "name@example.org")) {
            assertFalse(PasswordSavePolicy.masked(value)!!.contains(value))
        }
        assertThrows(IllegalArgumentException::class.java) { PasswordSavePolicy.draft(source, "user", "", null) }
        assertThrows(IllegalArgumentException::class.java) { PasswordSavePolicy.draft(source, "x".repeat(10_001), "ok", null) }
    }
}

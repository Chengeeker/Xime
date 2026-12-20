package com.kingzcheung.xime.password

import org.junit.Assert.*
import org.junit.Test

class CredentialQueryTest {
    private val browser = VerifiedCaller("browser.app", "https://example.org", "example.org")
    private val native = VerifiedCaller("native.app", "android:apk-key-hash:public", null)
    private val first = """{"rpId":"a.example.org","challenge":"AQ"}"""
    private val second = """{"rpId":"b.example.org","challenge":"AQ"}"""

    @Test fun unlockAppliesOnceOnlyToOriginalCallerChallengeHashAndUnlockedSession() {
        val hash = byteArrayOf(12, 13)
        val query = CredentialQuery("first", browser, requestJson = first, clientHash = hash, window = 0..3)
        val proof = QueryVerification(query, 2, 3_000)
        assertNull(proof.take(native, first, hash, 2, 4_000))
        assertNull(proof.take(browser, second, hash, 2, 4_000))
        assertNull(proof.take(browser, first, null, 2, 4_000))
        assertNull(proof.take(browser, first, hash, 3, 4_000))
        assertNull(proof.take(browser, first, hash, 2, 33_001))
        assertEquals(3_000L, proof.take(browser, first, hash.copyOf(), 2, 4_002))
        assertNull(proof.take(browser, first, hash, 2, 4_003))
    }

    @Test fun lockedAndUnverifiedNativeKeysAreAuthenticationActionsNotCandidateAccounts() {
        for (isKey in listOf(false, true)) {
            assertEquals(QueryRoute.Authenticate, credentialQueryRoute(browser, false, isKey))
            assertEquals(QueryRoute.Authenticate, credentialQueryRoute(native, false, isKey))
            assertEquals(QueryRoute.Direct, credentialQueryRoute(browser, true, isKey))
            assertEquals(QueryRoute.DeferredCaller, credentialQueryRoute(null, false, isKey))
            assertEquals(QueryRoute.DeferredCaller, credentialQueryRoute(null, true, isKey))
        }
        assertEquals(QueryRoute.Authenticate, credentialQueryRoute(native, true, true))
        assertEquals(QueryRoute.Direct, credentialQueryRoute(native, true, false))
    }

    @Test fun selectedActionCannotUseAnotherOptionOrPublishAnotherRp() {
        val query = CredentialQuery("key-b", native, requestJson = second, window = queryWindow(2, 3))
        val options = listOf("password", "key-a", "key-b")
        assertEquals("key-b", query.selected(options) { it })
        assertNull(query.selected(options.dropLast(1)) { it })
        assertNull(query.selected(options + "key-b") { it })
        assertTrue(query.acceptsPasskey(native, second, null))
        assertFalse(query.acceptsPasskey(native, first, null))
        assertFalse(query.acceptsPasskey(native, second, ByteArray(32)))
        assertFalse(query.acceptsPasskey(native.copy(packageName = "elsewhere.app"), second, null))
        assertFalse(query.acceptsPasskey(null, second, null))
        assertFalse(query.acceptsPassword(native, emptySet()))
    }

    @Test fun browserActionBindsOriginAndExactClientDataHash() {
        val bytes = ByteArray(32)
        val query = CredentialQuery("web", browser, requestJson = first, clientHash = bytes, window = 0..31)
        bytes[0] = 1
        assertTrue(query.acceptsPasskey(browser, first, ByteArray(32)))
        assertFalse(query.acceptsPasskey(browser, first, bytes))
        assertFalse(query.acceptsPasskey(browser, first, null))
        assertFalse(query.acceptsPasskey(browser.copy(origin = "https://other.org"), first, ByteArray(32)))
    }

    @Test fun passwordActionDoesNotAdmitAdditionalUsersOrPasskeys() {
        val users = mutableSetOf("one")
        val query = CredentialQuery("pwd", native, passwordUsers = users, window = 0..31)
        users.add("two")
        assertTrue(query.acceptsPassword(native, setOf("one")))
        assertFalse(query.acceptsPassword(native, users))
        assertFalse(query.acceptsPassword(native, emptySet()))
        assertFalse(query.acceptsPassword(browser, setOf("one")))
        assertFalse(query.acceptsPasskey(native, first, null))
    }

    @Test fun multipleAuthenticationActionsShareBoundedUniqueRowsAndNoMatchReturnsNothing() {
        for (size in 1..12) {
            val windows = List(size) { queryWindow(it, size) }
            assertEquals((0 until 32).toList(), windows.flatMap { it.toList() })
            for (window in windows) {
                assertTrue(credentialRows(emptyList<Int>(), window.count()).isEmpty())
                val many = credentialRows((0..32).toList(), window.count())
                assertEquals(window.count(), many.size)
                assertNull(many.last())
            }
        }
    }
}

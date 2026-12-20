package com.kingzcheung.xime.password

import org.junit.Assert.*
import org.junit.Test

class PasskeySelectionTest {
    private fun request(descriptors: String) = BitwardenPasskeys.parseGet(
        """{"challenge":"AQ","rpId":"example.org","allowCredentials":$descriptors}""",
    )

    private fun key(id: String, discoverable: Boolean, rp: String = "example.org") =
        BitwardenPasskeys.Info(
            credentialId = id, rpId = rp, rpName = "", userHandle = "Ag", userName = "test",
            userDisplayName = "", discoverable = discoverable, counter = 0L, createdAt = "",
            curve = PasskeyCurve.P256,
        )

    @Test fun sameMaskedAccountsKeepDifferentSelectorsWithoutRevealingNames() {
        val first = "alice@example.com"
        val second = "amy@example.com"
        val masked = PasswordSavePolicy.masked(first)
        assertEquals(masked, PasswordSavePolicy.masked(second))
        assertEquals("通行密钥 1 · $masked", passkeySuggestion(first, 0))
        assertEquals("通行密钥 2 · $masked", passkeySuggestion(second, 1))
        assertNotEquals(passkeySuggestion(first, 0), passkeySuggestion(second, 1))
        assertEquals("通行密钥 3", passkeySuggestion("", 2))
        assertEquals("在 Xime 中选择通行密钥", passkeySuggestion(null, 0))
        assertEquals(passkeySuggestion(null, 0), passkeySuggestion(null, 31))
    }

    @Test fun mixedAllowListMatchesOnlySupportedIdsAndTheRequestedSite() {
        val assertion = request(
            """[{"type":"future","id":"AA"},{"type":"public-key","id":"AQ"},{"type":"public-key","id":"AQ=="}]""",
        )
        assertEquals(setOf("AQ"), assertion.allowIds)
        assertTrue(assertion.matches(key("AQ", discoverable = false)))
        assertFalse(assertion.matches(key("AA", discoverable = true)))
        assertFalse(assertion.matches(key("AQ", discoverable = true, rp = "other.org")))
    }

    @Test fun allUnknownAndMalformedListsStillFailClosed() {
        val known = """{"type":"public-key","id":"AQ"}"""
        assertThrows(IllegalArgumentException::class.java) { request("""[{"type":"future","id":"AA"}]""") }
        for (bad in listOf(
            """{"type":"future","id":"!"}""", """{"type":"future"}""",
            """{"type":"","id":"AA"}""", """{"id":"AA"}""",
        )) assertThrows(Exception::class.java) { request("[$bad,$known]") }
    }

    @Test fun genuinelyEmptyAllowListStillRequiresDiscoverableCredentials() {
        val assertion = request("[]")
        assertTrue(assertion.matches(key("AA", discoverable = true)))
        assertFalse(assertion.matches(key("AA", discoverable = false)))
    }
}

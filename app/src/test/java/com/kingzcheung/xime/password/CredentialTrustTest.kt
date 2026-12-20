package com.kingzcheung.xime.password

import java.net.InetAddress
import java.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CredentialTrustTest {
    @Test fun aVaultCannotBeTheOnlyWayToAccessItsOwnSignInKey() {
        val server = "https://vault.example.org:9443/private/"
        fun blocked(rp: String, host: String? = null) = CredentialOrigins.isVaultRegistration(rp, host, server)
        assertTrue(blocked("bitwarden.com"))
        assertTrue(blocked("VAULT.BITWARDEN.EU."))
        assertTrue(blocked("vault.example.org"))
        assertTrue(blocked("example.org", "vault.example.org"))
        assertFalse(blocked("example.org", "mail.example.org"))
        assertFalse(blocked("notbitwarden.com"))
        assertFalse(blocked("bitwarden.com.example.org"))
    }

    @org.junit.Test fun menuKeepsAllCredentialKindsAndProvidesOverflow() {
        val rows = (1..36).toList()
        val limited = credentialRows(rows, 31)
        org.junit.Assert.assertEquals(31, limited.size)
        org.junit.Assert.assertNull(limited.last())
        org.junit.Assert.assertEquals(listOf(1), credentialRows(listOf(1), 1))
        org.junit.Assert.assertEquals(listOf(null), credentialRows(rows, 1))
        org.junit.Assert.assertTrue(credentialRows(emptyList<Int>(), 1).isEmpty())
    }

    private val name = "org.example.Test"
    private val fingerprint = (0 until 32).joinToString(":") { it.toByte().toHexString(HexFormat.UpperCase) }
    private val cert = ByteArray(32) { it.toByte() }
    private val relation = "delegate_permission/common.get_login_creds"
    private val document = """
        [{"relation":["$relation"],"target":{"namespace":"android_app",
        "package_name":"$name","sha256_cert_fingerprints":["$fingerprint"]}}]
    """.trimIndent()

    @Test fun stableBrowsersRequirePackageAndProductionCertificate() {
        val list = JSONObject(CredentialBrowsers.allowlist).getJSONArray("apps")
        assertTrue(list.length() >= 6)
        val seen = mutableSetOf<String>()
        for (i in 0 until list.length()) {
            val app = list.getJSONObject(i)
            assertEquals("android", app.getString("type"))
            val info = app.getJSONObject("info")
            val id = info.getString("package_name")
            val signatures = info.getJSONArray("signatures")
            assertTrue(seen.add(id))
            assertTrue(signatures.length() > 0)
            for (j in 0 until signatures.length()) {
                val signing = signatures.getJSONObject(j)
                assertEquals("release", signing.getString("build"))
                val sha = signing.getString("cert_fingerprint_sha256")
                assertTrue(Regex("[A-F0-9]{2}(:[A-F0-9]{2}){31}").matches(sha))
                assertTrue(CredentialBrowsers.matches(id, sha))
                assertFalse(CredentialBrowsers.matches("$id.other", sha))
            }
        }
        assertTrue(CredentialBrowsers.recognizes("com.android.chrome"))
        assertFalse(CredentialBrowsers.matches("com.android.chrome", fingerprint))
        assertFalse(CredentialBrowsers.recognizes("com.chrome.canary"))
    }

    @Test fun applicationOriginBindsToCertificateAndAppUriOnly() {
        val app = requireNotNull(CredentialOrigins.android(name, cert))
        assertNull(app.webHost)
        assertEquals("android:apk-key-hash:" + Base64.getUrlEncoder().withoutPadding().encodeToString(cert), app.origin)
        assertTrue(app.matches(listOf("androidapp://$name/")))
        assertFalse(app.matches(listOf("https://$name", name, "androidapp://$name.example")))
        assertNotEquals(app, CredentialOrigins.android(name, cert.reversedArray()))
        assertNull(CredentialOrigins.android("org.example/path", cert))
        assertNull(CredentialOrigins.android(name, ByteArray(31)))
        assertFalse(CredentialOrigins.accepts(app, "example.org", ByteArray(32)))
    }

    @Test fun browserPasswordRequiresHttpsAndExactOrigin() {
        val web = requireNotNull(CredentialOrigins.web(name, "https://Login.Example.org:443/"))
        assertEquals("https://login.example.org", web.origin)
        assertEquals(web.origin, web.uri)
        assertTrue(web.matches(listOf("login.example.org/account?x=2#section")))
        assertTrue(web.matches(listOf("https://LOGIN.example.org:443/path")))
        assertFalse(web.matches(listOf(
            "https://example.org", "login.example.org:8443", "http://login.example.org",
            "androidapp://$name", "https://login.example.org@elsewhere.example", "https://elsewhere@login.example.org",
        )))
        val customPort = requireNotNull(CredentialOrigins.web(name, "https://example.org:8443"))
        assertTrue(customPort.matches(listOf("https://example.org:8443/signin")))
        assertFalse(customPort.matches(listOf("https://example.org")))
    }

    @Test fun malformedOrAmbiguousOriginIsRejected() {
        for (value in listOf(
            "http://example.org", "https://", "https:////example.org", "file://example.org", "https://evil@example.org",
            "https://example.org/path", "https://example.org?", "https://example.org#fragment", "https://example.org:",
            "https://example.org:0", "https://example.org:70000", "https://example.org.", "https://.example.org",
            "https://example.org%2ftest", "https://127.0.0.1", "https://[::1]", "https://example..org", "https://localhost",
            "https://example.org\n", "https://example.org\\target", "https://.foo..example.org", "https://_test.example.org",
        )) assertNull(value, CredentialOrigins.web(name, value))
        val website = requireNotNull(CredentialOrigins.web(name, "https://evil-example.org"))
        assertFalse(CredentialOrigins.accepts(website, "example.org", null))
        assertFalse(CredentialOrigins.accepts(website, "evil-example.org", ByteArray(31)))
        assertFalse(CredentialOrigins.accepts(website, "evil-example.org", ByteArray(33)))
    }

    @Test fun appRelationshipNeedsAllMatchingFieldsInOneStatement() {
        fun accepts(body: String) = CredentialAssetLinks.matches(body, name, setOf(fingerprint.uppercase()))
        assertTrue(accepts(document))
        assertTrue(CredentialAssetLinks.matches(document, name, setOf("rotated", fingerprint.uppercase())))
        assertTrue(accepts(document.replace(relation, "delegate_permission/common.handle_all_urls\",\"$relation")))
        assertTrue(accepts(document.replace(fingerprint, fingerprint.lowercase())))
        assertTrue(accepts(document.replace(fingerprint, "unrelated\",\"$fingerprint")))
        assertFalse(accepts(document.replace("get_login_creds", "handle_all_urls")))
        assertFalse(accepts(document.replace(name, "$name.other")))
        assertFalse(accepts(document.replace(fingerprint, fingerprint.drop(3))))
        assertFalse(accepts(document.replace("android_app", "web")))
        assertFalse(accepts(document.replace("get_login_creds", "handle_all_urls").dropLast(1) + "," +
            document.replace(name, "$name.other").drop(1)))
        for (invalid in listOf("{}", "[1,null,{}]", "[]", "[]x", "[{bad}", "[".repeat(32) + "]".repeat(32))) {
            assertFalse(accepts(invalid))
        }
    }

    @Test fun assetLinksMustBeDirectValidJsonWithinBounds() {
        fun accepts(code: Int, mime: String, text: String = document): Boolean = Response.Builder()
            .request(Request.Builder().url("https://example.org/.well-known/assetlinks.json").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("Test")
            .body(text.toResponseBody(mime.toMediaType())).build().use {
                CredentialAssetLinks.permits(it, name, setOf(fingerprint.uppercase()))
            }
        assertTrue(accepts(200, "application/json; charset=utf-8"))
        assertFalse(accepts(200, "text/html"))
        assertFalse(accepts(301, "application/json"))
        assertFalse(accepts(404, "application/json"))
        assertFalse(accepts(200, "application/json", document + " ".repeat(512 * 1024)))
    }

    @Test fun associationRequestsCannotResolveToLocalNetworks() {
        for (address in listOf(
            "127.0.0.1", "169.254.0.1", "192.168.1.1", "10.0.0.1", "172.19.0.1",
            "100.69.3.2", "198.18.0.1", "0.0.0.0", "0.8.2.1", "::1", "fc00::1", "fe80::1", "ff02::1",
        )) assertFalse(address, CredentialAssetLinks.publicAddress(InetAddress.getByName(address)))
        for (address in listOf("8.8.8.8", "2606:4700:4700::1111")) {
            assertTrue(CredentialAssetLinks.publicAddress(InetAddress.getByName(address)))
        }
    }
}

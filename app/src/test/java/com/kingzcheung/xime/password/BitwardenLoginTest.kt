package com.kingzcheung.xime.password

import okio.Buffer
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BitwardenLoginTest {
    private val cloud = BitwardenLogin.endpoints("https://vault.bitwarden.com")
    private val email = "owner@example.test"
    private val device = "8242f555-4247-44c2-ac5a-567a8d2be1cd"
    private val account = "796331bf-e517-4018-a150-dc9baa1768ff"

    private fun Request.fields(): Map<String, String> {
        val form = body as FormBody
        return (0 until form.size).associate { form.name(it) to form.value(it) }
    }

    private fun signIn(method: BitwardenVerification, code: String = "") =
        BitwardenLogin.signIn(cloud, device, email, "fixture-hash", code, method)

    @Test fun cloudRegionsAndSelfHostedPaths() {
        assertEquals("https://identity.bitwarden.com", cloud.identity)
        assertEquals("https://api.bitwarden.com", cloud.api)
        val eu = BitwardenLogin.endpoints("https://api.bitwarden.eu/")
        assertEquals("https://identity.bitwarden.eu", eu.identity)
        assertEquals("https://vault.bitwarden.eu", eu.server)
        val local = BitwardenLogin.endpoints("https://self.test:8443/vault/api/")
        assertEquals("https://self.test:8443/vault", local.server)
        assertEquals("https://self.test:8443/vault/identity", local.identity)
        assertEquals(local, BitwardenLogin.endpoints(local.identity))
        assertEquals("https://notbitwarden.com/api", BitwardenLogin.endpoints("https://notbitwarden.com").api)
    }

    @Test fun loginRejectsEmbeddedSecretsQueriesAndPlaintextTransport() {
        listOf("http://self.test", "https://u:p@self.test", "https://self.test?token=x", "https://self.test/#frag")
            .forEach { address -> assertTrue(runCatching { BitwardenLogin.endpoints(address) }.isFailure) }
    }

    @Test fun mobileTokenUsesConsistentDeviceHeadersAndNeverSubmitsABlankChallenge() {
        val request = signIn(BitwardenVerification.NewDevice)
        val form = request.fields()
        assertEquals("https://identity.bitwarden.com/connect/token", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("mobile", request.header("Bitwarden-Client-Name"))
        assertEquals("mobile", form["client_id"])
        assertEquals("0", form["deviceType"])
        assertEquals("0", request.header("Device-Type"))
        assertEquals(device, form["deviceIdentifier"])
        assertEquals(device, request.header("Device-Identifier"))
        assertEquals("b3duZXJAZXhhbXBsZS50ZXN0", request.header("Auth-Email"))
        assertEquals("api offline_access", form["scope"])
        assertEquals("fixture-hash", form["password"])
        assertFalse(form.keys.any { it.startsWith("twoFactor") || it == "newDeviceOtp" })
    }

    @Test fun newDeviceDoesNotUseTwoFactorFields() {
        val form = signIn(BitwardenVerification.NewDevice, " 021453 ").fields()
        assertEquals("021453", form["newDeviceOtp"])
        assertFalse(form.keys.any { it.startsWith("twoFactor") })
    }

    @Test fun authenticatorAndEmailUseDistinctTwoFactorProviders() {
        for ((method, provider) in listOf(BitwardenVerification.Email to "1", BitwardenVerification.Authenticator to "0")) {
            val form = signIn(method, "056432").fields()
            assertEquals(provider, form["twoFactorProvider"])
            assertEquals("056432", form["twoFactorToken"])
            assertNull(form["newDeviceOtp"])
        }
    }

    @Test fun manualEmailRequestsUseTheChallengedDevice() {
        for ((method, path) in listOf(
            BitwardenVerification.NewDevice to "/accounts/resend-new-device-otp",
            BitwardenVerification.Email to "/two-factor/send-email-login",
        )) {
            val request = BitwardenLogin.sendCode(cloud, device, email, "fixture-hash", method)
            assertEquals("https://api.bitwarden.com$path", request.url.toString())
            assertEquals("POST", request.method)
            assertEquals(device, request.header("Device-Identifier"))
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val fields = JSONObject(buffer.readUtf8())
            assertEquals(email, fields.getString("email"))
            assertEquals(device, fields.getString("deviceIdentifier"))
            assertEquals("fixture-hash", fields.getString("masterPasswordHash"))
        }
        assertTrue(runCatching {
            BitwardenLogin.sendCode(cloud, device, email, "fixture-hash", BitwardenVerification.Authenticator)
        }.isFailure)
    }

    @Test fun challengeSupportsBothServerShapesAndDeduplicates() {
        val challenge = BitwardenLogin.rejected(
            400, """{"TwoFactorProviders2":{"1":{"Email":"o***"},"0":null},"TwoFactorProviders":[0,"1",7]}""", null,
        ) as BitwardenOperation.TwoFactorRequired
        assertEquals(listOf(BitwardenVerification.Authenticator, BitwardenVerification.Email), challenge.methods)
        val retry = BitwardenLogin.rejected(
            400, """{"twoFactorProviders":[1]}""", BitwardenVerification.Email,
        ) as BitwardenOperation.TwoFactorRequired
        assertEquals(listOf(BitwardenVerification.Email), retry.methods)
        assertTrue(retry.message.contains("未通过"))
    }

    @Test fun newDeviceChallengeAndRetryUseTheSameCodeField() {
        for (body in listOf(
            """{"ErrorModel":{"Message":"new device verification required"}}""",
            """{"errorModel":{"message":"invalid new device otp"}}""",
            """{"error_description":"New Device Verification Required"}""",
        )) {
            val result = BitwardenLogin.rejected(400, body, null) as BitwardenOperation.TwoFactorRequired
            assertEquals(listOf(BitwardenVerification.NewDevice), result.methods)
        }
    }

    @Test fun unsupportedOrServerErrorsNeverEchoResponse() {
        for ((status, body) in listOf(
            400 to """{"TwoFactorProviders":[7],"error_description":"$email"}""",
            400 to """{"HCaptcha_SiteKey":"$email"}""",
            429 to email,
            500 to email,
        )) {
            val result = BitwardenLogin.rejected(status, body, null) as BitwardenOperation.Failure
            assertFalse(result.message.contains(email))
        }
    }

    @Test fun legacyTokensKeepTheirClientIdUntilExplicitLogin() {
        for (client in listOf(null, "desktop", "mobile")) {
            val request = BitwardenLogin.refresh(cloud, "fixture", client)
            assertEquals(client ?: "desktop", request.fields()["client_id"])
            assertEquals(client ?: "desktop", request.header("Bitwarden-Client-Name"))
            assertEquals("refresh_token", request.fields()["grant_type"])
        }
    }

    @Test fun argon2idCanUseTheFullSupportedMemoryRange() {
        val request = JSONObject().put("kdf", 1).put("kdfIterations", 3).put("kdfMemory", 1024)
        assertEquals(1024, BitwardenLogin.kdf(request).memory)
        assertTrue(runCatching { BitwardenLogin.kdf(request.put("kdfMemory", 1025)) }.isFailure)
    }

    @Test fun legacyAndNewKdfSchemasAgree() {
        val legacy = BitwardenLogin.kdf(JSONObject("""{"kdf":1,"kdfIterations":3,"kdfMemory":48,"kdfParallelism":2}"""))
        val modern = BitwardenLogin.kdf(JSONObject(
            """{"Salt":"AbC","KdfSettings":{"KdfType":1,"Iterations":3,"Memory":48,"Parallelism":2}}""",
        ))
        assertEquals(legacy.copy(salt = "AbC"), modern)
        assertEquals(600000, BitwardenLogin.kdf(JSONObject("""{"Kdf":0,"KdfIterations":600000}""")).iterations)
        assertTrue(runCatching { BitwardenLogin.kdf(JSONObject("""{"kdf":1,"kdfIterations":10000}""")) }.isFailure)
        assertTrue(runCatching { BitwardenLogin.kdf(JSONObject()) }.isFailure)
    }

    @Test fun changingAccountOrServerRequiresAnExplicitDisconnect() {
        assertTrue(BitwardenLogin.sameAccount(email, cloud.server, email, cloud))
        assertFalse(BitwardenLogin.sameAccount(email, cloud.server, "other@example.test", cloud))
        assertFalse(BitwardenLogin.sameAccount(email, "https://vault.bitwarden.eu", email, cloud))
        val sync = """{"profile":{"id":"$account","email":"$email","key":"fixture-key"}}"""
        assertTrue(BitwardenLogin.matchesProfile(sync, null, email, "fixture-key"))
        assertTrue(BitwardenLogin.matchesProfile(sync, account, email, "fixture-key"))
        assertFalse(BitwardenLogin.matchesProfile(sync, device, email, "fixture-key"))
        assertFalse(BitwardenLogin.matchesProfile(sync, account, "other@example.test", "fixture-key"))
        assertFalse(BitwardenLogin.matchesProfile(sync, account, email, "wrong"))
        assertFalse(BitwardenLogin.matchesProfile("{}", null, email, ""))
    }
}

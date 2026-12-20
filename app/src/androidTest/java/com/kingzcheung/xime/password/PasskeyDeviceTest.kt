package com.kingzcheung.xime.password

import android.content.Intent
import android.content.pm.PackageManager
import android.credentials.CredentialOption
import android.service.credentials.BeginGetCredentialOption
import android.service.credentials.BeginGetCredentialRequest
import android.service.credentials.CallingAppInfo
import android.service.credentials.CreateCredentialRequest
import android.service.credentials.CredentialProviderService
import android.service.credentials.GetCredentialRequest
import androidx.credentials.CreateCredentialResponse
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.Credential
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.PendingIntentHandler
import androidx.test.filters.SdkSuppress
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PasskeyDeviceTest {
    @Test @SdkSuppress(minSdkVersion = 34)
    fun androidProviderRequestAndResponseBundlesUsePublicKeyTypes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
        )
        val signing = requireNotNull(pkg.signingInfo)
        val caller = CallingAppInfo(context.packageName, signing)
        val cert = requireNotNull(signing.apkContentsSigners).single().toByteArray()
        val appOrigin = "android:apk-key-hash:" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(cert))
        val type = PublicKeyCredential.TYPE_PUBLIC_KEY_CREDENTIAL
        val create = CreatePublicKeyCredentialRequest(
            """{"rp":{"id":"site.test","name":"Site"},"user":{"id":"AQID","name":"Test","displayName":"Test"},
               "challenge":"AQIDBAUGBwgJCgsMDQ4PEA","pubKeyCredParams":[{"type":"public-key","alg":-7}],
               "authenticatorSelection":{"residentKey":"required","userVerification":"required"}}""",
        )
        val get = GetPublicKeyCredentialOption(
            """{"rpId":"site.test","challenge":"ECBAgAECAwQFBgcICQoLDA","userVerification":"required"}""",
        )
        val begin = androidx.credentials.provider.BeginCreateCredentialRequest.createFrom(
            type, create.candidateQueryData, null,
        ) as BeginCreatePublicKeyCredentialRequest
        assertEquals(create.requestJson, begin.requestJson)
        val initial = BeginGetCredentialRequest.Builder().setCallingAppInfo(caller)
            .addBeginGetCredentialOption(BeginGetCredentialOption("option", type, get.candidateQueryData)).build()
        val candidate = requireNotNull(PendingIntentHandler.retrieveBeginGetCredentialRequest(
            Intent().putExtra(CredentialProviderService.EXTRA_BEGIN_GET_CREDENTIAL_REQUEST, initial),
        )).beginGetCredentialOptions.single() as BeginGetPublicKeyCredentialOption
        assertEquals(get.requestJson, candidate.requestJson)
        val createRequest = CreateCredentialRequest(caller, type, create.credentialData)
        val requested = requireNotNull(PendingIntentHandler.retrieveProviderCreateCredentialRequest(
            Intent().putExtra(CredentialProviderService.EXTRA_CREATE_CREDENTIAL_REQUEST, createRequest),
        )).callingRequest as CreatePublicKeyCredentialRequest
        assertEquals(create.requestJson, requested.requestJson)
        val request = CredentialOption.Builder(type, get.requestData, get.candidateQueryData).build()
        val selected = requireNotNull(PendingIntentHandler.retrieveProviderGetCredentialRequest(
            Intent().putExtra(CredentialProviderService.EXTRA_GET_CREDENTIAL_REQUEST, GetCredentialRequest(caller, listOf(request))),
        )).credentialOptions.single() as GetPublicKeyCredentialOption
        assertEquals(get.requestJson, selected.requestJson)
        val key = BitwardenCrypto.Key(ByteArray(32) { 42 }, ByteArray(32) { 23 })
        try {
            val cipher = BitwardenEntryCodec.encode(BitwardenVaultEntry(title = "Test"), null, key)
            val registration = BitwardenPasskeys.create(
                BitwardenPasskeys.parseCreate(requested.requestJson), appOrigin, requested.clientDataHash,
                true, cipher, key, context.packageName,
            )
            val result = Intent()
            PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(registration))
            val registered = requireNotNull(result.getParcelableExtra(
                CredentialProviderService.EXTRA_CREATE_CREDENTIAL_RESPONSE, android.credentials.CreateCredentialResponse::class.java,
            ))
            val returned = CreateCredentialResponse.createFrom(type, registered.data) as CreatePublicKeyCredentialResponse
            assertEquals(registration, returned.registrationResponseJson)
            val proof = BitwardenPasskeys.sign(
                BitwardenPasskeys.parseGet(selected.requestJson), appOrigin, selected.clientDataHash,
                true, cipher, key, JSONObject(registration).getString("id"), context.packageName,
            )
            val output = Intent()
            PendingIntentHandler.setGetCredentialResponse(output, GetCredentialResponse(PublicKeyCredential(proof)))
            val signed = requireNotNull(output.getParcelableExtra(
                CredentialProviderService.EXTRA_GET_CREDENTIAL_RESPONSE, android.credentials.GetCredentialResponse::class.java,
            ))
            assertEquals(proof, (Credential.createFrom(signed.credential) as PublicKeyCredential).authenticationResponseJson)
        } finally { key.clear() }
    }

    @Test fun nativeProviderCanRegisterAndSignSyncedEcPasskeys() {
        val userKey = BitwardenCrypto.Key(ByteArray(32) { it.toByte() }, ByteArray(32) { (it + 32).toByte() })
        val base64 = Base64.getUrlEncoder().withoutPadding()
        val origin = "android:apk-key-hash:" + base64.encodeToString(ByteArray(32))
        val registration = """
            {"rp":{"name":"Test","id":"site.test"},"user":{"id":"AQID","name":"login","displayName":"Test"},
             "pubKeyCredParams":[{"type":"public-key","alg":-7}],"challenge":"AQIDBAUGBwgJCgsMDQ4PEA",
             "authenticatorSelection":{"residentKey":"required","userVerification":"required"}}
        """.trimIndent()
        val assertion = BitwardenPasskeys.parseGet(
            """{"rpId":"site.test","challenge":"ECBAgAECAwQFBgcICQoLDA","userVerification":"required"}""",
        )
        fun JSONObject.decode(field: String) = Base64.getUrlDecoder().decode(getString(field))
        try {
            for ((alg, signatureName) in mapOf(-7 to "SHA256withECDSA", -35 to "SHA384withECDSA", -36 to "SHA512withECDSA")) {
                val cipher = BitwardenEntryCodec.encode(BitwardenVaultEntry(title = "Example"), null, userKey)
                val request = BitwardenPasskeys.parseCreate(registration.replace("-7", alg.toString()))
                val creation = JSONObject(
                    BitwardenPasskeys.create(request, origin, null, true, cipher, userKey, "org.example.test"),
                )
                val info = BitwardenPasskeys.metadata(JSONObject(cipher.toString()), userKey).single()
                assertTrue(assertion.matches(info))
                assertEquals(creation.getString("id"), info.credentialId)
                val response = JSONObject(
                    BitwardenPasskeys.sign(assertion, origin, null, true, cipher, userKey, info.credentialId, "org.example.test"),
                ).getJSONObject("response")
                val data = response.decode("clientDataJSON")
                val client = JSONObject(String(data, Charsets.UTF_8))
                assertEquals("webauthn.get", client.getString("type"))
                assertEquals(origin, client.getString("origin"))
                assertEquals("org.example.test", client.getString("androidPackageName"))
                val publicKey = creation.getJSONObject("response").decode("publicKey")
                val valid = Signature.getInstance(signatureName).run {
                    initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey)))
                    update(response.decode("authenticatorData"))
                    update(MessageDigest.getInstance("SHA-256").digest(data))
                    verify(response.decode("signature"))
                }
                assertTrue(valid)
                BitwardenPasskeys.remove(cipher, userKey, info.credentialId)
                assertTrue(BitwardenPasskeys.metadata(cipher, userKey).isEmpty())
            }
        } finally { userKey.clear() }
    }
}

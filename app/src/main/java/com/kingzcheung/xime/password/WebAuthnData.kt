package com.kingzcheung.xime.password

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.URI
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal enum class PasskeyCurve(
    val algorithm: Int,
    val curveId: Int,
    val nameInVault: String,
    private val parameter: String,
    private val bits: Int,
    private val signatureName: String,
) {
    P256(-7, 1, "P-256", "secp256r1", 256, "SHA256withECDSA"),
    P384(-35, 2, "P-384", "secp384r1", 384, "SHA384withECDSA"),
    P521(-36, 3, "P-521", "secp521r1", 521, "SHA512withECDSA");

    fun generate() = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(parameter))
        generateKeyPair()
    }

    fun sign(pkcs8: ByteArray, authData: ByteArray, clientHash: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as ECPrivateKey
        val params = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec(parameter))
            getParameterSpec(ECParameterSpec::class.java)
        }
        require(key.params.curve == params.curve && key.params.order == params.order &&
            key.params.generator == params.generator && key.params.cofactor == params.cofactor)
        return Signature.getInstance(signatureName).run {
            initSign(key)
            update(authData)
            update(clientHash)
            sign()
        }
    }

    // CTAP2 canonical CBOR for the five COSE EC2 fields. JCA coordinates are signed integers.
    fun cose(key: ECPublicKey): ByteArray {
        val size = (bits + 7) / 8
        fun coordinate(value: BigInteger): ByteArray {
            require(value.signum() >= 0 && value.bitLength() <= bits)
            val bytes = value.toByteArray()
            val count = minOf(size, bytes.size)
            return ByteArray(size).also { bytes.copyInto(it, size - count, bytes.size - count) }
        }
        return ByteArrayOutputStream().apply {
            write(0xa5)
            write(1); write(2)
            write(3)
            if (algorithm == -7) write(0x26) else { write(0x38); write(-1 - algorithm) }
            write(0x20); write(curveId)
            write(0x21); write(0x58); write(size); write(coordinate(key.w.affineX))
            write(0x22); write(0x58); write(size); write(coordinate(key.w.affineY))
        }.toByteArray()
    }
}

internal object WebAuthnData {
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private const val APK_PREFIX = "android:apk-key-hash:"
    private const val UP = 0x01
    private const val UV = 0x04
    private const val BE = 0x08
    private const val BS = 0x10
    private const val AT = 0x40

    fun domain(value: String): String {
        val id = value.lowercase(Locale.ROOT)
        require(id.length in 1..253 && id.split('.').all { label.matches(it) })
        return id
    }

    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun normalized(value: String, maxBytes: Int): String {
        require(value.isNotEmpty() && value.length <= (maxBytes + 2) / 3 * 4)
        val bytes = Base64.getUrlDecoder().decode(value)
        require(bytes.size in 1..maxBytes)
        val canonical = b64(bytes)
        require(canonical == value.trimEnd('='))
        return canonical
    }

    fun hash(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    // The provider must verify both caller identity and RP association before calling this.
    fun clientData(
        operation: String,
        rpId: String,
        origin: String,
        challenge: String,
        clientDataHash: ByteArray?,
        androidPackageName: String?,
    ): ByteArray {
        require(clientDataHash == null || clientDataHash.size == 32)
        require(origin.length <= 2048)
        if (origin.startsWith(APK_PREFIX)) {
            val digest = origin.removePrefix(APK_PREFIX)
            require(clientDataHash == null && digest.length == 43 && normalized(digest, 32) == digest)
        } else {
            val uri = URI(origin)
            require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null)
            require(uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null)
            val host = domain(uri.host)
            require(clientDataHash != null || host == rpId || host.endsWith(".$rpId"))
        }
        // Keep the WebAuthn limited verifier's field order even on Android's JSONObject.
        val fields = listOf(
            "type" to "webauthn.$operation",
            "challenge" to challenge,
            "origin" to origin,
        )
        if (androidPackageName != null) {
            require(androidPackageName.length in 1..255 && androidPackageName.all {
                it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '.'
            })
        }
        return buildString {
            append('{')
            for ((key, value) in fields) {
                append('"').append(key).append("\":")
                append(JSONObject.quote(value).replace("\\/", "/")).append(',')
            }
            append("\"crossOrigin\":false")
            if (androidPackageName != null) append(",\"androidPackageName\":").append(JSONObject.quote(androidPackageName))
            append('}')
        }.toByteArray()
    }

    fun authData(
        rpId: String,
        verified: Boolean,
        counter: Long,
        credentialId: ByteArray? = null,
        cose: ByteArray? = null,
    ): ByteArray {
        require(counter in 0..0xffffffffL)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { out ->
            out.write(hash(rpId.toByteArray()))
            // The response is delivered only after the encrypted credential was saved to the account.
            val flags = UP or BE or BS or (if (verified) UV else 0) or (if (credentialId != null) AT else 0)
            out.writeByte(flags)
            out.writeInt(counter.toInt())
            if (credentialId != null) {
                out.write(ByteArray(16)) // Unspecified AAGUID for none attestation.
                out.writeShort(credentialId.size)
                out.write(credentialId)
                out.write(requireNotNull(cose))
            }
        }
        return output.toByteArray()
    }

    private fun none(authData: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        require(authData.size in 24..65535)
        write(0xa3)
        write(0x63); write("fmt".toByteArray()); write(0x64); write("none".toByteArray())
        write(0x67); write("attStmt".toByteArray()); write(0xa0)
        write(0x68); write("authData".toByteArray())
        if (authData.size <= 255) write(0x58) else { write(0x59); write(authData.size ushr 8) }
        write(authData.size)
        write(authData)
    }.toByteArray()

    fun registration(
        credentialId: ByteArray,
        clientData: ByteArray,
        request: BitwardenPasskeys.Creation,
        verified: Boolean,
        publicKey: ECPublicKey,
    ): String {
        val authData = authData(request.rpId, verified, 0, credentialId, request.curve.cose(publicKey))
        val response = JSONObject()
            .put("clientDataJSON", b64(clientData))
            .put("authenticatorData", b64(authData))
            .put("attestationObject", b64(none(authData)))
            .put("publicKey", b64(publicKey.encoded))
            .put("publicKeyAlgorithm", request.curve.algorithm)
            .put("transports", JSONArray().put("internal"))
        val extensions = JSONObject()
        if (request.credProps) extensions.put("credProps", JSONObject().put("rk", request.discoverable))
        return responseJson(b64(credentialId), response, extensions)
    }

    fun responseJson(id: String, response: JSONObject, extensions: JSONObject = JSONObject()): String =
        JSONObject().put("id", id).put("rawId", id).put("type", "public-key")
            .put("authenticatorAttachment", "platform")
            .put("clientExtensionResults", extensions)
            .put("response", response).toString()
}

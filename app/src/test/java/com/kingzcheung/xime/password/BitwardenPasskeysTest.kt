package com.kingzcheung.xime.password

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BitwardenPasskeysTest {
    private val key = BitwardenCrypto.Key(ByteArray(32) { it.toByte() }, ByteArray(32) { (it + 32).toByte() })
    private val domain = "site.example"
    private val origin = "https://login.site.example"
    private val challenge = "AQIDBAUGBwgJCgsMDQ4PEA"

    @After fun clear() = key.clear()

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun decode(value: String) = Base64.getUrlDecoder().decode(value)
    private fun JSONObject.bytes(field: String) = decode(getString(field))
    private fun ByteArray.digest() = MessageDigest.getInstance("SHA-256").digest(this)
    private fun JSONObject.records() = getJSONObject("login").getJSONArray("fido2Credentials")
    private fun JSONObject.info() = BitwardenPasskeys.metadata(this, key).single()
    private fun JSONObject.read(field: String) = BitwardenCrypto.decryptString(getString(field), key)
    private fun JSONObject.write(field: String, value: String) = put(field, BitwardenCrypto.encryptString(value, key))
    private fun login() = BitwardenEntryCodec.encode(
        BitwardenVaultEntry(title = "Test", values = mapOf("username" to "user", "password" to "before")), null, key,
    ).put("id", "test-only").put("revisionDate", "2025-01-02T03:04:05Z")

    private fun createOptions(algorithm: Int = -7, handle: String = "AQIDBA") = JSONObject(
        """{"rp":{"name":"Site","id":"SITE.example"},"user":{"id":"$handle","name":"me","displayName":"My Name"},
            "challenge":"$challenge","pubKeyCredParams":[{"type":"public-key","alg":$algorithm}],
            "authenticatorSelection":{"residentKey":"required","userVerification":"required"},
            "extensions":{"credProps":true}}""",
    )

    private fun getOptions() = JSONObject().put("rpId", domain).put("challenge", challenge).put("userVerification", "required")
    private fun request() = BitwardenPasskeys.parseGet(getOptions().toString())
    private fun descriptors(id: String) = JSONArray().put(JSONObject().put("id", id).put("type", "public-key"))
    private fun register(cipher: JSONObject, options: JSONObject = createOptions()) = JSONObject(
        BitwardenPasskeys.create(BitwardenPasskeys.parseCreate(options.toString()), origin, null, true, cipher, key),
    )

    private fun assertion(
        cipher: JSONObject,
        clientHash: ByteArray? = null,
        persist: Boolean = false,
        request: BitwardenPasskeys.Assertion = request(),
    ) = JSONObject(
        BitwardenPasskeys.sign(request, origin, clientHash, true, cipher, key, cipher.info().credentialId, persistCounter = persist),
    ).getJSONObject("response")

    private fun verify(created: JSONObject, signed: JSONObject, clientHash: ByteArray? = null): Boolean {
        val response = created.getJSONObject("response")
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(response.bytes("publicKey")))
        val algorithm = when (response.getInt("publicKeyAlgorithm")) {
            -7 -> "SHA256withECDSA"
            -35 -> "SHA384withECDSA"
            -36 -> "SHA512withECDSA"
            else -> error("Unsupported algorithm")
        }
        return Signature.getInstance(algorithm).run {
            initVerify(publicKey)
            update(signed.bytes("authenticatorData"))
            update(clientHash ?: signed.bytes("clientDataJSON").digest())
            verify(signed.bytes("signature"))
        }
    }

    @Test fun creationReturnsCoseAndAttestationForThePublicKeyThatVerifiesTheAssertion() {
        for ((alg, size, curveId) in listOf(Triple(-7, 32, 1), Triple(-35, 48, 2), Triple(-36, 66, 3))) {
            val cipher = login()
            val created = register(cipher, createOptions(alg))
            val id = created.getString("id")
            assertEquals(id, created.getString("rawId"))
            assertEquals("public-key", created.getString("type"))
            assertTrue(created.getJSONObject("clientExtensionResults").getJSONObject("credProps").getBoolean("rk"))
            val response = created.getJSONObject("response")
            val client = JSONObject(response.bytes("clientDataJSON").decodeToString())
            assertEquals("webauthn.create", client.getString("type"))
            assertEquals(origin, client.getString("origin"))
            assertEquals(challenge, client.getString("challenge"))
            assertFalse(client.getBoolean("crossOrigin"))
            val auth = response.bytes("authenticatorData")
            assertArrayEquals(domain.toByteArray().digest(), auth.copyOf(32))
            assertEquals(0x5d, auth[32].toInt())
            assertArrayEquals(ByteArray(20), auth.copyOfRange(33, 53))
            assertEquals(16, ByteBuffer.wrap(auth).getShort(53).toInt())
            assertArrayEquals(decode(id), auth.copyOfRange(55, 71))
            val encoded = response.bytes("attestationObject")
            val cbor = byteArrayOf(0xa3.toByte(), 0x63) + "fmtdnonegattStmt".toByteArray() +
                byteArrayOf(0xa0.toByte(), 0x68) + "authData".toByteArray() + byteArrayOf(0x58, auth.size.toByte())
            assertArrayEquals(cbor + auth, encoded)
            val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(response.bytes("publicKey"))) as ECPublicKey
            val cose = ByteBuffer.wrap(auth, 71, auth.size - 71).slice()
            fun octet() = cose.get().toInt() and 255
            assertEquals(listOf(0xa5, 1, 2, 3), List(4) { octet() })
            val code = octet()
            assertEquals(alg, if (code == 0x38) -1 - octet() else 0x1f - code)
            assertEquals(listOf(0x20, curveId), List(2) { octet() })
            for ((label, point) in listOf(0x21 to pub.w.affineX, 0x22 to pub.w.affineY)) {
                assertEquals(listOf(label, 0x58, size), List(3) { octet() })
                val actual = ByteArray(size).also { cose.get(it) }
                assertEquals(point, BigInteger(1, actual))
            }
            assertFalse(cose.hasRemaining())
            val synced = JSONObject(cipher.toString())
            val signed = assertion(synced)
            assertTrue(verify(created, signed))
            val expectedData = """{"type":"webauthn.get","challenge":"$challenge","origin":"$origin","crossOrigin":false}"""
            assertEquals(expectedData, signed.bytes("clientDataJSON").decodeToString())
            assertArrayEquals(domain.toByteArray().digest() + byteArrayOf(0x1d, 0, 0, 0, 0), signed.bytes("authenticatorData"))
            assertEquals("AQIDBA", signed.getString("userHandle"))
            assertEquals(0L, synced.info().counter)
        }
    }

    @Test fun browserSuppliedHashIsUsedAndUntrustedExternalHashesAreRejected() {
        val cipher = login()
        val created = register(cipher)
        val custom = "browser supplied bytes".toByteArray().digest()
        val signed = assertion(cipher, custom)
        assertTrue(verify(created, signed, custom))
        assertFalse(verify(created, signed))
        assertThrows(IllegalArgumentException::class.java) { assertion(cipher, ByteArray(31)) }
        val app = "android:apk-key-hash:" + encode(ByteArray(32))
        val id = cipher.info().credentialId
        assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.sign(request(), app, custom, true, cipher, key, id) }
        for (bad in listOf("https://site.example.attacker.test", "https://elsewhere.test", "https://badsite.example",
            "http://site.example", "https://name@site.example", "https://site.example/path", "android:apk-key-hash:x")) {
            assertThrows(Exception::class.java) { BitwardenPasskeys.sign(request(), bad, null, true, cipher, key, id) }
        }
    }

    @Test fun recordsUseBitwardenFieldsAndSurviveEncryptedLoginEdits() {
        val cipher = login()
        val created = register(cipher)
        val item = cipher.records().getJSONObject(0)
        val uuid = UUID.fromString(item.read("credentialId"))
        val bytes = ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
        assertEquals(created.getString("id"), encode(bytes))
        assertEquals("public-key", item.read("keyType"))
        assertEquals("ECDSA", item.read("keyAlgorithm"))
        assertEquals("P-256", item.read("keyCurve"))
        assertEquals(domain, item.read("rpId"))
        assertEquals("true", item.read("discoverable"))
        assertEquals("0", item.read("counter"))
        Instant.parse(item.getString("creationDate"))
        assertFalse(cipher.toString().contains("My Name"))
        assertFalse(created.toString().contains("keyValue"))
        val entry = requireNotNull(BitwardenEntryCodec.decode(cipher, key))
        val updated = BitwardenEntryCodec.encode(entry.copy(values = entry.values + ("password" to "after")), cipher, key)
        assertEquals("after", BitwardenEntryCodec.decode(updated, key)?.values?.get("password"))
        assertEquals("My Name", updated.info().userDisplayName)
        assertTrue(verify(created, assertion(updated)))
    }

    @Test fun wrappedItemKeyAndB64CredentialIdsAreInteroperable() {
        val subkey = BitwardenCrypto.Key(ByteArray(32) { 22 }, ByteArray(32) { 56 })
        try {
            val cipher = BitwardenEntryCodec.encode(BitwardenVaultEntry(title = "Item"), null, subkey)
                .put("key", BitwardenCrypto.encrypt(subkey.encryption + subkey.mac, key))
            val created = register(cipher)
            val id = encode(ByteArray(53) { it.toByte() })
            val record = cipher.records().getJSONObject(0)
            record.put("credentialId", BitwardenCrypto.encryptString("b64.$id", subkey))
            record.remove("keyCurve")
            assertEquals(id, cipher.info().credentialId)
            assertTrue(verify(created, assertion(cipher)))
            record.put("keyValue", BitwardenCrypto.encryptString("bad", key))
            assertThrows(Exception::class.java) { assertion(cipher) }
        } finally { subkey.clear() }
    }

    @Test fun onlyRequestedAndDiscoverableCredentialsCanBeSelected() {
        val cipher = login()
        register(cipher)
        val id = cipher.info().credentialId
        val blocked = BitwardenPasskeys.parseGet(getOptions().put("allowCredentials", descriptors("AA")).toString())
        assertFalse(blocked.matches(cipher.info()))
        assertThrows(IllegalArgumentException::class.java) { assertion(cipher, request = blocked) }
        assertFalse(BitwardenPasskeys.parseGet(getOptions().put("rpId", "other.example").toString()).matches(cipher.info()))
        cipher.records().getJSONObject(0).write("discoverable", "false")
        assertFalse(request().matches(cipher.info()))
        val explicit = BitwardenPasskeys.parseGet(getOptions().put("allowCredentials", descriptors(id + "==")).toString())
        assertTrue(explicit.matches(cipher.info()))
        assertion(cipher, request = explicit)
        val other = createOptions(handle = "BQ").put("excludeCredentials", descriptors(id))
        assertTrue(BitwardenPasskeys.parseCreate(other.toString()).excludes(cipher.info()))
        assertThrows(IllegalArgumentException::class.java) { register(cipher, other) }
        assertThrows(IllegalArgumentException::class.java) { register(cipher) }
        assertEquals(id, cipher.info().credentialId)
    }

    @Test fun requiredUserVerificationAndCredentialRestrictionsCannotBeSkipped() {
        val cipher = login()
        val create = BitwardenPasskeys.parseCreate(createOptions().toString())
        assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.create(create, origin, null, false, cipher, key) }
        register(cipher)
        val id = cipher.info().credentialId
        assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.sign(request(), origin, null, false, cipher, key, id) }
        for ((field, value) in listOf("archivedDate" to "date", "deletedDate" to "date", "organizationId" to "id",
            "reprompt" to 1, "deleted" to true, "data" to "new-format", "partialData" to "x", "viewPassword" to false)) {
            val restricted = JSONObject(cipher.toString()).put(field, value)
            assertTrue(BitwardenPasskeys.metadata(restricted, key).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.remove(restricted, key, id) }
            assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.sign(request(), origin, null, true, restricted, key, id) }
        }
        cipher.put("edit", false)
        assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.remove(cipher, key, id) }
        cipher.put("archivedDate", "date")
        assertEquals(id, BitwardenPasskeys.metadata(cipher, key, includeArchived = true).single().credentialId)
    }

    @Test fun nonzeroCounterMustBeAdvancedByAConditionalWrite() {
        val cipher = login()
        val created = register(cipher)
        val item = cipher.records().getJSONObject(0).write("counter", "12")
        assertThrows(IllegalArgumentException::class.java) { assertion(cipher) }
        assertEquals(12L, cipher.info().counter)
        val signed = assertion(cipher, persist = true)
        assertTrue(verify(created, signed))
        assertEquals(13L, cipher.info().counter)
        assertEquals(13, ByteBuffer.wrap(signed.bytes("authenticatorData")).getInt(33))
        item.write("counter", "4294967295")
        assertFalse(cipher.info().usable)
        assertThrows(IllegalArgumentException::class.java) { assertion(cipher, persist = true) }
    }

    @Test fun removalMustMatchExactlyOneAndPreservesOtherLoginContents() {
        val cipher = login()
        val first = register(cipher).getString("id")
        val second = register(cipher, createOptions(handle = "Ag")).getString("id")
        val duplicate = JSONObject(cipher.toString())
        duplicate.records().put(duplicate.records().getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { BitwardenPasskeys.remove(duplicate, key, first) }
        assertEquals(3, duplicate.records().length())
        assertThrows(NoSuchElementException::class.java) { BitwardenPasskeys.remove(cipher, key, "missing") }
        BitwardenPasskeys.remove(cipher, key, first)
        assertEquals(second, cipher.info().credentialId)
        assertEquals("before", BitwardenEntryCodec.decode(cipher, key)?.values?.get("password"))
        BitwardenPasskeys.remove(cipher, key, second)
        assertEquals(0, cipher.records().length())
    }

    @Test fun invalidNeighborDoesNotHideTheUniqueUsableCredential() {
        val cipher = login()
        val created = register(cipher)
        val id = cipher.info().credentialId
        val record = cipher.records().getJSONObject(0)
        record.put("userName", "").put("userDisplayName", "").put("rpName", "")
        assertEquals("", cipher.info().userName)
        val bad = JSONObject(record.toString()).write("credentialId", "invalid")
        cipher.records().put(bad)
        assertTrue(verify(created, assertion(cipher)))
        val duplicate = JSONObject(cipher.toString())
        duplicate.records().put(duplicate.records().getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) {
            BitwardenPasskeys.sign(request(), origin, null, true, duplicate, key, id)
        }
        BitwardenPasskeys.remove(cipher, key, id)
        assertEquals(1, cipher.records().length())
        assertEquals("invalid", cipher.records().getJSONObject(0).read("credentialId"))
    }

    @Test fun malformedOrUnsupportedRequestsAreRejectedInsteadOfBroadeningSelection() {
        val get = getOptions().also { it.remove("rpId") }
        assertEquals(domain, BitwardenPasskeys.parseGet(get.toString(), domain).rpId)
        assertThrows(Exception::class.java) { BitwardenPasskeys.parseGet(get.toString()) }
        for (value in listOf("", "bad..example", "site.example:443", "site.example/path", "site.example.", "site.example ")) {
            assertThrows(Exception::class.java) { BitwardenPasskeys.parseGet(getOptions().put("rpId", value).toString()) }
        }
        for (value in listOf(descriptors("!"), descriptors("AA").put("bad"), JSONObject(), descriptors("A"), JSONObject.NULL)) {
            assertThrows(Exception::class.java) { BitwardenPasskeys.parseGet(getOptions().put("allowCredentials", value).toString()) }
        }
        for (options in listOf(
            createOptions(algorithm = -257), createOptions(handle = encode(ByteArray(65))),
            createOptions().put("challenge", "not base64"),
            createOptions().put("authenticatorSelection", JSONObject().put("authenticatorAttachment", "cross-platform")),
            createOptions().put("authenticatorSelection", JSONObject().put("userVerification", "invalid")),
            createOptions().put("extensions", JSONObject().put("largeBlob", JSONObject().put("support", "required"))),
        )) assertThrows(Exception::class.java) { BitwardenPasskeys.parseCreate(options.toString()) }
    }
}

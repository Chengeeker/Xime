package com.kingzcheung.xime.password

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BitwardenV2ProjectionTest {
    private val account = "297fa49d-3c8d-4007-961a-e760c7aa7fbb"
    private val id = "3d0877c0-dcda-4563-963c-1352aac67ca6"
    private val revision = "2026-08-01T12:00:00.123Z"
    private val key = BitwardenCrypto.Key(ByteArray(32) { it.toByte() }, ByteArray(32) { (it + 32).toByte() })

    @After fun clear() = key.clear()

    private fun wire(type: Int = 1) = JSONObject()
        .put("type", type).put("id", id).put("revisionDate", revision)
        .put("data", "opaque").put("key", "opaque")
        .put("favorite", true).put("permissions", JSONObject().put("delete", false))

    private fun login() = JSONObject(
        """{
            "name":"sample title","notes":"example notes",
            "fields":[{"name":"extra name","type":1,"value":"extra value"},{"type":3,"linkedId":100,"value":null}],
            "passwordHistory":[{"password":"old password","lastUsedDate":"$revision"}],
            "typeData":{
                "type":"login","username":"sample user","password":"sample password","totp":"sample totp",
                "httpAuthenticationEnabled":false,"passwordRevisionDate":"$revision","autofillOnPageLoad":null,
                "uris":[{"match":1,"uri":"https://site.example"},{"match":5,"uri":"https://site.example"}]
            }
        }""",
    )

    private fun project(content: JSONObject = login(), item: JSONObject = wire()) =
        BitwardenV2Projection.toLegacy(item, content, key)

    private fun patch(legacy: JSONObject) = BitwardenV2Projection.toPatch(legacy, key)

    private fun reject(block: () -> Unit) {
        assertThrows(Exception::class.java) { block() }
    }

    @Test fun createAndReadAllPersonalTypesWithASeparateTemporaryItemKey() {
        val names = listOf("login", "secureNote", "card", "identity", "sshKey", "bankAccount", "driversLicense", "passport")
        names.forEachIndexed { index, section ->
            val type = index + 1
            val values = BitwardenEntryCodec.fields.getValue(type).keys.associateWith { "sample-$it" }
            val entry = BitwardenVaultEntry(title = "test-$type", type = type, values = values, notes = "note")
            val change = VaultWrite.prepare(VaultMutation.Save, entry, null, key, account, null)
            val legacy = requireNotNull(change.body)
            assertTrue(legacy.getString("key").startsWith("2."))
            val data = patch(legacy)
            val typed = data.getJSONObject("typeData")
            assertEquals(section, typed.getString("type"))
            if (type == 2) assertEquals(0, typed.getInt("secureNoteType"))
            if (type == 5) assertEquals("sample-keyFingerprint", typed.getString("fingerprint"))
            assertFalse(data.has("key") || data.has("organizationId") || data.has("encryptedFor"))
            val result = project(data, wire(type))
            assertFalse(result.has("key") || result.has("data"))
            val decoded = requireNotNull(BitwardenEntryCodec.decode(result, key))
            assertTrue(decoded.title == entry.title && decoded.notes == entry.notes && decoded.values == entry.values)
        }
    }

    @Test fun projectionKeepsWireMetadataIndependentAndNeverCopiesUnknownPlaintext() {
        val item = wire().put("attachments", JSONArray().put(JSONObject().put("id", "attachment")))
        val source = login().put("future", "unknown field")
        source.getJSONObject("typeData").put("futureFlag", "opaque future content")
        val legacy = project(source, item)
        assertTrue(legacy.getBoolean("favorite"))
        assertEquals("attachment", legacy.getJSONArray("attachments").getJSONObject(0).getString("id"))
        legacy.getJSONObject("permissions").put("delete", true)
        assertFalse(item.getJSONObject("permissions").getBoolean("delete"))
        assertEquals("opaque", item.getString("data"))
        assertEquals("opaque", item.getString("key"))
        for (marker in listOf("sample ", "example notes", "site.example", "extra ", "old password", "future")) {
            assertFalse(legacy.toString().contains(marker))
        }
        val next = patch(legacy)
        assertFalse(next.has("attachments") || next.has("future") || next.getJSONObject("typeData").has("futureFlag"))
        assertTrue(next.getJSONArray("fields").getJSONObject(0).getString("value") == "extra value")
        assertEquals(100, next.getJSONArray("fields").getJSONObject(1).getInt("linkedId"))
        assertTrue(next.getJSONArray("fields").getJSONObject(1).isNull("value"))
        val typed = next.getJSONObject("typeData")
        assertFalse(typed.getBoolean("httpAuthenticationEnabled"))
        assertTrue(typed.has("autofillOnPageLoad") && typed.isNull("autofillOnPageLoad"))
        assertEquals(revision, typed.getString("passwordRevisionDate"))
    }

    @Test fun editKeepsHistoryTotpUriMatchesAndDistinguishesClearFromOmission() {
        val original = project()
        val entry = requireNotNull(BitwardenEntryCodec.decode(original, key))
        val edited = entry.copy(notes = "", values = entry.values + ("password" to "new password"))
        val change = VaultWrite.prepare(VaultMutation.Save, edited, original, key, account, null)
        val data = patch(requireNotNull(change.body))
        assertTrue(data.has("notes") && data.isNull("notes"))
        val history = data.getJSONArray("passwordHistory")
        assertTrue(history.getJSONObject(0).getString("password") == "sample password")
        assertTrue(history.getJSONObject(1).getString("password") == "old password")
        val typed = data.getJSONObject("typeData")
        assertTrue(typed.getString("password") == "new password" && typed.getString("totp") == "sample totp")
        val uris = typed.getJSONArray("uris")
        assertEquals(2, uris.length())
        assertEquals(1, uris.getJSONObject(0).getInt("match"))
        assertEquals(5, uris.getJSONObject(1).getInt("match"))
        assertFalse(uris.getJSONObject(0).has("uriChecksum"))
        val login = original.getJSONObject("login")
        assertEquals(listOf("https://site.example"), BitwardenEntryCodec.readUris(login, key, true, true))
        login.remove("username")
        login.put("totp", JSONObject.NULL).put("uris", JSONArray())
        val patch = patch(original).getJSONObject("typeData")
        assertFalse(patch.has("username"))
        assertTrue(patch.has("totp") && patch.isNull("totp"))
        assertEquals(0, patch.getJSONArray("uris").length())
        assertFalse(patch.has("fido2Credentials"))
    }

    @Test fun passkeyCreateSignAndRemovePreserveTypedCounters() {
        val original = project()
        val request = BitwardenPasskeys.parseCreate(
            """{"rp":{"name":"Site","id":"site.example"},"user":{"id":"AQIDBA","name":"me","displayName":"Example"},
              "challenge":"AQIDBAUGBwgJCgsMDQ4PEA","pubKeyCredParams":[{"type":"public-key","alg":-7}],
              "authenticatorSelection":{"residentKey":"required","userVerification":"required"}}""",
        )
        val origin = "https://login.site.example"
        BitwardenPasskeys.create(request, origin, null, true, original, key)
        val content = patch(original)
        val credential = content.getJSONObject("typeData").getJSONArray("fido2Credentials").getJSONObject(0)
        assertTrue(credential.get("counter") is Number && credential.getLong("counter") == 0L)
        assertTrue(credential.get("discoverable") == true)
        credential.put("counter", 4L).put("rpName", JSONObject.NULL)
        val fresh = project(content)
        val info = BitwardenPasskeys.metadata(fresh, key).single()
        assertTrue(info.counter == 4L && info.rpName.isEmpty() && info.discoverable)
        val assertion = BitwardenPasskeys.parseGet(
            """{"rpId":"site.example","challenge":"AQIDBAUGBwgJCgsMDQ4PEA","userVerification":"required"}""",
        )
        BitwardenPasskeys.sign(assertion, origin, null, true, fresh, key, info.credentialId, persistCounter = true)
        val updated = patch(fresh).getJSONObject("typeData").getJSONArray("fido2Credentials").getJSONObject(0)
        assertEquals(5L, updated.getLong("counter"))
        assertTrue(updated.getString("keyValue") == credential.getString("keyValue"))
        val entry = requireNotNull(BitwardenEntryCodec.decode(fresh, key))
        val change = VaultWrite.prepare(VaultMutation.Save, entry, fresh, key, account, null) { body, sessionKey ->
            BitwardenPasskeys.remove(body, sessionKey, info.credentialId)
        }
        val removed = patch(requireNotNull(change.body)).getJSONObject("typeData")
        assertEquals(0, removed.getJSONArray("fido2Credentials").length())
        original.getJSONObject("login").put("fido2Credentials", JSONObject.NULL)
        assertEquals(0, patch(original).getJSONObject("typeData").getJSONArray("fido2Credentials").length())
    }

    @Test fun emptySshMetadataRemainsStrings() {
        val draft = BitwardenVaultEntry(type = 5, title = "Test", values = mapOf("privateKey" to "sample"))
        val typed = patch(BitwardenEntryCodec.encodeForWrite(draft, null, key)).getJSONObject("typeData")
        assertTrue(typed.getString("publicKey").isEmpty() && typed.getString("fingerprint").isEmpty())
    }

    @Test fun rejectsBadTypesRestrictedItemsAndUnauthenticatedValues() {
        reject { project(item = wire(5)) }
        reject { project(item = wire().put("organizationId", account)) }
        reject { project(item = wire().put("reprompt", 1)) }
        reject { project(item = wire().put("partialData", JSONObject())) }
        reject { patch(project().put("name", "not a sealed value")) }
        reject { patch(project().put("edit", false)) }
        reject { patch(project().put("deletedDate", revision)) }
        reject { patch(project().put("fields", "unexpected")) }
        val legacy = project()
        val uri = legacy.getJSONObject("login").getJSONArray("uris").getJSONObject(0)
        uri.put("uri", BitwardenCrypto.encryptString("https://other.example", key))
        reject { patch(legacy) }
        uri.remove("uriChecksum")
        reject { patch(legacy) }
        val invalid = login()
        invalid.getJSONObject("typeData").getJSONArray("uris").getJSONObject(0).put("match", 99)
        reject { project(invalid) }
        invalid.getJSONObject("typeData").put("uris", JSONArray()).put("fido2Credentials", JSONArray().put(JSONObject()))
        reject { project(invalid) }
    }

    @Test fun allMatchModesAndCustomFieldEnumsAreNumericAndPreserveUriOrder() {
        val source = login()
        val uris = JSONArray()
        val kinds = listOf(0, 1, 5, 2, 3, 4, null)
        val names = listOf(
            "https://one.example", "https://two.example", "https://one.example",
            "androidapp://org.example.one", "https://two.example/login", "^https://one[.]example/",
            "https://three.example",
        )
        names.forEachIndexed { i, uri ->
            uris.put(JSONObject().put("uri", uri).put("match", kinds[i] ?: JSONObject.NULL))
        }
        uris.put(JSONObject().put("uri", JSONObject.NULL).put("match", JSONObject.NULL))
        source.getJSONObject("typeData").put("uris", uris)
        val fields = JSONArray()
        for (kind in 0..2) fields.put(JSONObject().put("type", kind).put("value", "true"))
        val ids = (100..101) + (300..305) + (400..418)
        for (id in ids) fields.put(JSONObject().put("type", 3).put("linkedId", id))
        source.put("fields", fields)
        val legacy = project(source)
        check(BitwardenEntryCodec.readUris(legacy.getJSONObject("login"), key) == names.distinct())
        val next = patch(legacy)
        val actual = next.getJSONObject("typeData").getJSONArray("uris")
        check(actual.length() == uris.length())
        for (i in 0 until actual.length()) {
            val row = actual.getJSONObject(i)
            check(row.get("uri") == uris.getJSONObject(i).get("uri"))
            check(row.get("match") == uris.getJSONObject(i).get("match"))
            check(!row.has("uriChecksum"))
        }
        val nextFields = next.getJSONArray("fields")
        check(nextFields.length() == fields.length())
        for (i in 0 until fields.length()) {
            check(nextFields.getJSONObject(i).get("type") == fields.getJSONObject(i).get("type"))
            check(nextFields.getJSONObject(i).opt("linkedId") == fields.getJSONObject(i).opt("linkedId"))
        }
        fields.put(JSONObject().put("type", 3).put("linkedId", 419))
        reject { project(source) }
    }

    @Test fun missingDefaultBooleansAndOptionalCollectionsRemainOptional() {
        val source = JSONObject("""{"name":"Empty","typeData":{"type":"login"}}""")
        val next = patch(project(source))
        val typed = next.getJSONObject("typeData")
        for (field in listOf("httpAuthenticationEnabled", "autofillOnPageLoad", "uris", "fido2Credentials")) {
            check(!typed.has(field))
        }
        check(!next.has("fields") && !next.has("passwordHistory"))
        val explicit = project(source)
        explicit.put("fields", JSONObject.NULL).put("passwordHistory", JSONObject.NULL)
        val normalized = patch(explicit)
        check(normalized.getJSONArray("fields").length() == 0)
        check(normalized.getJSONArray("passwordHistory").length() == 0)
        val invalid = source.getJSONObject("typeData")
        invalid.put("httpAuthenticationEnabled", JSONObject.NULL)
        reject { project(source) }
        invalid.put("httpAuthenticationEnabled", false).put("autofillOnPageLoad", "false")
        reject { project(source) }
        invalid.put("autofillOnPageLoad", true).put("passwordRevisionDate", "invalid")
        reject { project(source) }
    }

    @Test fun olderSecureNoteKindsAreReadAsGenericAndOnlyZeroIsWritten() {
        val data = JSONObject().put("type", "secureNote")
        val source = JSONObject().put("name", "Note").put("typeData", data)
        for (kind in listOf(0, 1, 255)) {
            data.put("secureNoteType", kind)
            val legacy = project(source, wire(2))
            check(legacy.getJSONObject("secureNote").getInt("type") == 0)
            val typed = patch(legacy).getJSONObject("typeData")
            check(typed.getString("type") == "secureNote" && typed.getInt("secureNoteType") == 0)
        }
        data.put("secureNoteType", 256)
        reject { project(source, wire(2)) }
    }

    @Test fun passkeyRowsRetainOpaqueAlgorithmsOptionalNamesAndLargeUnsigned32Counters() {
        val source = login()
        val records = JSONArray()
        val algorithms = listOf("ECDSA", "ML-DSA-44")
        for (i in algorithms.indices) {
            records.put(JSONObject()
                .put("credentialId", if (i == 0) "b64.AQIDBA" else "37e8dcc4-0b36-44d1-a2eb-f4d89f2ef001")
                .put("keyType", "public-key").put("keyAlgorithm", algorithms[i])
                .put("keyCurve", if (i == 0) "P-521" else "").put("keyValue", "opaque-private-$i")
                .put("rpId", "site.example").put("userHandle", JSONObject.NULL)
                .put("userName", "").put("counter", 0xffffffffL - i)
                .put("discoverable", i == 0).put("creationDate", revision))
        }
        source.getJSONObject("typeData").put("fido2Credentials", records)
        val legacy = project(source)
        check(!legacy.toString().contains("opaque-private-"))
        val roundTrip = patch(legacy).getJSONObject("typeData").getJSONArray("fido2Credentials")
        for (i in algorithms.indices) {
            val row = roundTrip.getJSONObject(i)
            check(row.getString("keyValue") == records.getJSONObject(i).getString("keyValue"))
            check(row.getString("keyAlgorithm") == algorithms[i])
            check(row.getString("keyCurve") == records.getJSONObject(i).getString("keyCurve"))
            check(row.get("counter") == 0xffffffffL - i && row.get("discoverable") == (i == 0))
            check(row.has("userHandle") && row.isNull("userHandle") && !row.has("rpName"))
            check(row.getString("userName").isEmpty())
        }
        legacy.getJSONObject("login").getJSONArray("fido2Credentials").remove(0)
        val left = patch(legacy).getJSONObject("typeData").getJSONArray("fido2Credentials")
        check(left.length() == 1 && left.getJSONObject(0).getString("keyAlgorithm") == "ML-DSA-44")
        records.put(records.getJSONObject(0))
        reject { project(source) }
    }
}

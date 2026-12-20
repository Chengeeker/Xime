package com.kingzcheung.xime.password

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordlessSaveTest {
    private val key = BitwardenCrypto.Key(ByteArray(32) { 1 }, ByteArray(32) { 2 })
    private val source = VerifiedCaller("example.browser", "https://example.test", "example.test")
    private val user = "sample"
    private val id = "11111111-2222-4333-8444-555555555555"

    private fun original(): JSONObject {
        val entry = BitwardenVaultEntry(
            title = "Example", values = mapOf("username" to user), uris = listOf(source.uri),
        )
        val cipher = BitwardenEntryCodec.encodeForWrite(entry, null, key)
            .put("id", id).put("revisionDate", "2026-01-01T00:00:00Z")
        val itemKey = BitwardenEntryCodec.itemKey(cipher, key)
        try {
            fun encrypted(value: String) = BitwardenCrypto.encryptString(value, itemKey)
            val record = JSONObject().put("credentialId", encrypted(id))
                .put("rpId", encrypted("example.test")).put("userName", encrypted(user))
                .put("keyValue", encrypted("opaque-test-value")).put("counter", encrypted("0"))
            cipher.getJSONObject("login").put("fido2Credentials", JSONArray().put(record))
        } finally {
            itemKey.clear()
        }
        return cipher
    }

    private fun sync(cipher: JSONObject) = JSONObject().put("ciphers", JSONArray().put(cipher))
    private fun decode(cipher: JSONObject) = requireNotNull(BitwardenEntryCodec.decode(cipher, key))

    @Test fun explicitUpdatePreservesPasskeyWithoutOfferingEmptyPassword() {
        val cipher = original()
        val entry = decode(cipher)
        assertTrue(BitwardenVaultRepository.decodeItems(sync(cipher).toString(), key).isEmpty())
        assertTrue(entry.passkeys.size == 1)
        assertTrue(PasswordSavePolicy.eligible(source, user, null, entry))
        val draft = PasswordSavePolicy.draft(source, user, "example-value", entry)
        val change = VaultWrite.prepare(VaultMutation.Save, draft, cipher, key, id, null)
        assertTrue(change.method == "PUT" && change.path == "/ciphers/$id")
        val updated = JSONObject(requireNotNull(change.body).toString()).put("id", id)
        val first = cipher.getJSONObject("login").getJSONArray("fido2Credentials")
        val second = updated.getJSONObject("login").getJSONArray("fido2Credentials")
        assertTrue(second.length() == 1)
        val record = first.getJSONObject(0)
        assertTrue(record.keys().asSequence().all { record.get(it) == second.getJSONObject(0).get(it) })
        VaultWrite.validateSync(VaultMutation.Save, draft, change, JSONObject(), sync(updated), key)
        assertTrue(BitwardenVaultRepository.decodeItems(sync(updated).toString(), key).single().id == id)
    }

    @Test fun rejectsMissingOrDifferentAccountAndDisallowedOrigin() {
        val entry = decode(original())
        assertFalse(PasswordSavePolicy.eligible(source, "", null, entry))
        assertFalse(PasswordSavePolicy.eligible(source, "Sample", null, entry))
        assertFalse(PasswordSavePolicy.eligible(source, user, null, entry.copy(revision = "")))
        assertFalse(PasswordSavePolicy.eligible(source, user, null, entry.copy(values = entry.values + ("password" to "set"))))
        val other = VerifiedCaller("example.browser", "https://other.example.test", "other.example.test")
        assertFalse(PasswordSavePolicy.eligible(other, user, null, entry))
    }

    @Test fun rejectsNeverMatchMissingChecksumAndReadOnlyLogins() {
        val cipher = original()
        val row = cipher.getJSONObject("login").getJSONArray("uris").getJSONObject(0)
        row.put("match", 5)
        assertFalse(PasswordSavePolicy.eligible(source, user, null, decode(cipher)))
        row.remove("match")
        row.remove("uriChecksum")
        assertFalse(PasswordSavePolicy.eligible(source, user, null, decode(cipher)))
        assertFalse(PasswordSavePolicy.eligible(source, user, null, decode(original().put("edit", false))))
    }
}

package com.kingzcheung.xime.password

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class BitwardenV2UriOrderTest {
    @Test fun editingPasswordKeepsInterleavedMatchesAndEmptyPlaceholders() {
        val user = BitwardenCrypto.Key(ByteArray(32) { it.toByte() }, ByteArray(32) { (it + 32).toByte() })
        try {
            val first = "https://mail.example"
            val second = "https://notes.example"
            val source = JSONArray()
                .put(JSONObject().put("uri", first).put("match", 0))
                .put(JSONObject().put("uri", JSONObject.NULL).put("match", JSONObject.NULL))
                .put(JSONObject().put("uri", second).put("match", 1))
                .put(JSONObject().put("uri", first).put("match", 5))
                .put(JSONObject().put("uri", "").put("match", 3))
            val wire = JSONObject().put("id", "7a607bb3-4ff6-477a-b22a-f74f20901342")
                .put("type", 1).put("revisionDate", "2026-10-14T03:04:05.001Z")
            val content = JSONObject().put("name", "Test").put("typeData",
                JSONObject().put("type", "login").put("uris", source).put("password", "first"))
            val legacy = BitwardenV2Projection.toLegacy(wire, content, user)
            val before = requireNotNull(BitwardenEntryCodec.decode(legacy, user))
            check(before.uris == listOf(first, second))
            val after = before.copy(values = before.values + ("password" to "second"))
            val updated = BitwardenEntryCodec.encodeForWrite(after, legacy, user)
            val patch = BitwardenV2Projection.toPatch(updated, user).getJSONObject("typeData")
            val current = patch.getJSONArray("uris")
            check(current.length() == source.length())
            for (i in 0 until source.length()) {
                check(current.getJSONObject(i).get("uri") == source.getJSONObject(i).get("uri"))
                check(current.getJSONObject(i).get("match") == source.getJSONObject(i).get("match"))
            }
            val extra = "https://extra.example.org"
            val replaced = after.copy(uris = listOf(second, extra))
            check(replaced.hasUriConflict)
            check(runCatching {
                BitwardenEntryCodec.encodeForWrite(replaced.copy(uriRules = emptyMap()), legacy, user)
            }.exceptionOrNull() is IllegalArgumentException)
            val added = after.copy(uris = after.uris + extra)
            check(!added.hasUriConflict)
            val appended = BitwardenEntryCodec.encodeForWrite(added, legacy, user)
            val rows = BitwardenV2Projection.toPatch(appended, user).getJSONObject("typeData").getJSONArray("uris")
            check(rows.length() == source.length() + 1)
            for (i in 0 until source.length()) {
                check(rows.getJSONObject(i).get("uri") == source.getJSONObject(i).get("uri"))
                check(rows.getJSONObject(i).get("match") == source.getJSONObject(i).get("match"))
            }
            check(rows.getJSONObject(source.length()).getString("uri") == extra)
            check(rows.getJSONObject(source.length()).isNull("match"))
            val deleted = BitwardenEntryCodec.encodeForWrite(after.copy(uris = listOf(second)), legacy, user)
            val remaining = BitwardenV2Projection.toPatch(deleted, user).getJSONObject("typeData").getJSONArray("uris")
            check(remaining.length() == 1 && remaining.getJSONObject(0).getString("uri") == second)
            check(remaining.getJSONObject(0).getInt("match") == 1)
        } finally {
            user.clear()
        }
    }
}

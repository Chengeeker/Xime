package com.kingzcheung.xime.password

import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject

/**
 * Only authenticated v2 envelopes cross the network or enter the disk cache.
 * The existing entry editor and passkey code see a session-encrypted view.
 */
@Keep
internal object BitwardenV2 {
    private val loaded by lazy {
        try {
            System.loadLibrary("xime_vault")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private external fun exchange(key: ByteArray, payload: ByteArray): ByteArray?

    private fun call(sync: JSONObject, key: BitwardenCrypto.Key, request: JSONObject): JSONObject {
        check(loaded)
        val accountKey = requireNotNull(key.versioned)
        val profile = sync.getJSONObject("profile")
        val decryption = sync.optJSONObject("userDecryption")
        val id = decryption?.stringOrEmpty("userKeyId").orEmpty().ifBlank {
            decryption?.optJSONObject("masterPasswordUnlock")?.stringOrEmpty("containedKeyId").orEmpty()
        }
        request.put("accountKeys", profile.optJSONObject("accountKeys") ?: profile.getJSONObject("AccountKeys"))
        if (id.isNotBlank()) request.put("keyId", id)
        val bytes = request.toString().toByteArray()
        val reply = try {
            checkNotNull(exchange(accountKey, bytes)) { "未能验证 Bitwarden 新版账户或条目" }
        } finally { bytes.fill(0) }
        return try { JSONObject(reply.toString(Charsets.UTF_8)) } finally { reply.fill(0) }
    }

    fun project(wire: String, key: BitwardenCrypto.Key): String {
        if (key.versioned == null) return wire
        val sync = JSONObject(wire)
        val ciphers = sync.getJSONArray("ciphers")
        val folders = sync.optJSONArray("folders") ?: JSONArray()
        require(ciphers.length() <= 100_000 && folders.length() <= 100_000)
        val result = call(sync, key, JSONObject().put("operation", "read")
            .put("ciphers", ciphers).put("folders", folders))
        val contents = result.getJSONArray("ciphers")
        val names = result.getJSONArray("folders")
        require(contents.length() == ciphers.length() && names.length() == folders.length())
        for (index in 0 until folders.length()) {
            if (!names.isNull(index)) folders.getJSONObject(index).put(
                "name", BitwardenCrypto.encryptString(names.getString(index), key),
            )
        }
        for (index in 0 until ciphers.length()) {
            val item = ciphers.getJSONObject(index)
            val content = contents.optJSONObject(index)
            val view = content?.let {
                try {
                    BitwardenV2Projection.toLegacy(item, it, key).also { projected ->
                        if (item.isNull("key")) projected.put("edit", false)
                    }
                } catch (_: Exception) { null }
            }
            // Never interpret other server fields as a fallback for an unreadable envelope.
            ciphers.put(index, view ?: item.put("partialData", true))
        }
        return sync.toString()
    }

    fun seal(
        change: VaultChange, wire: JSONObject, original: JSONObject?, key: BitwardenCrypto.Key,
    ): VaultChange {
        val body = change.body ?: return change
        if (key.versioned == null) return change
        require(body.getString("encryptedFor") == wire.getJSONObject("profile").getString("id"))
        val patch = BitwardenV2Projection.toPatch(body, key)
        if (original != null && body.getInt("type") == 2) {
            patch.getJSONObject("typeData").remove("secureNoteType")
        }
        val result = call(wire, key, JSONObject().put("operation", "write")
            .put("original", original).put("patch", patch))
        val sealed = JSONObject()
        for (name in listOf("type", "favorite", "folderId", "reprompt", "encryptedFor", "lastKnownRevisionDate", "attachments2")) {
            if (body.has(name)) sealed.put(name, body.get(name))
        }
        val id = result.getString("keyId")
        require(id.matches(Regex("[0-9a-f]{32}")))
        sealed.put("encryptedByKeyId", id).put("data", result.getString("data")).put("key", result.getString("key"))
        return VaultChange(change.method, change.path, sealed)
    }

    fun sameEnvelope(a: JSONObject, b: JSONObject): Boolean =
        a.stringOrEmpty("key").isNotEmpty() && a.stringOrEmpty("data").isNotEmpty() &&
            a.getString("key") == b.stringOrEmpty("key") && a.getString("data") == b.stringOrEmpty("data")

    fun validateSaved(
        entry: BitwardenVaultEntry, sent: JSONObject, receipt: JSONObject, wire: JSONObject,
        projected: JSONObject, key: BitwardenCrypto.Key,
    ) {
        val responseId = receipt.stringOrEmpty("id")
        val id = entry.id.ifEmpty { responseId }
        require(responseId.isEmpty() || id == responseId)
        val rows = wire.getJSONArray("ciphers")
        val index = (0 until rows.length()).single {
            val row = rows.getJSONObject(it)
            (id.isEmpty() || row.stringOrEmpty("id") == id) && sameEnvelope(row, sent)
        }
        val cipher = projected.getJSONArray("ciphers").getJSONObject(index)
        require(VaultWrite.validId(cipher.getString("id")) && cipher.isNull("organizationId") && !cipher.isTrashed())
        val saved = requireNotNull(BitwardenEntryCodec.decode(cipher, key))
        require(saved.unavailableReason.isEmpty() && saved.type == entry.type && saved.title == entry.title)
        require(saved.notes == entry.notes && saved.favorite == entry.favorite && saved.folderId.equals(entry.folderId, true))
        require(entry.values.all { (name, value) -> saved.values[name] == value })
        require(entry.uris.filter(String::isNotBlank).distinct() == saved.uris)
    }
}

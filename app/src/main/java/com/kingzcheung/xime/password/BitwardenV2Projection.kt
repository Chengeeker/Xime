package com.kingzcheung.xime.password

import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** In-memory adapter only. Neither the projection nor the plaintext patch is a server request. */
internal object BitwardenV2Projection {
    private val sections = listOf(
        "login", "secureNote", "card", "identity", "sshKey", "bankAccount", "driversLicense", "passport",
    )
    private val contentKeys = sections.toSet() + setOf(
        "data", "key", "typeData", "name", "notes", "fields", "passwordHistory",
    )
    private val requiredCredential = listOf("credentialId", "keyType", "keyAlgorithm", "keyCurve", "keyValue", "rpId")
    private val optionalCredential = listOf("rpName", "userHandle", "userName", "userDisplayName")

    fun toLegacy(wire: JSONObject, content: JSONObject, key: BitwardenCrypto.Key): JSONObject {
        val type = personalType(wire)
        val result = JSONObject()
        for (name in wire.keys()) {
            if (name !in contentKeys) result.put(name, wire.get(name))
        }
        // Detach mutable metadata, including permissions and attachment descriptors.
        return Transfer(key, projecting = true).convert(content, JSONObject(result.toString()), type)
    }

    fun toPatch(legacy: JSONObject, key: BitwardenCrypto.Key): JSONObject {
        val type = personalType(legacy)
        require(legacy.isNull("data") && !legacy.isTrashed() && legacy.isNull("archivedDate"))
        require(legacy.optBoolean("edit", true))
        require(legacy.isNull("key") || legacy.stringOrEmpty("key").startsWith("2."))
        // VaultWrite wraps a fresh item key on create. An existing projection uses the session key.
        val itemKey = BitwardenEntryCodec.itemKey(legacy, key)
        return try {
            Transfer(itemKey, projecting = false).convert(legacy, JSONObject(), type)
        } finally {
            if (itemKey !== key) itemKey.clear()
        }
    }

    private fun personalType(cipher: JSONObject): Int {
        require(cipher.isNull("organizationId") && cipher.isNull("partialData") && !cipher.optBoolean("partial", false))
        require(cipher.optBoolean("viewPassword", true) && (cipher.isNull("reprompt") || cipher.optInt("reprompt", -1) == 0))
        return integer(cipher.opt("type")).also { require(it in 1..sections.size) }
    }

    private fun integer(value: Any?): Int {
        require(value is Int || value is Long)
        return value.toString().toIntOrNull() ?: error("Invalid numeric field")
    }

    private fun checksum(uri: String): String {
        val bytes = uri.toByteArray()
        return try {
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
        } finally {
            bytes.fill(0)
        }
    }

    private class Transfer(private val key: BitwardenCrypto.Key, private val projecting: Boolean) {
        fun convert(source: JSONObject, result: JSONObject, type: Int): JSONObject {
            val section = sections[type - 1]
            val input = requireNotNull(source.optJSONObject(if (projecting) "typeData" else section))
            val output = JSONObject()
            if (projecting) require(input.opt("type") == section) else output.put("type", section)
            text(source, result, "name", required = true)
            text(source, result, "notes")
            rows(source, result, "fields") { row, dest ->
                text(row, dest, "name")
                text(row, dest, "value")
                dest.put("type", integer(row.opt("type")).also { require(it in 0..3) })
                copyOptional(row, dest, "linkedId") {
                    val id = integer(it)
                    id in 100..101 || id in 300..305 || id in 400..418
                }
            }
            rows(source, result, "passwordHistory") { row, dest ->
                text(row, dest, "password", required = true)
                date(row, dest, "lastUsedDate", required = true)
            }
            for (field in BitwardenEntryCodec.fields.getValue(type).keys) {
                val blobName = if (type == 5 && field == "keyFingerprint") "fingerprint" else field
                // The SDK uses strings (including empty values) for both SSH public fields.
                if (!projecting && type == 5 && field != "privateKey" && input.isNull(field)) {
                    if (input.has(field) || source.isNull("id")) output.put(blobName, "")
                } else {
                    text(input, output, field, blobName, required = type == 5)
                }
            }
            when (type) {
                1 -> login(input, output)
                2 -> {
                    // Older note kinds deserialize to SecureNoteType.Generic in the SDK.
                    val kind = integer(input.opt(if (projecting) "secureNoteType" else "type"))
                    require(kind == 0 || (projecting && kind in 1..255))
                    output.put(if (projecting) "type" else "secureNoteType", 0)
                }
            }
            return result.put(if (projecting) section else "typeData", output)
        }

        private fun seal(value: String) = BitwardenCrypto.encryptString(value, key)

        private fun open(value: Any?): String {
            require(value is String && value.startsWith("2."))
            return BitwardenCrypto.decryptString(value, key)
        }

        private fun text(
            from: JSONObject, to: JSONObject, name: String, blobName: String = name, required: Boolean = false,
        ) {
            val src = if (projecting) blobName else name
            val dst = if (projecting) name else blobName
            if (from.isNull(src)) {
                require(!required)
                if (from.has(src)) to.put(dst, JSONObject.NULL)
                return
            }
            val value = from.opt(src)
            require(value is String)
            to.put(dst, if (projecting) seal(value) else open(value))
        }

        private fun copyOptional(from: JSONObject, to: JSONObject, name: String, valid: (Any) -> Boolean) {
            if (!from.has(name)) return
            val value = from.get(name)
            require(value === JSONObject.NULL || valid(value))
            to.put(name, value)
        }

        private fun date(from: JSONObject, to: JSONObject, name: String, required: Boolean = false) {
            if (required) require(!from.isNull(name))
            copyOptional(from, to, name) { it is String && runCatching { Instant.parse(it) }.isSuccess }
        }

        private fun rows(
            from: JSONObject, to: JSONObject, name: String, row: (JSONObject, JSONObject) -> Unit,
        ) {
            // Omission preserves the original CBOR field. Explicit clears must be JSON arrays.
            if (!from.has(name)) return
            val result = JSONArray()
            if (!from.isNull(name)) {
                val items = requireNotNull(from.optJSONArray(name))
                for (i in 0 until items.length()) {
                    val dest = JSONObject()
                    row(requireNotNull(items.optJSONObject(i)), dest)
                    result.put(dest)
                }
            }
            to.put(name, result)
        }

        private fun login(from: JSONObject, to: JSONObject) {
            date(from, to, "passwordRevisionDate")
            copyOptional(from, to, "autofillOnPageLoad") { it is Boolean }
            if (from.has("httpAuthenticationEnabled")) {
                val enabled = from.opt("httpAuthenticationEnabled")
                require(enabled is Boolean)
                to.put("httpAuthenticationEnabled", enabled)
            }
            require(projecting || from.isNull("uri"))
            rows(from, to, "uris") { row, dest ->
                copyOptional(row, dest, "match") { integer(it) in 0..5 }
                text(row, dest, "uri")
                val plain = if (projecting) row else dest
                if (!plain.isNull("uri")) {
                    // LoginUriDataV1 is authenticated by the envelope. Only the legacy view uses this checksum.
                    val sum = checksum(plain.getString("uri"))
                    if (projecting) dest.put("uriChecksum", seal(sum))
                    else require(open(row.opt("uriChecksum")) == sum)
                } else if (!projecting) {
                    require(row.isNull("uriChecksum"))
                }
            }
            val ids = mutableSetOf<String>()
            rows(from, to, "fido2Credentials") { row, dest ->
                requiredCredential.forEach { text(row, dest, it, required = true) }
                optionalCredential.forEach { text(row, dest, it) }
                date(row, dest, "creationDate", required = true)
                val plain = if (projecting) row else dest
                require(ids.add(plain.getString("credentialId")))
                if (projecting) {
                    val counter = row.opt("counter")
                    val discoverable = row.opt("discoverable")
                    require(counter is Int || counter is Long)
                    require((counter as Number).toLong() >= 0 && discoverable is Boolean)
                    dest.put("counter", seal(counter.toString()))
                    dest.put("discoverable", seal(discoverable.toString()))
                } else {
                    val counter = open(row.opt("counter")).toLongOrNull()
                    require(counter != null && counter >= 0)
                    dest.put("counter", counter)
                    dest.put("discoverable", requireNotNull(open(row.opt("discoverable")).toBooleanStrictOrNull()))
                }
            }
        }
    }
}

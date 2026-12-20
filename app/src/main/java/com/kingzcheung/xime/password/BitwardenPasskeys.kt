package com.kingzcheung.xime.password

import java.nio.ByteBuffer
import java.security.interfaces.ECPublicKey
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Works only with an already unlocked personal login. Caller supplies verified origin and consent. */
internal object BitwardenPasskeys {
    private const val COLLECTION = "fido2Credentials"
    private const val MAX_COUNTER = 0xffffffffL

    class Info internal constructor(
        val credentialId: String,
        val rpId: String,
        val rpName: String,
        val userHandle: String,
        val userName: String,
        val userDisplayName: String,
        val discoverable: Boolean,
        val counter: Long,
        val createdAt: String,
        internal val curve: PasskeyCurve?,
    ) {
        val usable: Boolean get() = curve != null && counter in 0 until MAX_COUNTER
    }

    class Creation internal constructor(
        val rpId: String,
        val rpName: String,
        val userName: String,
        val userDisplayName: String,
        val userHandle: String,
        val excludeIds: Set<String>,
        val verificationRequired: Boolean,
        val discoverable: Boolean,
        internal val challenge: String,
        internal val credProps: Boolean,
        internal val curve: PasskeyCurve,
    ) {
        fun excludes(info: Info) = rpId == info.rpId && info.credentialId in excludeIds
    }

    class Assertion internal constructor(
        val rpId: String,
        val allowIds: Set<String>,
        val verificationRequired: Boolean,
        internal val challenge: String,
    ) {
        fun matches(info: Info): Boolean = info.usable && rpId == info.rpId &&
            if (allowIds.isEmpty()) info.discoverable && info.userHandle.isNotEmpty()
            else info.credentialId in allowIds
    }

    fun parseCreate(requestJson: String, defaultRpId: String? = null): Creation =
        PasskeyOptions.create(requestJson, defaultRpId)

    fun parseGet(requestJson: String, defaultRpId: String? = null): Assertion =
        PasskeyOptions.get(requestJson, defaultRpId)

    private fun eligible(cipher: JSONObject, includeArchived: Boolean): Boolean =
        cipher.optInt("type") == 1 && cipher.isNull("organizationId") && cipher.isNull("partialData") &&
            (cipher.isNull("data") || cipher.opt("data") == "") && cipher.optBoolean("viewPassword", true) &&
            (cipher.isNull("reprompt") || cipher.optInt("reprompt", -1) == 0) && !cipher.optBoolean("deleted") &&
            cipher.isNull("deletedDate") && (includeArchived || cipher.isNull("archivedDate"))

    private inline fun <T> withKey(cipher: JSONObject, userKey: BitwardenCrypto.Key, use: (BitwardenCrypto.Key) -> T): T {
        val wrapped = cipher.stringOrEmpty("key")
        if (wrapped.isEmpty()) return use(userKey)
        require(wrapped.startsWith("2."))
        val key = BitwardenCrypto.decryptUserKey(wrapped, userKey)
        return try { use(key) } finally { key.clear() }
    }

    private fun JSONObject.records(): JSONArray = if (isNull(COLLECTION)) JSONArray() else getJSONArray(COLLECTION)

    private fun JSONObject.encrypted(name: String): String =
        (get(name) as String).also { require(it.length <= 16_384 && it.startsWith("2.")) }

    private fun JSONObject.plain(name: String, key: BitwardenCrypto.Key): String =
        BitwardenCrypto.decryptString(encrypted(name), key)

    private fun JSONObject.id(key: BitwardenCrypto.Key): String {
        val stored = plain("credentialId", key)
        if (stored.startsWith("b64.")) return WebAuthnData.normalized(stored.substring(4), 1023)
        val uuid = UUID.fromString(stored)
        require(uuid.toString().equals(stored, ignoreCase = true))
        return WebAuthnData.b64(uuid.bytes())
    }

    private fun UUID.bytes() = ByteBuffer.allocate(16).putLong(mostSignificantBits).putLong(leastSignificantBits).array()

    private fun JSONObject.info(key: BitwardenCrypto.Key): Info {
        fun field(name: String) = if (isNull(name)) "" else plain(name, key)
        fun label(name: String) = if (opt(name) == "") "" else field(name)
        val type = field("keyType").ifEmpty { "public-key" }
        val algorithm = field("keyAlgorithm").ifEmpty { "ECDSA" }
        val curveName = field("keyCurve").ifEmpty { "P-256" }
        val curve = PasskeyCurve.entries.find { it.nameInVault == curveName }
            ?.takeIf { type == "public-key" && algorithm == "ECDSA" && !isNull("keyValue") }
        val handle = field("userHandle")
        return Info(
            credentialId = id(key),
            rpId = WebAuthnData.domain(plain("rpId", key)),
            rpName = label("rpName"),
            userHandle = if (handle.isEmpty()) "" else WebAuthnData.normalized(handle, 64),
            userName = label("userName"),
            userDisplayName = label("userDisplayName"),
            discoverable = field("discoverable") == "true",
            counter = field("counter").toLongOrNull() ?: -1,
            createdAt = stringOrEmpty("creationDate"),
            curve = curve,
        )
    }

    fun metadata(
        cipher: JSONObject,
        userKey: BitwardenCrypto.Key,
        includeArchived: Boolean = false,
    ): List<Info> {
        if (!eligible(cipher, includeArchived)) return emptyList()
        val records = cipher.optJSONObject("login")?.optJSONArray(COLLECTION) ?: return emptyList()
        if (records.length() == 0) return emptyList()
        return withKey(cipher, userKey) { key ->
            (0 until records.length()).mapNotNull { index ->
                // A malformed imported record does not disable the other credentials.
                runCatching { records.getJSONObject(index).info(key) }.getOrNull()
            }
        }
    }

    fun create(
        request: Creation,
        origin: String,
        clientDataHash: ByteArray?,
        userVerified: Boolean,
        cipher: JSONObject,
        userKey: BitwardenCrypto.Key,
        androidPackageName: String? = null,
    ): String {
        require(eligible(cipher, false) && cipher.optBoolean("edit", true))
        require(!request.verificationRequired || userVerified)
        val client = WebAuthnData.clientData(
            "create", request.rpId, origin, request.challenge, clientDataHash, androidPackageName,
        )
        val login = cipher.getJSONObject("login")
        val records = login.records()
        return withKey(cipher, userKey) { key ->
            for (index in 0 until records.length()) {
                val existing = records.getJSONObject(index).info(key)
                require(!request.excludes(existing))
                require(existing.rpId != request.rpId || existing.userHandle != request.userHandle)
            }
            val id = UUID.randomUUID()
            val pair = request.curve.generate()
            val result = WebAuthnData.registration(id.bytes(), client, request, userVerified, pair.public as ECPublicKey)
            fun seal(value: String) = BitwardenCrypto.encryptString(value, key)
            val record = JSONObject()
                .put("credentialId", seal(id.toString()))
                .put("keyType", seal("public-key"))
                .put("keyAlgorithm", seal("ECDSA"))
                .put("keyCurve", seal(request.curve.nameInVault))
                .put("rpId", seal(request.rpId))
                .put("rpName", seal(request.rpName))
                .put("userHandle", seal(request.userHandle))
                .put("userName", seal(request.userName))
                .put("userDisplayName", seal(request.userDisplayName))
                .put("counter", seal("0"))
                .put("discoverable", seal(request.discoverable.toString()))
                .put("creationDate", Instant.now().toString())
            val der = pair.private.encoded
            try {
                val data = Base64.getUrlEncoder().withoutPadding().encode(der)
                try { record.put("keyValue", BitwardenCrypto.encrypt(data, key)) } finally { data.fill(0) }
            } finally { der.fill(0) }
            login.put(COLLECTION, records.put(record))
            result
        }
    }

    private fun JSONArray.exactIndex(key: BitwardenCrypto.Key, credentialId: String): Int =
        (0 until length()).single { index ->
            runCatching { getJSONObject(index).id(key) }.getOrNull() == credentialId
        }

    fun remove(cipher: JSONObject, userKey: BitwardenCrypto.Key, credentialId: String) {
        require(eligible(cipher, false) && cipher.optBoolean("edit", true))
        val records = cipher.getJSONObject("login").getJSONArray(COLLECTION)
        val index = withKey(cipher, userKey) { key -> records.exactIndex(key, credentialId) }
        records.remove(index)
    }

    /** Non-zero counters require a conditional write of the updated cipher before delivery. */
    fun sign(
        request: Assertion,
        origin: String,
        clientDataHash: ByteArray?,
        userVerified: Boolean,
        cipher: JSONObject,
        userKey: BitwardenCrypto.Key,
        credentialId: String,
        androidPackageName: String? = null,
        persistCounter: Boolean = false,
    ): String {
        require(eligible(cipher, false) && (!request.verificationRequired || userVerified))
        val client = WebAuthnData.clientData(
            "get", request.rpId, origin, request.challenge, clientDataHash, androidPackageName,
        )
        val records = cipher.getJSONObject("login").getJSONArray(COLLECTION)
        return withKey(cipher, userKey) { key ->
            val record = records.getJSONObject(records.exactIndex(key, credentialId))
            val info = record.info(key)
            require(request.matches(info) && (info.counter == 0L || (persistCounter && cipher.optBoolean("edit", true))))
            val count = if (info.counter == 0L) 0L else info.counter + 1
            val authData = WebAuthnData.authData(request.rpId, userVerified, count)
            val data = BitwardenCrypto.decryptBytes(record.encrypted("keyValue"), key)
            val signature = try {
                val der = Base64.getUrlDecoder().decode(data)
                try {
                    requireNotNull(info.curve).sign(der, authData, clientDataHash ?: WebAuthnData.hash(client))
                } finally { der.fill(0) }
            } finally { data.fill(0) }
            val response = JSONObject().put("clientDataJSON", WebAuthnData.b64(client))
                .put("authenticatorData", WebAuthnData.b64(authData))
                .put("signature", WebAuthnData.b64(signature))
                .put("userHandle", if (info.userHandle.isEmpty()) JSONObject.NULL else info.userHandle)
            val result = WebAuthnData.responseJson(credentialId, response)
            if (count != 0L) record.put("counter", BitwardenCrypto.encryptString(count.toString(), key))
            result
        }
    }
}

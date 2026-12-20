package com.kingzcheung.xime.password

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object PasskeyOptions {
    @OptIn(ExperimentalSerializationApi::class)
    private val parser = Json { maxNestingDepth = 16 }
    private val preferences = setOf("required", "preferred", "discouraged")

    private fun options(json: String): JsonObject {
        require(json.length in 2..262_144)
        val root = parser.parseToJsonElement(json).jsonObject
        return if ("publicKey" in root) {
            require(root.size == 1)
            root.getValue("publicKey").jsonObject
        } else root
    }

    private fun JsonObject.field(key: String, fallback: String? = null): String {
        val value = this[key] ?: return requireNotNull(fallback)
        require(value is JsonPrimitive && value.isString)
        return value.content.also { require(it.length <= 4096) }
    }

    private fun JsonObject.bool(key: String): Boolean {
        val value = this[key] ?: return false
        require(value is JsonPrimitive && !value.isString)
        return value.boolean
    }

    private fun JsonObject.optional(key: String) = this[key]?.jsonObject ?: JsonObject(emptyMap())

    private fun JsonObject.required() = field("userVerification", "preferred")
        .also { require(it in preferences) } == "required"

    private fun JsonObject.ids(name: String): Set<String> {
        val descriptors = this[name]?.jsonArray ?: return emptySet()
        require(descriptors.size <= 2048)
        val ids = mutableSetOf<String>()
        for (element in descriptors) {
            val descriptor = element.jsonObject
            val type = descriptor.field("type")
            val id = WebAuthnData.normalized(descriptor.field("id"), 1023)
            if (type == "public-key") ids.add(id)
            else require(name == "allowCredentials" && type.isNotBlank())
        }
        // 非空的允许列表不能因过滤未知类型而变成无约束的可发现凭据查询。
        require(descriptors.isEmpty() || ids.isNotEmpty())
        return ids
    }

    private fun JsonObject.curve(): PasskeyCurve {
        val params: JsonArray = getValue("pubKeyCredParams").jsonArray
        require(params.size <= 256)
        if (params.isEmpty()) return PasskeyCurve.P256
        return requireNotNull(params.firstNotNullOfOrNull {
            val param = it.jsonObject
            if (param.field("type") != "public-key") return@firstNotNullOfOrNull null
            val number = param.getValue("alg").jsonPrimitive
            require(!number.isString)
            PasskeyCurve.entries.find { c -> c.algorithm == number.intOrNull }
        })
    }

    fun create(requestJson: String, defaultRpId: String?): BitwardenPasskeys.Creation {
        val request = options(requestJson)
        val rp = request.getValue("rp").jsonObject
        val rpId = WebAuthnData.domain(rp.field("id", defaultRpId))
        val user = request.getValue("user").jsonObject
        val selector = request.optional("authenticatorSelection")
        val extensions = request.optional("extensions")
        require(selector.field("authenticatorAttachment", "platform") == "platform")
        require(extensions.optional("largeBlob").field("support", "preferred") != "required")
        require(!extensions.bool("enforceCredentialProtectionPolicy"))
        require("payment" !in extensions && request.field("attestation", "none") != "enterprise")
        val resident = selector.field("residentKey", if (selector.bool("requireResidentKey")) "required" else "discouraged")
        require(resident in preferences)
        val userName = user.field("name")
        return BitwardenPasskeys.Creation(
            rpId = rpId,
            rpName = rp.field("name", rpId).ifBlank { rpId },
            userName = userName,
            userDisplayName = user.field("displayName", userName),
            userHandle = WebAuthnData.normalized(user.field("id"), 64),
            excludeIds = request.ids("excludeCredentials"),
            verificationRequired = selector.required(),
            discoverable = resident != "discouraged",
            challenge = WebAuthnData.normalized(request.field("challenge"), 3072),
            credProps = extensions.bool("credProps"),
            curve = request.curve(),
        )
    }

    fun get(requestJson: String, defaultRpId: String?): BitwardenPasskeys.Assertion {
        val request = options(requestJson)
        require("payment" !in request.optional("extensions"))
        return BitwardenPasskeys.Assertion(
            rpId = WebAuthnData.domain(request.field("rpId", defaultRpId)),
            allowIds = request.ids("allowCredentials"),
            verificationRequired = request.required(),
            challenge = WebAuthnData.normalized(request.field("challenge"), 3072),
        )
    }
}

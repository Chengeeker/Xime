package com.kingzcheung.xime.password

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal data class BitwardenVaultEntry(
    val id: String = "",
    val type: Int = 1,
    val title: String = "",
    val values: Map<String, String> = emptyMap(),
    val notes: String = "",
    val uris: List<String> = emptyList(),
    val favorite: Boolean = false,
    val revision: String = "",
    val unavailableReason: String = "",
    val folderId: String = "",
    val archived: Boolean = false,
    val deleted: Boolean = false,
    val passkeys: List<VaultKeySummary> = emptyList(),
    val canDelete: Boolean = !deleted && unavailableReason.isEmpty(),
    val canRestore: Boolean = false,
    val uriRules: Map<String, Boolean> = emptyMap(),
    val passwordlessUris: List<String> = emptyList(),
) {
    val hasUriConflict: Boolean get() = BitwardenEntryCodec.hasUriConflict(uriRules, uris)
    val canManageTrash: Boolean get() = deleted && (canDelete || canRestore)
}

internal data class VaultKeySummary(val id: String, val rpId: String, val account: String, val date: String)

internal object BitwardenEntryCodec {
    val typeNames = mapOf(1 to "登录", 2 to "安全笔记", 3 to "支付卡", 4 to "身份", 5 to "SSH 密钥", 6 to "银行账户", 7 to "驾照", 8 to "护照")
    val fields = mapOf(
        1 to linkedMapOf("username" to "用户名", "password" to "密码", "totp" to "验证器密钥（TOTP）"),
        2 to emptyMap(),
        3 to linkedMapOf("cardholderName" to "持卡人", "brand" to "品牌（Visa / Mastercard 等）", "number" to "卡号", "expMonth" to "到期月份", "expYear" to "到期年份", "code" to "安全码"),
        4 to linkedMapOf("title" to "称谓", "firstName" to "名", "middleName" to "中间名", "lastName" to "姓", "username" to "用户名", "company" to "公司", "email" to "邮箱", "phone" to "电话", "address1" to "地址", "address2" to "地址第二行", "address3" to "地址第三行", "city" to "城市", "state" to "省/州", "postalCode" to "邮编", "country" to "国家", "ssn" to "身份证件号码", "passportNumber" to "护照号码", "licenseNumber" to "驾照号码"),
        5 to linkedMapOf("privateKey" to "私钥", "publicKey" to "公钥", "keyFingerprint" to "密钥指纹"),
        6 to linkedMapOf(
            "bankName" to "银行名称", "nameOnAccount" to "账户名称", "accountType" to "账户类型",
            "accountNumber" to "账号", "routingNumber" to "银行路由号码", "branchNumber" to "分行号码",
            "pin" to "PIN 码", "swiftCode" to "SWIFT 代码", "iban" to "国际银行账号", "bankContactPhone" to "银行电话",
        ),
        7 to linkedMapOf(
            "firstName" to "名", "middleName" to "中间名", "lastName" to "姓", "dateOfBirth" to "出生日期",
            "licenseNumber" to "驾照号码", "issuingCountry" to "签发国家或地区", "issuingState" to "签发省份",
            "issueDate" to "签发日期", "issuingAuthority" to "签发机关", "expirationDate" to "有效期至", "licenseClass" to "准驾车型",
        ),
        8 to linkedMapOf(
            "surname" to "姓", "givenName" to "名", "dateOfBirth" to "出生日期", "sex" to "性别",
            "birthPlace" to "出生地", "nationality" to "国籍", "passportNumber" to "护照号码", "passportType" to "护照类型",
            "issuingCountry" to "签发国家或地区", "issuingAuthority" to "签发机关", "issueDate" to "签发日期",
            "expirationDate" to "有效期至", "nationalIdentificationNumber" to "国民身份证号",
        ),
    )
    private val sections = mapOf(
        1 to "login", 2 to "secureNote", 3 to "card", 4 to "identity",
        5 to "sshKey", 6 to "bankAccount", 7 to "driversLicense", 8 to "passport",
    )
    val sensitiveNames = setOf(
        "password", "totp", "notes", "number", "code", "ssn", "passportNumber", "licenseNumber",
        "privateKey", "accountNumber", "routingNumber", "branchNumber", "pin", "iban",
        "dateOfBirth", "nationalIdentificationNumber",
    )

    // 官方服务既可返回平铺字段，也可在 data 里重复提供 PascalCase 的加密字段。
    fun structured(cipher: JSONObject): JSONObject {
        require(cipher.isNull("partialData") && !cipher.optBoolean("partial", false)) { "条目缺少完整数据" }
        val sectionName = sections[cipher.optInt("type")] ?: return cipher
        val raw = cipher.opt("data")
        if (raw == null || raw === JSONObject.NULL || raw == "") return cipher
        val data = when (raw) {
            is String -> JSONObject(raw)
            is JSONObject -> raw
            else -> throw IllegalArgumentException("不支持的条目格式")
        }
        require(!data.has("format_version") && !data.has("wrapped_cek") && !data.has("envelope")) {
            "此账户使用新版密封条目"
        }
        val result = JSONObject()
        for (field in arrayOf(
            "id", "key", "type", "name", "notes", "fields", "passwordHistory", "favorite", "folderId",
            "organizationId", "reprompt", "archivedDate", "deleted", "deletedDate", "revisionDate",
            "viewPassword", "edit", "permissions", "attachments", "attachments2",
        )) {
            if (cipher.has(field)) result.put(field, cipher.get(field))
        }
        val section = cipher.optJSONObject(sectionName)?.let { JSONObject(it.toString()) } ?: JSONObject()
        val top = setOf("name", "notes", "fields", "passwordHistory")
        for (key in data.keys()) {
            val name = key.replaceFirstChar { it.lowercaseChar() }
            val target = if (name in top) result else section
            if (target.isNull(name) && !data.isNull(key)) target.put(name, normalized(data.get(key)))
        }
        require(result.stringOrEmpty("name").isNotBlank()) { "条目内容缺失" }
        require(cipher.optJSONObject(sectionName) != null || section.length() > 0 || sectionName == "secureNote")
        result.put(sectionName, section)
        return result
    }

    private fun normalized(value: Any): Any = when (value) {
        is JSONObject -> JSONObject().also { dest ->
            for (name in value.keys()) dest.put(name.replaceFirstChar { it.lowercaseChar() }, normalized(value.get(name)))
        }
        is JSONArray -> JSONArray().also { dest ->
            for (i in 0 until value.length()) dest.put(normalized(value.get(i)))
        }
        else -> value
    }

    fun decode(cipher: JSONObject, userKey: BitwardenCrypto.Key): BitwardenVaultEntry? {
        if (!cipher.isNull("organizationId") || cipher.isTrashed()) return null
        val readable = runCatching { structured(cipher) }.getOrElse {
            return BitwardenVaultEntry(
                id = cipher.getString("id"), type = cipher.optInt("type"), title = "受限条目",
                unavailableReason = "条目数据不完整或使用了尚不支持的密封格式",
            )
        }
        return decodePersonal(readable, userKey)
    }

    private fun decodePersonal(cipher: JSONObject, userKey: BitwardenCrypto.Key): BitwardenVaultEntry {
        val type = cipher.optInt("type")
        val key = itemKey(cipher, userKey)
        return try {
            fun plain(value: String) = if (value.isBlank()) "" else BitwardenCrypto.decryptString(value, key)
            val title = plain(cipher.stringOrEmpty("name"))
            val unavailableReason = when {
                type !in sections -> "${typeNames[type] ?: "此类型"}的内容读取与编辑尚未接入"
                cipher.optInt("reprompt", 0) != 0 -> "此条目要求重新验证主密码，请在支持该验证的客户端打开"
                !cipher.isNull("archivedDate") -> "已归档条目，请先在支持归档管理的客户端恢复"
                !cipher.optBoolean("edit", true) || !cipher.optBoolean("viewPassword", true) -> "条目受权限限制"
                title.isBlank() || cipher.optJSONObject(sections.getValue(type)) == null -> "缺少完整条目内容"
                else -> ""
            }
            if (unavailableReason.isNotEmpty()) return BitwardenVaultEntry(
                id = cipher.getString("id"), type = type, title = title, unavailableReason = unavailableReason,
            )
            val section = cipher.optJSONObject(sections.getValue(type)) ?: JSONObject()
            val rows = if (type == 1) uriObjects(section, key) else emptyList()
            val values = fields.getValue(type).keys.associateWith { plain(section.stringOrEmpty(it)) }
            BitwardenVaultEntry(
                id = cipher.getString("id"), type = type,
                title = title, notes = plain(cipher.stringOrEmpty("notes")),
                values = values,
                passwordlessUris = if (type == 1 && values["password"].isNullOrEmpty()) {
                    filteredUris(rows, forFill = true, requireChecksum = key !== userKey)
                } else emptyList(),
                canDelete = cipher.permitsVaultAction("delete"),
                uris = rows.map { it.first }.filter(String::isNotBlank).distinct(),
                uriRules = uriRules(rows, key !== userKey),
                passkeys = if (type == 1) BitwardenPasskeys.metadata(cipher, userKey).map {
                    VaultKeySummary(it.credentialId, it.rpId, it.userName.ifBlank { it.userDisplayName }, it.createdAt.take(10))
                } else emptyList(),
                folderId = cipher.stringOrEmpty("folderId"),
                favorite = cipher.optBoolean("favorite"), revision = cipher.stringOrEmpty("revisionDate"),
            )
        } finally { if (key !== userKey) key.clear() }
    }

    fun inventory(syncJson: String, userKey: BitwardenCrypto.Key, includeHidden: Boolean = false) =
        inventory(JSONObject(syncJson), userKey, includeHidden)

    fun inventory(sync: JSONObject, userKey: BitwardenCrypto.Key, includeHidden: Boolean): List<BitwardenVaultEntry> {
        val ciphers = sync.getJSONArray("ciphers")
        return (0 until ciphers.length()).mapNotNull { index ->
            val cipher = ciphers.optJSONObject(index) ?: return@mapNotNull null
            val deleted = cipher.isTrashed()
            if (deleted && !includeHidden) return@mapNotNull null
            val type = cipher.optInt("type")
            val readable = if (deleted) JSONObject(cipher.toString()).also {
                it.remove("deletedDate")
                it.remove("deleted")
            } else cipher
            val decoded = runCatching { decode(readable, userKey) }.getOrNull()
            val entry = decoded ?: BitwardenVaultEntry(
                id = cipher.stringOrEmpty("id", "unavailable-$index"), type = type,
                title = "${typeNames[type] ?: "其他类型"}条目（暂不可读取）",
                unavailableReason = when {
                    !cipher.isNull("organizationId") -> "组织条目的密钥解密尚未支持"
                    type !in sections -> "条目类型暂不支持读取（类型 $type）"
                    else -> "条目解密失败；已保留同步数据，请重新同步或检查账户密钥"
                },
            )
            val editable = entry.unavailableReason.isEmpty() && entry.revision.isNotBlank()
            val canRestore = deleted && editable && cipher.permitsVaultAction("restore")
            val canDelete = editable && cipher.permitsVaultAction("delete")
            entry.copy(
                favorite = cipher.optBoolean("favorite"), revision = cipher.stringOrEmpty("revisionDate"),
                folderId = cipher.stringOrEmpty("folderId"), archived = !cipher.isNull("archivedDate"),
                deleted = deleted, canRestore = canRestore, canDelete = canDelete,
                unavailableReason = if (deleted && entry.unavailableReason.isEmpty()) {
                    when {
                        canRestore -> "此条目在回收站中，恢复后可以编辑"
                        canDelete -> "此条目仅允许永久删除"
                        else -> "回收站条目缺少操作权限或版本信息"
                    }
                } else entry.unavailableReason,
            )
        }.sortedWith(compareByDescending<BitwardenVaultEntry> { it.favorite }.thenBy { it.title.lowercase(java.util.Locale.ROOT) })
    }

    fun encodeForWrite(
        entry: BitwardenVaultEntry,
        original: JSONObject?,
        userKey: BitwardenCrypto.Key,
    ): JSONObject {
        require(entry.type != 5 || !entry.values["privateKey"].isNullOrBlank()) { "SSH 私钥不能为空" }
        if (original != null) {
            return encode(entry, original, userKey).put("folderId", entry.folderId.ifBlank { JSONObject.NULL })
        }
        val raw = ByteArray(64).also(SecureRandom()::nextBytes)
        val key = BitwardenCrypto.Key(raw.copyOfRange(0, 32), raw.copyOfRange(32, 64))
        return try {
            encode(entry, null, key).put("key", BitwardenCrypto.encrypt(raw, userKey))
        } finally {
            key.clear()
            raw.fill(0)
        }
    }

    fun encode(entry: BitwardenVaultEntry, original: JSONObject?, userKey: BitwardenCrypto.Key): JSONObject =
        encodeStructured(entry, original?.let(::structured), userKey)

    private fun encodeStructured(entry: BitwardenVaultEntry, original: JSONObject?, userKey: BitwardenCrypto.Key): JSONObject {
        require(entry.type in sections && entry.title.isNotBlank() && entry.title.length <= 500)
        require(entry.notes.length <= 10_000 && entry.values.values.all { it.length <= 10_000 })
        require(entry.uris.size <= 100 && entry.uris.all { it.length <= 2_000 })
        if (original != null) {
            require(original.isNull("organizationId") && original.optInt("type") == entry.type)
            require(original.optInt("reprompt", 0) == 0) { "请在官方客户端编辑需要主密码重新验证的条目" }
            require(!original.isTrashed() && original.isNull("archivedDate"))
            require(original.optBoolean("edit", true) && original.optBoolean("viewPassword", true))
            require(original.optJSONObject(sections.getValue(entry.type)) != null)
            require(original.stringOrEmpty("name").isNotBlank())
        }
        val cipher = original?.let { JSONObject(it.toString()) } ?: JSONObject()
            .put("type", entry.type).put("organizationId", JSONObject.NULL)
            .put("folderId", entry.folderId.ifBlank { JSONObject.NULL }).put("reprompt", 0)
        // 服务端优先使用旧 data 副本，提交时只发送更新后的结构字段。
        cipher.remove("data")
        cipher.remove("encryptedByKeyId")
        val key = itemKey(cipher, userKey)
        try {
            fun encrypted(value: String) = if (value.isEmpty()) JSONObject.NULL else BitwardenCrypto.encryptString(value, key)
            cipher.put("name", encrypted(entry.title)).put("notes", encrypted(entry.notes)).put("favorite", entry.favorite)
            val sectionName = sections.getValue(entry.type)
            val section = cipher.optJSONObject(sectionName)?.let { JSONObject(it.toString()) } ?: JSONObject()
            entry.values.forEach { (field, value) ->
                require(field in fields.getValue(entry.type))
                section.put(field, encrypted(value))
            }
            if (entry.type == 1) {
                val oldLogin = original?.optJSONObject("login")
                val oldPassword = oldLogin?.stringOrEmpty("password").orEmpty()
                val previous = if (oldPassword.isNotEmpty()) BitwardenCrypto.decryptString(oldPassword, key) else ""
                if (original != null && "password" in entry.values && previous != entry.values["password"].orEmpty()) {
                    val now = Instant.now().toString()
                    if (oldPassword.isNotEmpty()) {
                        val old = cipher.optJSONArray("passwordHistory") ?: JSONArray()
                        val history = JSONArray().put(JSONObject().put("password", oldPassword).put("lastUsedDate", now))
                        for (index in 0 until minOf(4, old.length())) history.put(old.get(index))
                        cipher.put("passwordHistory", history)
                    }
                    section.put("passwordRevisionDate", now)
                }
                val previousRows = oldLogin?.let { uriObjects(it, key) }.orEmpty()
                val requested = entry.uris.filter(String::isNotBlank).distinct()
                val keyed = key !== userKey
                require(!hasUriConflict(uriRules(previousRows, keyed), requested))
                fun newRow(uri: String) = JSONObject().put("uri", encrypted(uri)).put("match", JSONObject.NULL)
                    .put("uriChecksum", encrypted(uriChecksum(uri)))
                val existing = previousRows.map { it.first }.filter(String::isNotBlank).distinct()
                val rows = section.optJSONArray("uris")
                // 保留交错的同址规则、空行及未知字段。新地址单独校验。
                if (rows != null && rows.length() > 0 && requested.take(existing.size) == existing &&
                    (keyed || previousRows.all { it.second.stringOrEmpty("uriChecksum").isNotBlank() })
                ) {
                    requested.drop(existing.size).forEach { rows.put(newRow(it)) }
                } else {
                    val byUri = previousRows.groupBy { it.first }
                    val uris = JSONArray()
                    requested.forEach { uri ->
                        val matches = byUri[uri]
                        if (matches == null) uris.put(newRow(uri))
                        else for ((_, row) in matches) {
                            // 有独立密钥却缺校验的旧地址必须继续禁止填充。
                            if (!keyed && row.stringOrEmpty("uriChecksum").isBlank()) {
                                row.put("uriChecksum", encrypted(uriChecksum(uri)))
                            }
                            uris.put(row)
                        }
                    }
                    section.put("uris", uris)
                }
                section.remove("uri")
            }
            if (entry.type == 2) section.put("type", 0)
            cipher.put(sectionName, section)
            original?.stringOrEmpty("revisionDate")?.takeIf(String::isNotBlank)?.let { cipher.put("lastKnownRevisionDate", it) }
            // Preserve attachment keys and names when the server accepts the request model.
            original?.optJSONArray("attachments")?.let { attachments ->
                val mapped = JSONObject()
                for (i in 0 until attachments.length()) {
                    val attachment = attachments.getJSONObject(i)
                    mapped.put(attachment.getString("id"), JSONObject().put("fileName", attachment.get("fileName")).put("key", attachment.opt("key") ?: JSONObject.NULL))
                }
                cipher.remove("attachments")
                cipher.put("attachments2", mapped)
            }
            return cipher
        } finally { if (key !== userKey) key.clear() }
    }

    private fun uriChecksum(uri: String): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()))

    // 多行编辑器无法区分换址和先删后加。记录原地址及其是否带有不能自动转移的规则。
    private fun uriRules(rows: List<Pair<String, JSONObject>>, keyed: Boolean): Map<String, Boolean> {
        if (rows.isEmpty()) return emptyMap()
        val rules = mutableMapOf<String, Boolean>()
        for ((uri, row) in rows) {
            if (uri.isBlank()) continue
            rules[uri] = rules[uri] == true || !row.isNull("match") ||
                (keyed && row.stringOrEmpty("uriChecksum").isBlank()) ||
                row.keys().asSequence().any { it != "uri" && it != "uriChecksum" && it != "match" }
        }
        return rules.takeIf { true in it.values }.orEmpty()
    }

    fun hasUriConflict(rules: Map<String, Boolean>, requested: List<String>): Boolean =
        rules.isNotEmpty() && requested.any { it.isNotBlank() && it !in rules } &&
            rules.any { (uri, restricted) -> restricted && uri !in requested }

    private fun uriObjects(login: JSONObject, key: BitwardenCrypto.Key): List<Pair<String, JSONObject>> {
        val items = login.optJSONArray("uris")
        if (items == null || items.length() == 0) {
            val legacy = login.stringOrEmpty("uri")
            return if (legacy.isBlank()) emptyList() else listOf(
                BitwardenCrypto.decryptString(legacy, key) to JSONObject().put("uri", legacy),
            )
        }
        return (0 until items.length()).mapNotNull { index ->
            val item = items.getJSONObject(index)
            val raw = item.stringOrEmpty("uri")
            if (raw.isBlank()) return@mapNotNull null
            val uri = BitwardenCrypto.decryptString(raw, key)
            val checksum = item.stringOrEmpty("uriChecksum")
            if (checksum.isNotBlank()) require(BitwardenCrypto.decryptString(checksum, key) == uriChecksum(uri))
            uri to JSONObject(item.toString())
        }
    }

    fun readUris(
        login: JSONObject,
        key: BitwardenCrypto.Key,
        forFill: Boolean = false,
        requireChecksum: Boolean = false,
    ): List<String> = filteredUris(uriObjects(login, key), forFill, requireChecksum)

    private fun filteredUris(
        rows: List<Pair<String, JSONObject>>, forFill: Boolean, requireChecksum: Boolean,
    ): List<String> = rows.mapNotNull { (uri, row) ->
        // Android only reports the origin for web forms.
        if (uri.isBlank()) return@mapNotNull null
        if (!forFill) return@mapNotNull uri
        if (requireChecksum && row.stringOrEmpty("uriChecksum").isBlank()) return@mapNotNull null
        when (if (row.isNull("match")) 0 else row.optInt("match", -1)) {
            0, 1 -> uri
            2 -> uri.takeIf { it.startsWith("androidapp://") || CredentialOrigins.savedOrigin(it) == it }
            3 -> uri.takeIf { it.startsWith("androidapp://") }
            else -> null
        }
    }.distinct()

    fun itemKey(cipher: JSONObject, userKey: BitwardenCrypto.Key): BitwardenCrypto.Key =
        cipher.stringOrEmpty("key").takeIf(String::isNotBlank)?.let { BitwardenCrypto.decryptUserKey(it, userKey) } ?: userKey
}

internal fun JSONObject.permitsVaultAction(action: String): Boolean {
    if (isNull("permissions")) return true
    val permissions = optJSONObject("permissions") ?: return false
    return permissions.opt("delete") is Boolean && permissions.opt("restore") is Boolean &&
        permissions.opt(action) == true
}

internal fun JSONObject.isTrashed(): Boolean = optBoolean("deleted") || !isNull("deletedDate")

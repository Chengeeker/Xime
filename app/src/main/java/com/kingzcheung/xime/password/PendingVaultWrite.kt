package com.kingzcheung.xime.password

import org.json.JSONObject

/** A missing receipt must survive process death. Only one write may be outstanding. */
internal class PendingVaultWrite private constructor(private val itemId: String?) {
    fun hides(id: String) = itemId == null || (itemId.isNotEmpty() && id.equals(itemId, ignoreCase = true))

    fun excludeFrom(snapshot: JSONObject): JSONObject {
        val entries = snapshot.getJSONArray("ciphers")
        for (index in entries.length() - 1 downTo 0) {
            if (hides(entries.optJSONObject(index)?.stringOrEmpty("id").orEmpty())) entries.remove(index)
        }
        return snapshot
    }

    companion object {
        const val PREF = "pending_write_v1"
        const val MESSAGE = "上次操作待核对。请同步密码库后再修改条目。"

        fun record(accountId: String, itemId: String): String {
            require(accountId.isNotBlank() && '|' !in accountId)
            require(itemId.isEmpty() || VaultWrite.validId(itemId))
            return "$accountId|$itemId"
        }

        fun read(accountId: String?, record: String?): PendingVaultWrite {
            val id = record?.substringAfter('|', missingDelimiterValue = "invalid")
            val valid = !accountId.isNullOrBlank() && record?.substringBefore('|') == accountId &&
                id != null && (id.isEmpty() || VaultWrite.validId(id))
            return PendingVaultWrite(if (valid) id else null)
        }
    }
}

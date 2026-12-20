package com.kingzcheung.xime.password

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PendingVaultWriteTest {
    private val target = "019b0102-3020-7400-8800-1ffd10a130ab"
    private val other = "019b0102-3020-7400-8800-1ffd10a130ac"
    private fun snapshot() = JSONObject().put("ciphers", JSONArray().also { rows ->
        listOf(target, other, target.uppercase()).forEach { rows.put(JSONObject().put("id", it)) }
    })

    @Test fun updateOrDeleteOnlyHidesAffectedCredentials() {
        val pending = PendingVaultWrite.read("user", PendingVaultWrite.record("user", target))
        assertTrue(pending.hides(target))
        assertFalse(pending.hides(other))
        val remaining = pending.excludeFrom(snapshot()).getJSONArray("ciphers")
        assertEquals(1, remaining.length())
        assertEquals(other, remaining.getJSONObject(0).getString("id"))
    }

    @Test fun unknownCreateDoesNotRemovePreviouslySyncedCredentials() {
        val pending = PendingVaultWrite.read("user", PendingVaultWrite.record("user", ""))
        assertFalse(pending.hides(target))
        assertEquals(3, pending.excludeFrom(snapshot()).getJSONArray("ciphers").length())
    }

    @Test fun corruptOrForeignReceiptCannotSelectAnAccount() {
        for (record in listOf(null, "foreign|$target", "user", "user|invalid", "user|$target|")) {
            val pending = PendingVaultWrite.read("user", record)
            assertTrue(pending.hides(target))
            assertEquals(0, pending.excludeFrom(snapshot()).getJSONArray("ciphers").length())
        }
    }
}

package com.kingzcheung.xime.password

import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BitwardenVaultWriteTest {
    private val account = "796331bf-e517-4018-a150-dc9baa1768ff"
    private val item = "73eaec3e-e034-4c1d-a08e-7b59edf0973e"
    private val folder = "55cf4e39-b5b1-4c4a-b20e-7a515ac31a71"
    private val revision = "2026-08-01T12:00:00.12Z"
    private val keyId = "1234567890abcdef1234567890abcdef"
    private val key = BitwardenCrypto.Key(ByteArray(32) { it.toByte() }, ByteArray(32) { (it + 1).toByte() })
    private val login = BitwardenVaultEntry(
        title = "Test login", values = mapOf("username" to "test-user", "password" to "fixture-secret"),
        uris = listOf("https://example.com"),
    )

    private fun JSONObject.copy() = JSONObject(toString())
    private fun JSONObject.saved() = copy().put("id", item).put("revisionDate", revision)
    private fun sync(vararg items: JSONObject) = JSONObject().put("ciphers", JSONArray(items.toList()))
    private fun entry(cipher: JSONObject) = BitwardenEntryCodec.inventory(sync(cipher), key, true).single()
    private fun save(draft: BitwardenVaultEntry, previous: JSONObject? = null) =
        VaultWrite.prepare(VaultMutation.Save, draft, previous, key, account, keyId)
    private fun reject(block: () -> Unit) {
        assertThrows(Exception::class.java) { block() }
    }

    @Test fun allEightPersonalTypesUseFreshWrappedKeysAndCanBeReadBack() {
        val sections = listOf("login", "secureNote", "card", "identity", "sshKey", "bankAccount", "driversLicense", "passport")
        for ((index, section) in sections.withIndex()) {
            val type = index + 1
            val values = BitwardenEntryCodec.fields.getValue(type).keys.associateWith { field ->
                if (field == "privateKey") "multi\nline\n" else "test-$field"
            }
            val draft = BitwardenVaultEntry(type = type, title = "Item-$index", values = values, notes = "Test notes", folderId = folder)
            val request = save(draft)
            assertEquals("POST", request.method)
            assertEquals("/ciphers", request.path)
            val encrypted = requireNotNull(request.body)
            assertTrue(encrypted.has(section))
            assertEquals(account, encrypted.getString("encryptedFor"))
            assertEquals(keyId, encrypted.getString("encryptedByKeyId"))
            assertFalse(encrypted.toString().contains(draft.title))
            assertNotEquals(encrypted.getString("key"), save(draft).body!!.getString("key"))
            val saved = encrypted.saved()
            VaultWrite.validateSync(VaultMutation.Save, draft, request, saved, sync(saved), key)
            val restored = entry(saved)
            assertEquals(values, restored.values)
            assertEquals(folder, restored.folderId)
            val changed = restored.copy(title = "Changed", favorite = true, folderId = "")
            val edit = save(changed, saved)
            assertEquals("PUT", edit.method)
            assertEquals("/ciphers/$item", edit.path)
            val edited = requireNotNull(edit.body)
            assertTrue(edited.isNull("folderId"))
            assertEquals(revision, edited.getString("lastKnownRevisionDate"))
            assertEquals(encrypted.getString("key"), edited.getString("key"))
            VaultWrite.validateSync(VaultMutation.Save, changed, edit, JSONObject(), sync(edited.saved()), key)
        }
        assertTrue(BitwardenEntryCodec.sensitiveNames.containsAll(
            listOf("privateKey", "accountNumber", "pin", "licenseNumber", "passportNumber", "nationalIdentificationNumber"),
        ))
        reject { save(BitwardenVaultEntry(type = 5, title = "No key")) }
    }

    @Test fun writeOperationDistinguishesTrashRestoreAndPermanentDelete() {
        val active = save(login).body!!.saved()
        val deleted = active.copy().put("deletedDate", revision)
        val original = entry(active)
        val trash = entry(deleted)
        val empty = JSONObject()
        assertTrue(trash.deleted && trash.canManageTrash && trash.unavailableReason.isNotBlank())
        assertFalse(original.canManageTrash)
        val soft = VaultWrite.prepare(VaultMutation.Trash, original, active, key, account, null)
        val restore = VaultWrite.prepare(VaultMutation.Restore, trash, deleted, key, account, null)
        val hard = VaultWrite.prepare(VaultMutation.DeletePermanently, trash, deleted, key, account, null)
        assertEquals(listOf("PUT", "PUT", "DELETE"), listOf(soft.method, restore.method, hard.method))
        assertEquals(listOf("/ciphers/$item/delete", "/ciphers/$item/restore", "/ciphers/$item"),
            listOf(soft.path, restore.path, hard.path))
        for (change in listOf(soft, restore, hard)) {
            val request = BitwardenVaultRepository.writeRequest("https://vault.test/api" + change.path, "test", change.method, null)
            if (change == hard) assertNull(request.body) else assertEquals(0L, request.body!!.contentLength())
            assertEquals("Bearer test", request.header("Authorization"))
        }
        VaultWrite.validateSync(VaultMutation.Trash, original, soft, empty, sync(deleted), key)
        VaultWrite.validateSync(VaultMutation.Restore, trash, restore, active, sync(active), key)
        VaultWrite.validateSync(VaultMutation.DeletePermanently, trash, hard, empty, sync(), key)
        reject { VaultWrite.validateSync(VaultMutation.Trash, original, soft, empty, sync(active), key) }
        reject { VaultWrite.validateSync(VaultMutation.Restore, trash, restore, active, sync(deleted), key) }
        reject { VaultWrite.validateSync(VaultMutation.DeletePermanently, trash, hard, empty, sync(deleted), key) }
        reject { VaultWrite.prepare(VaultMutation.DeletePermanently, original, active, key, account, keyId) }
        reject { VaultWrite.prepare(VaultMutation.DeletePermanently, trash, active, key, account, keyId) }
        reject { VaultWrite.prepare(VaultMutation.Restore, original, active, key, account, keyId) }
        reject { VaultWrite.prepare(VaultMutation.Trash, trash, deleted, key, account, keyId) }
        reject { save(trash, deleted) }
    }

    @Test fun remoteRestrictionsAreCheckedPerActionEvenAfterOpeningDetails() {
        val active = save(login).body!!.saved()
        val deleted = active.copy().put("deletedDate", revision)
        val trash = entry(deleted)
        for (partial in listOf("partialData", "partial")) {
            reject { VaultWrite.validateRemote(entry(active), VaultMutation.Trash, active.copy().put(partial, true)) }
            for (action in listOf(VaultMutation.Restore, VaultMutation.DeletePermanently)) {
                reject { VaultWrite.validateRemote(trash, action, deleted.copy().put(partial, true)) }
            }
            val restricted = entry(deleted.copy().put(partial, true).put("favorite", true))
            assertFalse(restricted.canManageTrash)
            assertTrue(restricted.favorite)
            assertEquals(revision, restricted.revision)
        }
        for (restore in listOf(true, false)) {
            val remote = deleted.copy().put("permissions", JSONObject().put("restore", restore).put("delete", !restore))
            val item = entry(remote)
            assertTrue(item.canManageTrash)
            assertEquals(restore, item.canRestore)
            assertEquals(!restore, item.canDelete)
            val allowed = if (restore) VaultMutation.Restore else VaultMutation.DeletePermanently
            val denied = if (restore) VaultMutation.DeletePermanently else VaultMutation.Restore
            VaultWrite.validateRemote(item, allowed, remote)
            reject { VaultWrite.validateRemote(trash, denied, remote) }
            reject { VaultWrite.validateRemote(item, denied, deleted) }
        }
        reject { VaultWrite.validateRemote(trash, VaultMutation.Restore, deleted.copy().put("permissions", "bad")) }
    }

    @Test fun staleSessionDataAndUnauthorizedRowsCannotBeDeletedOrOverwritten() {
        val active = save(login).body!!.saved()
        val deleted = active.copy().put("deletedDate", revision)
        val trash = entry(deleted)
        fun verify(remote: JSONObject) = VaultWrite.validateRemote(trash, VaultMutation.DeletePermanently, remote)
        verify(deleted.copy().put("revisionDate", "2026-08-01T12:00:00.1200000+00:00"))
        reject { verify(deleted.copy().put("revisionDate", "2026-08-01T12:00:00.121Z")) }
        reject { verify(deleted.copy().put("revisionDate", JSONObject.NULL)) }
        reject { verify(deleted.copy().put("organizationId", account)) }
        reject { verify(deleted.copy().put("id", folder)) }
        reject { verify(deleted.copy().put("type", 2)) }
        reject { verify(deleted.copy().put("reprompt", 1)) }
        reject { verify(deleted.copy().put("edit", false)) }
        reject { verify(deleted.copy().put("permissions", JSONObject().put("delete", false))) }
        reject { verify(active) }
        reject { save(entry(active), active.copy().put("organizationId", account)) }
        assertFalse(entry(deleted.copy().put("organizationId", account)).canManageTrash)
        assertFalse(entry(deleted.copy().put("reprompt", 1)).canManageTrash)
        assertFalse(entry(deleted.copy().put("permissions", JSONObject().put("restore", false))).canManageTrash)
        assertFalse(VaultWrite.validId("../ciphers"))
        assertFalse(VaultWrite.validId("0-0-0-0-1"))
        reject { save(login.copy(id = item)) }
        reject { VaultWrite.prepare(VaultMutation.Save, login, null, key, account, "invalid-key-id") }
    }

    @Test fun oldDataCannotShadowUpdatedLoginOrDropFieldsPasskeysAndAttachments() {
        val previous = save(login).body!!.saved()
        val loginJson = previous.getJSONObject("login")
        val fields = JSONArray().put(JSONObject().put("name", "encrypted-field").put("type", 1))
        val data = JSONObject().put("Name", previous.get("name")).put("Fields", fields)
            .put("Password", loginJson.get("password")).put("Username", loginJson.get("username"))
            .put("Uris", loginJson.get("uris")).put("Fido2Credentials", JSONArray().put(JSONObject()
                .put("CredentialId", "encrypted-id").put("RpId", "encrypted-rp").put("KeyValue", "encrypted-value")))
        val attachment = JSONObject().put("id", "a1").put("fileName", "encrypted-name").put("key", "encrypted-key")
        previous.put("attachments", JSONArray().put(attachment))
        for (rawData in listOf<Any>(data, data.toString())) {
            for (redundant in listOf(true, false)) {
                val withData = previous.copy().put("data", rawData)
                if (!redundant) {
                    withData.remove("name")
                    withData.remove("login")
                }
                val decoded = entry(withData)
                assertEquals("", decoded.unavailableReason)
                assertEquals(login.title, decoded.title)
                assertEquals(login.values["password"], decoded.values["password"])
                assertEquals(login.uris, decoded.uris)
                assertEquals(1, BitwardenVaultRepository.decodeItems(sync(withData).toString(), key).size)
                val changed = decoded.copy(values = decoded.values + ("password" to "changed"))
                val update = save(changed, withData)
                val outgoing = update.body!!
                assertFalse(outgoing.has("data"))
                assertEquals("changed", entry(outgoing.saved()).values["password"])
                assertEquals("encrypted-field", outgoing.getJSONArray("fields").getJSONObject(0).getString("name"))
                assertEquals("encrypted-key", outgoing.getJSONObject("attachments2").getJSONObject("a1").getString("key"))
                val savedCredential = outgoing.getJSONObject("login").getJSONArray("fido2Credentials").getJSONObject(0)
                assertEquals("encrypted-rp", savedCredential.getString("rpId"))
                assertEquals("encrypted-value", savedCredential.getString("keyValue"))
                val readBack = outgoing.saved()
                VaultWrite.validateSync(VaultMutation.Save, changed, update, readBack, sync(readBack), key)
                readBack.getJSONObject("login").remove("fido2Credentials")
                reject { VaultWrite.validateSync(VaultMutation.Save, changed, update, readBack, sync(readBack), key) }
            }
        }
    }

    @Test fun sealedPartialAndCorruptRowsStayReadOnly() {
        val saved = save(login).body!!.saved()
        val original = entry(saved)
        for (cipher in listOf(
            saved.copy().put("data", JSONObject().put("format_version", 1).put("envelope", "blob").toString()),
            saved.copy().put("partialData", "{}"),
            saved.copy().put("data", "{not-json"),
            saved.copy().put("login", JSONObject.NULL),
            saved.copy().put("viewPassword", false),
        )) {
            assertTrue(entry(cipher).unavailableReason.isNotBlank())
            reject { save(original, cipher) }
            assertTrue(BitwardenVaultRepository.decodeItems(sync(cipher).toString(), key).isEmpty())
        }
    }

    @Test fun activeLoginOtpAndPasskeyHookReceiveRealVaultAndItemKey() {
        var calls = 0
        val request = VaultWrite.prepare(VaultMutation.Save, login, null, key, account, null) { cipher, actualKey ->
            assertSame(key, actualKey)
            val itemKey = BitwardenEntryCodec.itemKey(cipher, actualKey)
            try {
                assertNotSame(key, itemKey)
                val passkey = JSONObject().put("credentialId", BitwardenCrypto.encryptString("credential", itemKey))
                cipher.getJSONObject("login").put("fido2Credentials", JSONArray().put(passkey))
                calls++
            } finally {
                itemKey.clear()
            }
        }
        assertEquals(1, calls)
        val saved = request.body!!.saved()
        val readBack = entry(saved)
        val update = save(readBack.copy(values = readBack.values + ("totp" to "test-totp")), saved)
        val edited = update.body!!.saved()
        val actualKey = BitwardenEntryCodec.itemKey(edited, key)
        try {
            val id = edited.getJSONObject("login").getJSONArray("fido2Credentials").getJSONObject(0).getString("credentialId")
            assertEquals("credential", BitwardenCrypto.decryptString(id, actualKey))
        } finally {
            actualKey.clear()
        }
        assertEquals("test-totp", entry(edited).values["totp"])
        assertEquals(login.values["password"], entry(edited).values["password"])
        reject {
            VaultWrite.prepare(VaultMutation.Save, login.copy(type = 2, values = emptyMap()), null, key, account, null) { _, _ ->
                fail("Non-login must not reach the credential writer")
            }
        }
    }

    @Test fun checksumMatchesSdkAndNeverOrTamperedUrisDoNotFill() {
        val saved = save(login).body!!.saved()
        val row = saved.getJSONObject("login").getJSONArray("uris").getJSONObject(0)
        val itemKey = BitwardenEntryCodec.itemKey(saved, key)
        try {
            assertEquals("EAaArVRs5qV39C9S3zO0z9ynVoWeZkuNfeMpsVDQnOk=",
                BitwardenCrypto.decryptString(row.getString("uriChecksum"), itemKey))
            fun fillUris() = BitwardenVaultRepository.decodeItems(sync(saved).toString(), key).single().uris
            assertEquals(login.uris, fillUris())
            for (mode in listOf(3, 4, 5, 7)) {
                row.put("match", mode)
                assertTrue(fillUris().isEmpty())
            }
            row.put("match", 5)
            assertTrue(fillUris().isEmpty())
            row.put("match", 0)
            row.put("uriChecksum", BitwardenCrypto.encryptString("invalid", itemKey))
            assertTrue(BitwardenVaultRepository.decodeItems(sync(saved).toString(), key).isEmpty())
            assertTrue(entry(saved).unavailableReason.isNotEmpty())
            row.remove("uriChecksum")
            assertTrue(fillUris().isEmpty())
        } finally { itemKey.clear() }
        val legacy = BitwardenEntryCodec.encode(login, null, key).saved()
        val section = legacy.getJSONObject("login")
        val oldUri = section.getJSONArray("uris").getJSONObject(0).get("uri")
        section.remove("uris")
        section.put("uri", oldUri)
        val decoded = entry(legacy)
        assertEquals(login.uris, decoded.uris)
        val edited = save(decoded.copy(title = "Updated"), legacy).body!!.getJSONObject("login")
        assertFalse(edited.has("uri"))
        assertNotNull(edited.getJSONArray("uris").getJSONObject(0).opt("uriChecksum"))
    }

    @Test fun editingKeyedLoginDoesNotAuthorizeAnUncheckedAddress() {
        val extra = "https://extra.example.org"
        fun fill(item: JSONObject) = BitwardenVaultRepository.decodeItems(sync(item).toString(), key).single().uris
        for (singular in listOf(false, true)) {
            val saved = save(login).body!!.saved()
            val section = saved.getJSONObject("login")
            val row = section.getJSONArray("uris").getJSONObject(0)
            row.remove("uriChecksum")
            if (singular) {
                section.remove("uris")
                section.put("uri", row.getString("uri"))
            }
            val before = entry(saved)
            assertEquals(login.uris, before.uris)
            val renamed = save(before.copy(title = "Renamed"), saved).body!!
            assertTrue(renamed.getJSONObject("login").getJSONArray("uris").getJSONObject(0).isNull("uriChecksum"))
            assertTrue(fill(renamed).isEmpty())
            val replaced = before.copy(uris = listOf(extra))
            assertTrue(replaced.hasUriConflict)
            reject { save(replaced.copy(uriRules = emptyMap()), saved) }
            for (addresses in listOf(before.uris + extra, listOf(extra) + before.uris)) {
                val draft = before.copy(uris = addresses)
                assertFalse(draft.hasUriConflict)
                val appended = save(draft, saved).body!!
                assertEquals(addresses, entry(appended).uris)
                assertEquals(listOf(extra), fill(appended))
            }
        }
    }

    @Test fun replacingARuledAddressRequiresSeparateRemovalAndAddition() {
        val extra = "https://extra.example.org"
        val saved = save(login).body!!.saved()
        val row = saved.getJSONObject("login").getJSONArray("uris").getJSONObject(0)
        val ordinary = entry(saved).copy(uris = listOf(extra))
        assertFalse(ordinary.hasUriConflict)
        assertEquals(listOf(extra), entry(save(ordinary, saved).body!!).uris)
        for (mode in listOf(0, 1, 2, 3, 4, 5, 7)) {
            row.put("match", mode)
            val before = entry(saved)
            val replaced = before.copy(uris = listOf(extra))
            assertTrue(replaced.hasUriConflict)
            reject { save(replaced, saved) }
            val added = before.copy(uris = before.uris + extra)
            assertFalse(added.hasUriConflict)
            val rows = save(added, saved).body!!.getJSONObject("login").getJSONArray("uris")
            assertEquals(mode, rows.getJSONObject(0).getInt("match"))
            assertTrue(rows.getJSONObject(1).isNull("match"))
            assertFalse(rows.getJSONObject(1).isNull("uriChecksum"))
            val removed = before.copy(uris = emptyList())
            assertFalse(removed.hasUriConflict)
            assertTrue(entry(save(removed, saved).body!!).uris.isEmpty())
        }
    }

    @Test fun existingPasswordHistoryPlacesLatestFirstAndLimitsToFive() {
        val original = BitwardenEntryCodec.encode(login, null, key).saved()
        val old = JSONArray()
        repeat(5) { index -> old.put(JSONObject().put("password", "older-$index").put("lastUsedDate", revision)) }
        original.put("passwordHistory", old)
        val before = entry(original)
        val updated = save(before.copy(values = before.values + ("password" to "new")), original).body!!
        val history = updated.getJSONArray("passwordHistory")
        assertEquals(5, history.length())
        assertEquals(login.values["password"], BitwardenCrypto.decryptString(history.getJSONObject(0).getString("password"), key))
        assertEquals("older-0", history.getJSONObject(1).getString("password"))
        assertEquals("older-3", history.getJSONObject(4).getString("password"))
        assertEquals(old.toString(), original.getJSONArray("passwordHistory").toString())
    }

    @Test fun httpRequestNeverSendsPlaintextAndRequiresVerifiedReadBack() {
        val change = save(login)
        val body = requireNotNull(change.body)
        val request = BitwardenVaultRepository.writeRequest("https://vault.test/api" + change.path, "test", change.method, body.toString())
        assertEquals("POST", request.method)
        val bytes = Buffer()
        val payload = requireNotNull(request.body)
        assertTrue(payload.isOneShot())
        payload.writeTo(bytes)
        val text = bytes.readUtf8()
        for (plain in login.values.values + login.title + login.uris) assertFalse(text.contains(plain))
        val saved = body.saved()
        for (raw in listOf("", "\n", "null", "{}")) {
            val receipt = BitwardenVaultRepository.parseVaultResponse(raw)
            VaultWrite.validateSync(VaultMutation.Save, login, change, receipt, sync(saved), key)
        }
        reject { VaultWrite.validateSync(VaultMutation.Save, login, change, JSONObject(), sync(), key) }
        reject { VaultWrite.validateSync(VaultMutation.Save, login, change, saved, sync(save(login).body!!.saved()), key) }
        reject { VaultWrite.validateSync(VaultMutation.Save, login, change, saved, sync(saved.copy().put("id", folder)), key) }
        reject { VaultWrite.validateSync(VaultMutation.Save, login, change, saved, sync(saved.copy().put("favorite", true)), key) }
        reject { VaultWrite.validateSync(VaultMutation.Save, login, change, JSONObject(), sync(saved, saved.copy()), key) }
        reject { BitwardenVaultRepository.parseVaultResponse("<html>Unexpected response</html>") }
    }

    @Test fun loginWithNestedUserDecryptionOptionsIsUnderstood() {
        val camel = JSONObject().put("userDecryptionOptions", JSONObject().put("masterPasswordUnlock",
            JSONObject().put("masterKeyEncryptedUserKey", "wrapped")))
        val pascal = JSONObject().put("UserDecryptionOptions", JSONObject().put("MasterPasswordUnlock",
            JSONObject().put("MasterKeyEncryptedUserKey", "wrapped")))
        for (token in listOf(camel, pascal, JSONObject().put("Key", "wrapped"), JSONObject().put("key", "wrapped"))) {
            assertEquals("wrapped", BitwardenVaultRepository.encryptedAccountKey(token))
        }
        assertEquals("", BitwardenVaultRepository.encryptedAccountKey(JSONObject()))
    }

    @Test fun passkeyWritesPreserveOtherFieldsAndRequireReadbackOfTheNewCounter() {
        val origin = "https://example.com"
        val challenge = "AQIDBAUGBwgJCgsMDQ4PEA"
        val source = save(login).body!!.saved()
        val original = source.getJSONObject("login").put("unknownField", "preserve")
        val initialPassword = original.getString("password")
        val firstUri = original.getJSONArray("uris").getJSONObject(0)
        val initialChecksum = firstUri.getString("uriChecksum")
        fun mutate(current: JSONObject, change: (JSONObject, BitwardenCrypto.Key) -> Unit): VaultChange =
            VaultWrite.prepare(VaultMutation.Save, entry(current), current, key, account, keyId, change)
        fun verified(current: JSONObject, change: VaultChange): JSONObject {
            val next = change.body!!.saved()
            VaultWrite.validateSync(VaultMutation.Save, entry(current), change, next, sync(next), key)
            val section = next.getJSONObject("login")
            assertEquals(initialPassword, section.getString("password"))
            assertEquals(initialChecksum, section.getJSONArray("uris").getJSONObject(0).getString("uriChecksum"))
            assertEquals("preserve", section.getString("unknownField"))
            return next
        }
        fun add(current: JSONObject, handle: String): JSONObject {
            val options = BitwardenPasskeys.parseCreate(
                """{"rp":{"id":"example.com"},"user":{"id":"$handle","name":"test"},
                    "challenge":"$challenge","pubKeyCredParams":[{"alg":-7,"type":"public-key"}],
                    "authenticatorSelection":{"residentKey":"required"}}""",
            )
            return verified(current, mutate(current) { cipher, userKey ->
                BitwardenPasskeys.create(options, origin, null, true, cipher, userKey)
            })
        }
        val first = add(source, "AQ")
        val both = add(first, "Ag")
        assertEquals(0, BitwardenPasskeys.metadata(source, key).size)
        assertEquals(1, BitwardenPasskeys.metadata(first, key).size)
        val (one, two) = BitwardenPasskeys.metadata(both, key)
        val itemKey = BitwardenEntryCodec.itemKey(both, key)
        try {
            both.getJSONObject("login").getJSONArray("fido2Credentials").getJSONObject(1)
                .put("counter", BitwardenCrypto.encryptString("8", itemKey))
        } finally {
            if (itemKey !== key) itemKey.clear()
        }
        val options = BitwardenPasskeys.parseGet("""{"rpId":"example.com","challenge":"$challenge"}""")
        val signed = mutate(both) { cipher, userKey ->
            BitwardenPasskeys.sign(options, origin, null, true, cipher, userKey, two.credentialId, persistCounter = true)
        }
        reject { VaultWrite.validateSync(VaultMutation.Save, entry(both), signed, both, sync(both), key) }
        val updated = verified(both, signed)
        val counters = BitwardenPasskeys.metadata(updated, key).map { it.counter }
        assertEquals(listOf(0L, 9L), counters)
        val remaining = verified(updated, mutate(updated) { cipher, userKey ->
            BitwardenPasskeys.remove(cipher, userKey, one.credentialId)
        })
        assertEquals(two.credentialId, BitwardenPasskeys.metadata(remaining, key).single().credentialId)
        reject { mutate(remaining) { cipher, userKey -> BitwardenPasskeys.remove(cipher, userKey, one.credentialId) } }
        val without = verified(remaining, mutate(remaining) { cipher, userKey ->
            BitwardenPasskeys.remove(cipher, userKey, two.credentialId)
        })
        assertTrue(BitwardenPasskeys.metadata(without, key).isEmpty())
        assertEquals(entry(source), entry(without))
    }
}

// SPDX-License-Identifier: GPL-3.0-only
//! Bitwarden v2 personal ciphers. Authentication and transport live in the host.

use bitwarden_crypto::{
    BitwardenLegacyKeyBytes, CoseKeyBytes, CoseSerializable, CoseSign1Bytes, Decryptable,
    EncString, EncodedSymmetricKey, KeyStore, KeyStoreContext, SignedObject, SignedPublicKey,
    SigningNamespace, SymmetricCryptoKey, generate_versioned_sealable,
    key_slots::{KeySlotIds, SymmetricKeySlotId},
    safe::{DataEnvelope, DataEnvelopeNamespace, SealableData, SealableVersionedData},
};
use bitwarden_encoding::B64;
use ciborium::Value as Cbor;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

const USER: SymmetricKeySlotId = SymmetricKeySlotId::User;
#[cfg(test)]
#[path = "v2_test.rs"]
mod tests;
const ITEM_TYPES: [&str; 8] = [
    "login", "secureNote", "card", "identity", "sshKey", "bankAccount", "driversLicense", "passport",
];

#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub enum V2Error {
    UserKey,
    Account,
    Unsupported,
    Restricted,
    Data,
    ItemKey,
    Envelope,
    Content,
}

pub type Result<T> = std::result::Result<T, V2Error>;

impl std::fmt::Display for V2Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "Bitwarden v2: {self:?}")
    }
}

impl std::error::Error for V2Error {}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct AccountKeys {
    #[serde(alias = "PublicKeyEncryptionKeyPair")]
    public_key_encryption_key_pair: EncryptionKeys,
    #[serde(alias = "SignatureKeyPair")]
    signature_key_pair: SignatureKeys,
    #[serde(alias = "SecurityState")]
    security_state: SignedState,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct EncryptionKeys {
    #[serde(alias = "WrappedPrivateKey")]
    wrapped_private_key: String,
    #[serde(alias = "SignedPublicKey")]
    signed_public_key: SignedPublicKey,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignatureKeys {
    #[serde(alias = "WrappedSigningKey")]
    wrapped_signing_key: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignedState {
    #[serde(alias = "SecurityState")]
    security_state: String,
    #[serde(alias = "SecurityVersion")]
    security_version: Option<u64>,
}

#[derive(Deserialize, Serialize)]
struct State {
    version: u64,
}

#[derive(Deserialize, Serialize)]
struct SealedCipher {
    format_version: u8,
    wrapped_cek: EncString,
    envelope: DataEnvelope,
    #[serde(flatten)]
    extra: serde_json::Map<String, Value>,
}

// The wire type is CipherBlobV1. Keep the CBOR map so edits can retain future fields.
#[derive(Deserialize, Serialize, PartialEq)]
#[serde(transparent)]
struct CipherBlobV1(Cbor);

impl std::fmt::Debug for CipherBlobV1 {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("CipherBlobV1(<redacted>)")
    }
}

impl SealableData for CipherBlobV1 {}
generate_versioned_sealable!(CipherBlob, DataEnvelopeNamespace::VaultItem, [CipherBlobV1 => "1"]);

pub struct V2Vault {
    store: KeyStore<KeySlotIds>,
    id: String,
}

impl V2Vault {
    /// Accepts the SDK's normal stored bytes, or the unpadded COSE key from an unlock operation.
    pub fn open(user_key: &[u8], account_keys: &Value) -> Result<Self> {
        let parsed = SymmetricCryptoKey::try_from(EncodedSymmetricKey::CoseKey(
            CoseKeyBytes::from(user_key),
        )).or_else(|_| SymmetricCryptoKey::try_from(&BitwardenLegacyKeyBytes::from(user_key)))
            .map_err(|_| V2Error::UserKey)?;
        Self::from_key(parsed, account_keys)
    }

    /// Follows the V2 branch of WrappedAccountCryptographicState::set_to_context.
    /// Only the authenticated user key needs to stay resident for personal ciphers.
    pub fn from_key(user_key: SymmetricCryptoKey, account_keys: &Value) -> Result<Self> {
        if !matches!(&user_key, SymmetricCryptoKey::XAes256GcmKey(_)) {
            return Err(V2Error::UserKey);
        }
        let id = user_key.key_id().ok_or(V2Error::UserKey)?.to_string();
        let account = AccountKeys::deserialize(account_keys).map_err(|_| V2Error::Account)?;
        let pair = account.public_key_encryption_key_pair;
        let wrapped_private = EncString::parse_strict(&pair.wrapped_private_key)
            .map_err(|_| V2Error::Account)?;
        let wrapped_signing = EncString::parse_strict(&account.signature_key_pair.wrapped_signing_key)
            .map_err(|_| V2Error::Account)?;
        let state_bytes = B64::try_from(account.security_state.security_state.as_str())
            .map_err(|_| V2Error::Account)?;
        let state = SignedObject::from_cose(&CoseSign1Bytes::from(&state_bytes))
            .map_err(|_| V2Error::Account)?;
        let store = KeyStore::<KeySlotIds>::default();
        let verified = {
            let mut ctx = store.context_mut();
            let user = ctx.add_local_symmetric_key(user_key);
            let private = ctx.unwrap_private_key(user, &wrapped_private).map_err(|_| V2Error::Account)?;
            let signing = ctx.unwrap_signing_key(user, &wrapped_signing).map_err(|_| V2Error::Account)?;
            let verifier = ctx.get_verifying_key(signing).map_err(|_| V2Error::Account)?;
            let claimed = pair.signed_public_key.verify_and_unwrap(&verifier)
                .map_err(|_| V2Error::Account)?;
            let derived = ctx.get_public_key(private).map_err(|_| V2Error::Account)?;
            if claimed.to_encoded().map_err(|_| V2Error::Account)?
                != derived.to_encoded().map_err(|_| V2Error::Account)? {
                return Err(V2Error::Account);
            }
            let verified: State = state.verify_and_unwrap(&verifier, &SigningNamespace::SecurityState)
                .map_err(|_| V2Error::Account)?;
            if account.security_state.security_version.is_some_and(|n| n != verified.version) {
                return Err(V2Error::Account);
            }
            if verified.version != 2 {
                return Err(V2Error::Unsupported);
            }
            ctx.persist_symmetric_key(user, USER).map_err(|_| V2Error::UserKey)?;
            verified
        };
        store.set_security_state_version(verified.version);
        Ok(Self { store, id })
    }

    pub fn user_key_id(&self) -> String {
        self.id.clone()
    }

    pub fn decrypt_folder(&self, name: &str) -> Result<String> {
        EncString::parse_strict(name).map_err(|_| V2Error::Data)?
            .decrypt(&mut self.store.context(), USER).map_err(|_| V2Error::Data)
    }

    /// Contents include secrets. Do not log, cache, or serialize this value to storage.
    pub fn decrypt_cipher(&self, cipher: &Value) -> Result<Value> {
        let opened = open_item(&mut self.store.context(), cipher)?;
        Ok(opened.content)
    }

    /// Returns only the encrypted key and opaque data fields of the server request.
    /// Apply the result to the original server object, retaining attachments and revision.
    pub fn seal_cipher(&self, original: Option<&Value>, content: &Value) -> Result<Value> {
        let mut ctx = self.store.context();
        let (slot, key, extra, document) = if let Some(cipher) = original {
            if !cipher["archivedDate"].is_null() || !cipher["deletedDate"].is_null()
                || cipher["deleted"].as_bool().unwrap_or(false) || cipher["edit"] == false {
                return Err(V2Error::Restricted);
            }
            let opened = open_item(&mut ctx, cipher)?;
            // A keyless historical blob may have attachments under USER. Never rewrite it here.
            let key = opened.key.ok_or(V2Error::Restricted)?;
            let document = overlay(opened.document, &opened.content, content, "")?;
            let merged = project(&document)?;
            validate_content(&merged, cipher["type"].as_u64(), true)?;
            (opened.slot, key, opened.extra, document)
        } else {
            validate_content(content, None, true)?;
            let slot = ctx.generate_symmetric_key();
            let key = ctx.wrap_symmetric_key(USER, slot).map_err(|_| V2Error::ItemKey)?.to_string();
            (slot, key, serde_json::Map::new(), to_cbor(content)?)
        };
        let blob = CipherBlob::from(CipherBlobV1(document));
        let (envelope, wrapped_cek) = DataEnvelope::seal_with_wrapping_key(blob, &slot, &mut ctx)
            .map_err(|_| V2Error::Envelope)?;
        let data = serde_json::to_string(&SealedCipher { format_version: 1, wrapped_cek, envelope, extra })
            .map_err(|_| V2Error::Data)?;
        Ok(json!({ "key": key, "data": data }))
    }
}

struct Opened {
    slot: SymmetricKeySlotId,
    key: Option<String>,
    extra: serde_json::Map<String, Value>,
    document: Cbor,
    content: Value,
}

fn open_item(ctx: &mut KeyStoreContext<'_, KeySlotIds>, cipher: &Value) -> Result<Opened> {
    if !cipher["organizationId"].is_null() || !cipher["partialData"].is_null() || cipher["partial"] == true
        || cipher["viewPassword"] == false || !(cipher["reprompt"].is_null() || cipher["reprompt"] == 0) {
        return Err(V2Error::Restricted);
    }
    let kind = cipher["type"].as_u64().ok_or(V2Error::Data)?;
    let data = cipher["data"].as_str().ok_or(V2Error::Data)?;
    let sealed: SealedCipher = serde_json::from_str(data).map_err(|_| V2Error::Data)?;
    if sealed.format_version != 1 {
        return Err(V2Error::Unsupported);
    }
    // Mirrors SDK Cipher::decrypt_cipher_key. An invalid supplied key never falls back to USER.
    let (slot, key) = match &cipher["key"] {
        Value::Null => (USER, None),
        Value::String(s) => {
            let wrapped = EncString::parse_strict(s).map_err(|_| V2Error::ItemKey)?;
            let slot = ctx.unwrap_symmetric_key(USER, &wrapped).map_err(|_| V2Error::ItemKey)?;
            (slot, Some(s.clone()))
        }
        _ => return Err(V2Error::ItemKey),
    };
    let CipherBlob::CipherBlobV1(CipherBlobV1(document)) = sealed.envelope
        .unseal_with_wrapping_key(&slot, &sealed.wrapped_cek, ctx).map_err(|_| V2Error::Envelope)?;
    let content = project(&document)?;
    validate_content(&content, Some(kind), false)?;
    Ok(Opened { slot, key, extra: sealed.extra, document, content })
}

// Expose JSON-compatible values only. Non-text keys and opaque values stay in the
// authenticated document, even if the caller round-trips the entire projection.
fn project(raw: &Cbor) -> Result<Value> {
    match raw {
        Cbor::Map(entries) => {
            let mut out = serde_json::Map::new();
            for (key, value) in entries {
                if let Cbor::Text(name) = key {
                    if out.insert(name.clone(), project(value)?).is_some() {
                        return Err(V2Error::Content);
                    }
                }
            }
            Ok(Value::Object(out))
        }
        Cbor::Array(items) => items.iter().map(project).collect::<Result<Vec<_>>>().map(Value::Array),
        Cbor::Text(s) => Ok(Value::String(s.clone())),
        Cbor::Bool(v) => Ok(Value::Bool(*v)),
        Cbor::Integer(_) | Cbor::Float(_) => Ok(serde_json::to_value(raw).unwrap_or(Value::Null)),
        _ => Ok(Value::Null),
    }
}

fn to_cbor(value: &Value) -> Result<Cbor> {
    Cbor::deserialize(value).map_err(|_| V2Error::Content)
}

fn overlay(raw: Cbor, before: &Value, patch: &Value, path: &str) -> Result<Cbor> {
    if patch == before {
        return Ok(raw);
    }
    match (raw, patch) {
        (Cbor::Map(mut fields), Value::Object(changes)) => {
            for (name, value) in changes {
                let entry = fields.iter_mut().find(|(key, _)| {
                    matches!(key, Cbor::Text(k) if k == name)
                });
                if let Some((_, existing)) = entry {
                    let current = std::mem::replace(existing, Cbor::Null);
                    *existing = overlay(current, &before[name], value, name)?;
                } else {
                    fields.push((Cbor::Text(name.clone()), to_cbor(value)?));
                }
            }
            Ok(Cbor::Map(fields))
        }
        (Cbor::Array(rows), Value::Array(items)) => {
            let prior = before.as_array().ok_or(V2Error::Content)?;
            let id = match path {
                "fido2Credentials" => "credentialId",
                "uris" => "uri",
                "fields" => "name",
                "passwordHistory" => "lastUsedDate",
                _ => return Err(V2Error::Unsupported),
            };
            // Matching by stable identifiers prevents a removed row's private fields
            // from following a different passkey or login URI into the same position.
            let mut indices = std::collections::HashMap::<Option<&str>, std::collections::VecDeque<usize>>::new();
            for (i, item) in prior.iter().enumerate() {
                indices.entry(item[id].as_str()).or_default().push_back(i);
            }
            let matches: Vec<_> = items.iter().map(|item| {
                indices.get_mut(&item[id].as_str()).and_then(|list| list.pop_front())
            }).collect();
            let mut rows: Vec<_> = rows.into_iter().map(Some).collect();
            let mut next = Vec::with_capacity(items.len());
            for (item, index) in items.iter().zip(matches) {
                next.push(if let Some(index) = index {
                    let row = rows[index].take().ok_or(V2Error::Content)?;
                    overlay(row, &prior[index], item, "")?
                } else {
                    to_cbor(item)?
                });
            }
            // Never carry per-site rules or unknown metadata to a different address.
            if matches!(path, "uris" | "fields") {
                for unused in rows.into_iter().flatten() {
                    let Cbor::Map(fields) = unused else { return Err(V2Error::Content); };
                    for (k, _) in fields {
                        let Cbor::Text(name) = k else { return Err(V2Error::Unsupported); };
                        let known = if path == "uris" {
                            matches!(name.as_str(), "uri" | "match")
                        } else {
                            matches!(name.as_str(), "name" | "value" | "linkedId" | "type")
                        };
                        if !known { return Err(V2Error::Unsupported); }
                    }
                }
            }
            Ok(Cbor::Array(next))
        }
        (Cbor::Null | Cbor::Text(_) | Cbor::Bool(_) | Cbor::Integer(_) | Cbor::Float(_), _) => {
            to_cbor(patch)
        }
        _ => Err(V2Error::Content),
    }
}

fn strings(row: &Value, optional: &[&str], required: &[&str]) -> bool {
    row.is_object()
        && optional.iter().all(|k| row[*k].is_null() || row[*k].is_string())
        && required.iter().all(|k| row[*k].is_string())
}

fn array<'a>(row: &'a Value, key: &str) -> Result<&'a [Value]> {
    match row.get(key) {
        None => Ok(&[]),
        Some(Value::Array(items)) => Ok(items),
        _ => Err(V2Error::Content),
    }
}

fn timestamp(value: &Value) -> bool {
    value.as_str().is_some_and(|s| chrono::DateTime::parse_from_rfc3339(s).is_ok())
}

fn validate_login(data: &Value) -> Result<()> {
    if !strings(data, &["username", "password", "passwordRevisionDate", "totp"], &[])
        || !(data["passwordRevisionDate"].is_null() || timestamp(&data["passwordRevisionDate"]))
        || !(data["autofillOnPageLoad"].is_null() || data["autofillOnPageLoad"].is_boolean())
        || data.get("httpAuthenticationEnabled").is_some_and(|v| !v.is_boolean())
    {
        return Err(V2Error::Content);
    }
    for item in array(data, "uris")? {
        if !strings(item, &["uri"], &[])
            || !(item["match"].is_null() || matches!(item["match"].as_u64(), Some(0..=5)))
        {
            return Err(V2Error::Content);
        }
    }
    let mut ids = std::collections::HashSet::new();
    for item in array(data, "fido2Credentials")? {
        if !strings(
            item,
            &["userHandle", "userName", "rpName", "userDisplayName"],
            &["credentialId", "keyType", "keyAlgorithm", "keyCurve", "keyValue", "rpId", "creationDate"],
        ) || !item["counter"].is_u64() || !item["discoverable"].is_boolean()
            || !timestamp(&item["creationDate"])
            || !ids.insert(item["credentialId"].as_str().ok_or(V2Error::Content)?)
        {
            return Err(V2Error::Content);
        }
    }
    Ok(())
}

fn validate_content(content: &Value, expected: Option<u64>, writing: bool) -> Result<()> {
    if !strings(content, &["notes"], &["name"])
        || (writing && content["name"].as_str().is_none_or(|s| s.trim().is_empty()))
    {
        return Err(V2Error::Content);
    }
    let data = &content["typeData"];
    let kind = data["type"].as_str().ok_or(V2Error::Content)?;
    let index = ITEM_TYPES.iter().position(|t| *t == kind).ok_or(V2Error::Unsupported)?;
    if expected.is_some_and(|value| value != (index + 1) as u64) {
        return Err(V2Error::Content);
    }
    let valid = match kind {
        "login" => return validate_arrays(content).and_then(|_| validate_login(data)),
        "secureNote" => matches!(data["secureNoteType"].as_u64(), Some(0..=255)),
        "sshKey" => strings(data, &[], &["privateKey", "publicKey", "fingerprint"]),
        "card" => strings(data, &["cardholderName", "expMonth", "expYear", "code", "brand", "number"], &[]),
        "identity" => strings(data, &[
            "title", "firstName", "middleName", "lastName", "address1", "address2", "address3",
            "city", "state", "postalCode", "country", "company", "email", "phone", "ssn",
            "username", "passportNumber", "licenseNumber",
        ], &[]),
        "bankAccount" => strings(data, &[
            "bankName", "nameOnAccount", "accountType", "accountNumber", "routingNumber",
            "branchNumber", "pin", "swiftCode", "iban", "bankContactPhone",
        ], &[]),
        "driversLicense" => strings(data, &[
            "firstName", "middleName", "lastName", "dateOfBirth", "licenseNumber", "issuingCountry",
            "issuingState", "issueDate", "expirationDate", "issuingAuthority", "licenseClass",
        ], &[]),
        "passport" => strings(data, &[
            "surname", "givenName", "dateOfBirth", "sex", "birthPlace", "nationality",
            "issuingCountry", "passportNumber", "passportType", "nationalIdentificationNumber",
            "issuingAuthority", "issueDate", "expirationDate",
        ], &[]),
        _ => false,
    };
    if !valid {
        return Err(V2Error::Content);
    }
    validate_arrays(content)
}

fn validate_arrays(content: &Value) -> Result<()> {
    for field in array(content, "fields")? {
        if !strings(field, &["name", "value"], &[])
            || !matches!(field["type"].as_u64(), Some(0..=3))
            || !(field["linkedId"].is_null()
                || matches!(field["linkedId"].as_u64(), Some(100..=101 | 300..=305 | 400..=418)))
        {
            return Err(V2Error::Content);
        }
    }
    for entry in array(content, "passwordHistory")? {
        if !strings(entry, &[], &["password", "lastUsedDate"]) || !timestamp(&entry["lastUsedDate"]) {
            return Err(V2Error::Content);
        }
    }
    Ok(())
}

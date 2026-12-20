// SPDX-License-Identifier: GPL-3.0-only
use super::*;
use bitwarden_crypto::{
    PrimitiveEncryptable, PublicKeyEncryptionAlgorithm, SignatureAlgorithm, SymmetricKeyAlgorithm,
};

fn account() -> (SymmetricCryptoKey, Value) {
    let user = SymmetricCryptoKey::make(SymmetricKeyAlgorithm::XAes256Gcm);
    let store = KeyStore::<KeySlotIds>::default();
    let mut ctx = store.context_mut();
    let slot = ctx.add_local_symmetric_key(user.clone());
    let private = ctx.make_private_key(PublicKeyEncryptionAlgorithm::MlKem1024EcdhP384);
    let signing = ctx.make_signing_key(SignatureAlgorithm::default_algorithm());
    let signed = ctx.make_signed_public_key(private, signing).unwrap();
    let state = ctx.sign(signing, &State { version: 2 }, &SigningNamespace::SecurityState).unwrap();
    (user, json!({
        "publicKeyEncryptionKeyPair": {
            "wrappedPrivateKey": ctx.wrap_private_key(slot, private).unwrap(),
            "signedPublicKey": signed,
        },
        "signatureKeyPair": {"wrappedSigningKey": ctx.wrap_signing_key(slot, signing).unwrap()},
        "securityState": {
            "securityState": B64::from(state.to_cose().as_ref()).to_string(),
            "securityVersion": 2,
        }
    }))
}

#[test]
fn checks_identity_and_folder() {
    let (user, keys) = account();
    let vault = V2Vault::open(user.to_encoded().as_ref(), &keys).unwrap();
    assert_eq!(vault.user_key_id(), user.key_id().unwrap().to_string());
    let label: EncString = "工作".to_string().encrypt(&mut vault.store.context(), USER).unwrap();
    assert_eq!(vault.decrypt_folder(&label.to_string()).unwrap(), "工作");
    let (other, other_keys) = account();
    assert!(matches!(V2Vault::from_key(other, &keys), Err(V2Error::Account)));
    let mut invalid = keys.clone();
    invalid["securityState"] = other_keys["securityState"].clone();
    assert!(matches!(V2Vault::from_key(user.clone(), &invalid), Err(V2Error::Account)));
    invalid = keys.clone();
    invalid["publicKeyEncryptionKeyPair"]["signedPublicKey"] =
        other_keys["publicKeyEncryptionKeyPair"]["signedPublicKey"].clone();
    assert!(matches!(V2Vault::from_key(user.clone(), &invalid), Err(V2Error::Account)));
    invalid = keys.clone();
    invalid["securityState"]["securityVersion"] = json!(1);
    assert!(matches!(V2Vault::from_key(user, &invalid), Err(V2Error::Account)));
    assert!(matches!(V2Vault::open(&[0; 64], &keys), Err(V2Error::UserKey)));
}

#[test]
fn sealed_upload_and_partial_edits() {
    let (user, keys) = account();
    let vault = V2Vault::from_key(user, &keys).unwrap();
    let login = json!({
        "name": "Vault example",
        "typeData": {
            "type": "login", "username": "example", "password": "placeholder",
            "uris": [{"uri":"https://example.org","match":0,"futureUriFlag":true}],
            "futureField": {"nested": false}
        },
        "fields": [{"name":"custom","value":"sample","type":0}],
        "future": ["retained"]
    });
    let mut cipher = vault.seal_cipher(None, &login).unwrap();
    assert_eq!(cipher.as_object().unwrap().len(), 2);
    assert!(!cipher.to_string().contains("placeholder"));
    cipher["type"] = json!(1);
    let mut wrapped: Value = serde_json::from_str(cipher["data"].as_str().unwrap()).unwrap();
    wrapped["opaqueFutureKey"] = json!({"feature":"retained"});
    cipher["data"] = Value::String(wrapped.to_string());
    assert_eq!(vault.decrypt_cipher(&cipher).unwrap(), login);
    let patch = json!({"typeData":{"password":"replaced","uris":[{"uri":"https://example.org","match":2}]}});
    let mut edited = vault.seal_cipher(Some(&cipher), &patch).unwrap();
    assert_eq!(edited["key"], cipher["key"]);
    let second: Value = serde_json::from_str(edited["data"].as_str().unwrap()).unwrap();
    assert_ne!(wrapped["wrapped_cek"], second["wrapped_cek"]);
    assert_ne!(wrapped["envelope"], second["envelope"]);
    assert_eq!(wrapped["opaqueFutureKey"], second["opaqueFutureKey"]);
    edited["type"] = json!(1);
    let mut expected = login;
    expected["typeData"]["password"] = json!("replaced");
    expected["typeData"]["uris"][0]["match"] = json!(2);
    assert_eq!(vault.decrypt_cipher(&edited).unwrap(), expected);
    assert_eq!(vault.seal_cipher(Some(&cipher), &json!({"typeData":{"type":"card"}})), Err(V2Error::Content));
    assert_eq!(vault.seal_cipher(Some(&cipher), &json!({"fields":null})), Err(V2Error::Content));

    for (field, value) in [
        ("partialData", json!("{}")), ("organizationId", json!("org")),
        ("reprompt", json!(1)), ("viewPassword", json!(false)), ("partial", json!(true)),
    ] {
        let mut denied = cipher.clone();
        denied[field] = value;
        assert_eq!(vault.decrypt_cipher(&denied), Err(V2Error::Restricted));
    }
    for (field, value) in [
        ("archivedDate", json!("2026-01-01T00:00:00Z")), ("deletedDate", json!("2026-01-01T00:00:00Z")),
        ("edit", json!(false)),
    ] {
        let mut denied = cipher.clone();
        denied[field] = value;
        assert!(vault.decrypt_cipher(&denied).is_ok());
        assert_eq!(vault.seal_cipher(Some(&denied), &patch), Err(V2Error::Restricted));
    }
    let mut invalid = cipher.clone();
    invalid["type"] = json!(2);
    assert_eq!(vault.decrypt_cipher(&invalid), Err(V2Error::Content));
    invalid = cipher.clone();
    invalid["key"] = vault.seal_cipher(None, &expected).unwrap()["key"].clone();
    assert!(vault.decrypt_cipher(&invalid).is_err());
    wrapped["format_version"] = json!(99);
    cipher["data"] = Value::String(wrapped.to_string());
    assert_eq!(vault.decrypt_cipher(&cipher), Err(V2Error::Unsupported));
}

#[test]
fn preserves_typed_cbor_and_matches_passkeys_by_id() {
    let mut raw = to_cbor(&json!({"typeData":{"fido2Credentials":[
        {"credentialId":"a","future":"one","counter":3},
        {"credentialId":"b","future":"two","counter":9}
    ]}})).unwrap();
    let Cbor::Map(ref mut rows) = raw else { panic!("map expected") };
    rows.push((Cbor::Text("blob".into()), Cbor::Bytes(vec![1, 2, 3])));
    rows.push((Cbor::Integer(1.into()), Cbor::Bool(true)));
    let before = project(&raw).unwrap();
    let patch = json!({"blob":null,"typeData":{"fido2Credentials":[{"credentialId":"b","counter":10}]}});
    let result = overlay(raw, &before, &patch, "").unwrap();
    let after = project(&result).unwrap();
    assert_eq!(after["typeData"]["fido2Credentials"], json!([{"credentialId":"b","counter":10,"future":"two"}]));
    let Cbor::Map(rows) = result else { panic!("map expected") };
    assert_eq!(rows[1].1, Cbor::Bytes(vec![1, 2, 3]));
    assert_eq!(rows[2], (Cbor::Integer(1.into()), Cbor::Bool(true)));
}

#[test]
fn empty_arrays_and_null_scalars_have_different_meanings() {
    let (user, keys) = account();
    let vault = V2Vault::from_key(user, &keys).unwrap();
    let login = json!({
        "name":"sample","notes":"retained",
        "fields":[{"name":"old", "type":0, "value":"source", "futureKey":17}],
        "typeData":{
            "type":"login","username":"previous","password":"retained",
            "passwordRevisionDate":"2025-07-01T00:00:00.1234567Z",
            "uris":[{"uri":"https://old.example","match":3,"futureProperty":true}],
            "fido2Credentials":[],"autofillOnPageLoad":null
        },
        "passwordHistory":[{"password":"previous", "lastUsedDate":"2025-06-30T23:59:00+01:00"}]
    });
    let mut cipher = vault.seal_cipher(None, &login).unwrap();
    cipher["type"] = json!(1);
    let patch = json!({
        "fields":[{"name":"old","value":null}],
        "typeData":{"username":null,"passwordRevisionDate":null,"uris":[{"uri":"https://old.example"}]},
        "passwordHistory":[]
    });
    let mut edited = vault.seal_cipher(Some(&cipher), &patch).unwrap();
    edited["type"] = json!(1);
    let result = vault.decrypt_cipher(&edited).unwrap();
    assert_eq!(result["notes"], "retained");
    assert_eq!(result["typeData"]["password"], "retained");
    assert!(result["typeData"]["username"].is_null());
    assert!(result["typeData"]["passwordRevisionDate"].is_null());
    assert_eq!(result["typeData"]["uris"][0]["futureProperty"], true);
    assert_eq!(result["typeData"]["uris"][0]["match"], 3);
    let replace_uri = json!({"typeData":{"uris":[{"uri":"https://new.example"}]}});
    let replace_field = json!({"fields":[{"name":"different","value":null,"type":0}]});
    assert!(matches!(vault.seal_cipher(Some(&cipher), &replace_uri), Err(V2Error::Unsupported)));
    assert!(matches!(vault.seal_cipher(Some(&cipher), &replace_field), Err(V2Error::Unsupported)));
    let mut standard = login.clone();
    standard["typeData"]["uris"][0].as_object_mut().unwrap().remove("futureProperty");
    let mut known = vault.seal_cipher(None, &standard).unwrap();
    known["type"] = json!(1);
    let mut updated = vault.seal_cipher(Some(&known), &replace_uri).unwrap();
    updated["type"] = json!(1);
    let changed = vault.decrypt_cipher(&updated).unwrap();
    assert_eq!(changed["typeData"]["uris"], replace_uri["typeData"]["uris"]);
    assert_eq!(result["fields"][0]["futureKey"], 17);
    assert!(result["fields"][0]["value"].is_null());
    assert_eq!(result["passwordHistory"], json!([]));
    for patch in [
        json!({"fields":null}),json!({"typeData":{"uris":null}}),
        json!({"typeData":{"httpAuthenticationEnabled":null}}),
        json!({"typeData":{"fido2Credentials":null}}),
        json!({"typeData":{"passwordRevisionDate":"yesterday"}}),
        json!({"passwordHistory":[{"password":"x","lastUsedDate":"2026-02-30T00:00:00Z"}]}),
        json!({"typeData":{"uris":[{"uri":"https://old.example","match":7}]}}),
        json!({"name":"  "}), json!({"typeData":null})
    ] {
        assert_eq!(vault.seal_cipher(Some(&cipher), &patch), Err(V2Error::Content));
    }
}

#[test]
fn adding_mutating_and_removing_one_passkey_preserves_the_other() {
    let (user, keys) = account();
    let vault = V2Vault::from_key(user, &keys).unwrap();
    let make = |id: &str, count: u64| json!({
        "credentialId":id, "keyType":"public-key", "keyAlgorithm":"ECDSA", "keyCurve":"P-256",
        "keyValue":format!("synthetic-{id}"), "rpId":"example.org", "userHandle":null,
        "counter":count,"discoverable":true,"creationDate":"2026-11-22T13:03:17Z",
        "extra":format!("bound-to-{id}")
    });
    let mut wire = vault.seal_cipher(None, &json!({
        "name":"pair","typeData":{"type":"login","password":"kept",
            "fido2Credentials":[make("a", 1),make("b", 3)]}
    })).unwrap();
    wire["type"] = json!(1);
    let mut updated = vault.seal_cipher(Some(&wire), &json!({"typeData":{"fido2Credentials":[
        {"credentialId":"b","counter":4}
    ]}})).unwrap();
    updated["type"] = json!(1);
    let result = vault.decrypt_cipher(&updated).unwrap();
    assert_eq!(result["typeData"]["password"], "kept");
    assert_eq!(result["typeData"]["fido2Credentials"], json!([make("b",4)]));
    for entries in [
        json!([{"credentialId":"b","creationDate":""}]),
        json!([{"credentialId":"b","counter":-1}]),
        json!([{"credentialId":"b","discoverable":"true"}]),
        json!([make("a", 1), make("a", 2)]),
    ] {
        assert_eq!(vault.seal_cipher(Some(&wire), &json!({"typeData":{"fido2Credentials":entries}})),
            Err(V2Error::Content));
    }
}

fn sdk() -> std::path::PathBuf {
    std::env::var_os("BITWARDEN_SDK_DIR")
        .or_else(|| std::env::var_os("XIME_BITWARDEN_SDK_DIR"))
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../sdk-bw"))
}

#[test]
fn opens_all_official_v2_user_vectors_and_reseals_personal_items() {
    let mut counts = (0, 0, 0);
    for suffix in ["argon2id-blob", "pbkdf2-blob", "argon2id-tde", "pbkdf2-key-connector"] {
        let path = sdk().join(format!("test-vectors/users/v2-{suffix}.json"));
        let fixture: Value = serde_json::from_slice(&std::fs::read(path).unwrap()).unwrap();
        let state = &fixture["account"]["accountCryptographicState"]["V2"];
        let raw = &fixture["rawCryptographicState"];
        let user = B64::try_from(raw["userKey"].as_str().unwrap()).unwrap();
        let keys = json!({
            "publicKeyEncryptionKeyPair": {
                "wrappedPrivateKey": state["private_key"],
                "signedPublicKey": state["signed_public_key"]
            },
            "signatureKeyPair": {"wrappedSigningKey": state["signing_key"]},
            "securityState": {
                "securityState": state["security_state"],
                "securityVersion": fixture["account"]["securityVersion"]
            }
        });
        let vault = V2Vault::open(user.as_bytes(), &keys).unwrap();
        assert!(vault.user_key_id() == raw["userKeyId"]);
        counts.0 += 1;
        for folder in fixture["vault"]["folders"].as_array().unwrap() {
            let name = vault.decrypt_folder(folder["encrypted"]["name"].as_str().unwrap()).unwrap();
            assert!(name == folder["decrypted"]["name"]);
            counts.1 += 1;
        }
        for cipher in fixture["vault"]["ciphers"].as_array().unwrap() {
            assert!(cipher["blobEncrypted"] == true);
            let wire = &cipher["encrypted"];
            let plain = &cipher["decrypted"];
            let mut content = vault.decrypt_cipher(wire).unwrap();
            assert!(content["name"] == plain["name"]);
            check_historical_blob(&vault, wire, &content);
            assert!(content["notes"] == plain["notes"]);
            for field in ["username", "password", "totp", "autofillOnPageLoad"] {
                assert!(content["typeData"][field] == plain["login"][field]);
            }
            for (index, entry) in array(&content["typeData"], "uris").unwrap().iter().enumerate() {
                for field in ["uri", "match"] {
                    assert!(entry[field] == plain["login"]["uris"][index][field]);
                }
            }
            let mut upload = vault.seal_cipher(Some(wire), &json!({"name":"Renamed"})).unwrap();
            assert!(upload["key"] == wire["key"]);
            upload["type"] = wire["type"].clone();
            content["name"] = json!("Renamed");
            assert!(vault.decrypt_cipher(&upload).unwrap() == content);
            counts.2 += 1;
        }
    }
    assert_eq!(counts, (4, 2, 8));
}

// The public fixtures live in the pinned SDK. Only the test binary reads this source.
#[test]
fn reads_all_eight_official_v1_blob_vectors() {
    let source = std::fs::read_to_string(sdk().join("crates/bitwarden-vault/src/cipher/blob/v1.rs"))
        .expect("provide BITWARDEN_SDK_DIR pointing at the pinned official SDK");
    let fixture = |id: &str, suffix: &str| {
        let label = format!("const TEST_VECTOR_{id}_{suffix}: &str =");
        source.split_once(&label).unwrap().1.trim_start().split('"').nth(1).unwrap()
    };
    let (user, keys) = account();
    let vault = V2Vault::from_key(user, &keys).unwrap();
    for (index, label) in ["LOGIN", "SECURE_NOTE", "CARD", "IDENTITY", "SSH_KEY", "BANK_ACCOUNT",
        "DRIVERS_LICENSE", "PASSPORT"].iter().enumerate()
    {
        let mut ctx = vault.store.context();
        let cek = SymmetricCryptoKey::try_from(B64::try_from(fixture(label, "CEK")).unwrap()).unwrap();
        let slot = ctx.add_local_symmetric_key(cek);
        let envelope: DataEnvelope = fixture(label, "ENVELOPE").parse().unwrap();
        let CipherBlob::CipherBlobV1(CipherBlobV1(raw)) = envelope.unseal(slot, &mut ctx).unwrap();
        drop(ctx);
        let content = project(&raw).unwrap();
        validate_content(&content, Some(index as u64 + 1), true).unwrap();
        if index == 0 {
            let data = &content["typeData"];
            assert_eq!(data["fido2Credentials"][0]["counter"], 42);
            assert_eq!(data["fido2Credentials"][0]["discoverable"], true);
            assert_eq!(content["fields"][0]["linkedId"], 100);
        }
        let mut item = vault.seal_cipher(None, &content).unwrap();
        item["type"] = json!(index + 1);
        assert_eq!(vault.decrypt_cipher(&item).unwrap(), content);
    }
}

// The public fixtures all use item keys. Derive a separate keyless representation using
// the SDK only, preserving its authenticated envelope and never exposing CEK bytes.
fn check_historical_blob(vault: &V2Vault, wire: &Value, expected: &Value) {
    let mut historical = wire.clone();
    let mut sealed: SealedCipher = serde_json::from_str(wire["data"].as_str().unwrap()).unwrap();
    {
        let mut ctx = vault.store.context();
        let wrapped = EncString::parse_strict(wire["key"].as_str().unwrap()).unwrap();
        let item = ctx.unwrap_symmetric_key(USER, &wrapped).unwrap();
        let cek = ctx.unwrap_symmetric_key(item, &sealed.wrapped_cek).unwrap();
        sealed.wrapped_cek = ctx.wrap_symmetric_key(USER, cek).unwrap();
    }
    historical["key"] = Value::Null;
    historical["data"] = Value::String(serde_json::to_string(&sealed).unwrap());
    assert!(&vault.decrypt_cipher(&historical).unwrap() == expected);
    historical.as_object_mut().unwrap().remove("key");
    assert!(&vault.decrypt_cipher(&historical).unwrap() == expected);
    assert!(matches!(vault.seal_cipher(Some(&historical), &json!({"name":"test"})), Err(V2Error::Restricted)));
    for bad_key in [json!(""), json!(false), wire["key"].clone()] {
        let mut reject = historical.clone();
        reject["key"] = bad_key;
        assert!(vault.decrypt_cipher(&reject).is_err());
    }
    let mut removed_key = wire.clone();
    removed_key["key"] = Value::Null;
    assert!(vault.decrypt_cipher(&removed_key).is_err());
    for (field, flag) in [
        ("partialData", json!("masked")), ("reprompt", json!(1)),
        ("organizationId", json!("org")), ("viewPassword", json!(false)),
    ] {
        let mut reject = historical.clone();
        reject[field] = flag;
        assert!(matches!(vault.decrypt_cipher(&reject), Err(V2Error::Restricted)));
    }
    for data in [Value::Null, json!("{}"), json!("not a blob"), wire["data"].clone()] {
        let mut reject = historical.clone();
        reject["data"] = data;
        reject["name"] = json!("ignored");
        reject["login"] = json!({"username":"ignored"});
        assert!(vault.decrypt_cipher(&reject).is_err());
    }
}

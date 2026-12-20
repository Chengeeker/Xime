// SPDX-License-Identifier: GPL-3.0-only
mod v2;

use jni::{JNIEnv, objects::{JByteArray, JObject}, sys::jbyteArray};
use serde_json::{Value, json};
use std::{panic::catch_unwind, ptr};
use v2::{V2Vault, V2Error, Result};
use zeroize::Zeroizing;

const MAX_BYTES: usize = 32 * 1024 * 1024;

fn transfer(key: &[u8], request: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    let input: Value = serde_json::from_slice(request).map_err(|_| V2Error::Data)?;
    let vault = V2Vault::open(key, &input["accountKeys"])?;
    let id = vault.user_key_id();
    if input["keyId"].as_str().is_some_and(|s| !s.eq_ignore_ascii_case(&id)) {
        return Err(V2Error::UserKey);
    }
    let result = match input["operation"].as_str() {
        Some("read") => {
            // Keep indexes aligned. Unreadable or restricted entries remain unavailable.
            let ciphers: Vec<_> = input["ciphers"].as_array().ok_or(V2Error::Data)?
                .iter().map(|item| vault.decrypt_cipher(item).ok()).collect();
            let folders: Vec<_> = input["folders"].as_array().ok_or(V2Error::Data)?
                .iter().map(|f| vault.decrypt_folder(f["name"].as_str()?).ok()).collect();
            json!({ "keyId": id, "ciphers": ciphers, "folders": folders })
        }
        Some("write") => {
            let prior = input.get("original").filter(|item| !item.is_null());
            let mut sealed = vault.seal_cipher(prior, &input["patch"])?;
            sealed["keyId"] = id.into();
            sealed
        }
        _ => return Err(V2Error::Unsupported),
    };
    let bytes = Zeroizing::new(serde_json::to_vec(&result).map_err(|_| V2Error::Data)?);
    if bytes.len() > MAX_BYTES { return Err(V2Error::Data); }
    Ok(bytes)
}

fn invoke(env: &JNIEnv<'_>, raw: JByteArray<'_>, data: JByteArray<'_>) -> Option<jbyteArray> {
    if !(65..=1024).contains(&env.get_array_length(&raw).ok()?)
        || !(1..=MAX_BYTES).contains(&(env.get_array_length(&data).ok()? as usize)) {
        return None;
    }
    let key = Zeroizing::new(env.convert_byte_array(&raw).ok()?);
    let payload = Zeroizing::new(env.convert_byte_array(&data).ok()?);
    let result = transfer(&key, &payload).ok()?;
    Some(env.byte_array_from_slice(&result).ok()?.into_raw())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_kingzcheung_xime_password_BitwardenV2_exchange(
    env: JNIEnv<'_>, _receiver: JObject<'_>, key: JByteArray<'_>, payload: JByteArray<'_>
) -> jbyteArray {
    catch_unwind(|| invoke(&env, key, payload)).ok().flatten().unwrap_or(ptr::null_mut())
}

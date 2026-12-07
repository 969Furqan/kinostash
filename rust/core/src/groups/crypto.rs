//! Group keys and encryption, compatible with the Kotlin app: the same derivation, invite codes and
//! ciphertext format, so Kotlin and Rust devices can share a group.

use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Nonce};
use base64::engine::general_purpose::{URL_SAFE, URL_SAFE_NO_PAD};
use base64::Engine;
use sha2::{Digest, Sha256};

/// URL-safe base64 without padding (what the Kotlin app writes).
pub fn b64(b: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(b)
}

/// Decodes URL-safe base64, padded or not (Java's URL decoder accepts both).
pub fn unb64(s: &str) -> Option<Vec<u8>> {
    let t = s.trim();
    URL_SAFE_NO_PAD
        .decode(t.trim_end_matches('='))
        .ok()
        .or_else(|| URL_SAFE.decode(t).ok())
}

pub fn random(n: usize) -> Vec<u8> {
    let mut b = vec![0u8; n];
    let _ = getrandom::fill(&mut b);
    b
}

pub fn sha(s: &str) -> String {
    b64(&Sha256::digest(s.as_bytes()))
}

/// Group usernames: 3–32 of a–z, 0–9, dot, dash, underscore (case-insensitive).
pub fn normalize_handle(h: &str) -> Option<String> {
    let h = h.trim().to_lowercase();
    let ok = (3..=32).contains(&h.chars().count())
        && h.chars()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || matches!(c, '.' | '_' | '-'));
    ok.then_some(h)
}

/// (id, key, token) for a group username and password. Slow on purpose (PBKDF2, 120 000 rounds).
pub fn derive(handle: &str, password: &str) -> (String, String, String) {
    let id: String = sha(&format!("kinostash-group:{handle}")).chars().take(24).collect();
    let mut out = [0u8; 64];
    pbkdf2::pbkdf2_hmac::<Sha256>(
        password.as_bytes(),
        format!("kinostash:{handle}").as_bytes(),
        120_000,
        &mut out,
    );
    (id, b64(&out[..32]), b64(&out[32..]))
}

/// Relay token of groups made with an invite code (no username/password).
pub fn legacy_token(key: &str) -> String {
    sha(&format!("kinostash-auth:{key}"))
}

pub fn invite_code(id: &str, key: &str) -> String {
    let mut raw = unb64(id).unwrap_or_default();
    raw.extend(unb64(key).unwrap_or_default());
    format!("KS-{}", b64(&raw))
}

/// (id, key) from an invite code (or a link ending in one).
pub fn parse_invite(code: &str) -> Option<(String, String)> {
    let c = code.trim();
    let c = c.rsplit('/').next().unwrap_or(c);
    let raw = unb64(c.strip_prefix("KS-").unwrap_or(c))?;
    (raw.len() == 48).then(|| (b64(&raw[..16]), b64(&raw[16..])))
}

fn cipher(key: &str) -> Option<Aes256Gcm> {
    let k = unb64(key)?;
    Aes256Gcm::new_from_slice(&k).ok()
}

/// AES-256-GCM: base64(iv ‖ ciphertext ‖ tag), with a random 12-byte iv.
pub fn encrypt(key: &str, plain: &str) -> Option<String> {
    let c = cipher(key)?;
    let iv = random(12);
    let mut out = iv.clone();
    out.extend(c.encrypt(Nonce::from_slice(&iv), plain.as_bytes()).ok()?);
    Some(b64(&out))
}

/// None for anything not encrypted with this key (wrong key, tampered, garbage).
pub fn decrypt(key: &str, s: &str) -> Option<String> {
    let raw = unb64(s)?;
    if raw.len() < 12 + 16 {
        return None;
    }
    let plain = cipher(key)?.decrypt(Nonce::from_slice(&raw[..12]), &raw[12..]).ok()?;
    String::from_utf8(plain).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn handles() {
        assert_eq!(normalize_handle(" Movie-Night ").as_deref(), Some("movie-night"));
        assert_eq!(normalize_handle("ab"), None);
        assert_eq!(normalize_handle("a b c"), None);
        assert_eq!(normalize_handle("ünï"), None);
    }

    #[test]
    fn derivation_matches_kotlin() {
        // PBKDF2-HMAC-SHA256, 120000 iterations, 512 bits (checked against Node's crypto).
        let (id, key, token) = derive("movie-night", "correct horse battery");
        assert_eq!(id, "dL0BfXrluHrUaDhd1uF6AlO_");
        assert_eq!(key, "xScYPPUQY4EvEeEXtV6Xiaaf8ZuWcyLYI_Z7Kmrkyfw");
        assert_eq!(token, "vmmGO2DVpjHOAQIXS4RnsTxEEHF2w2nn1IzXlCWYN2k");
        // Deterministic, and different for another password.
        assert_eq!(derive("movie-night", "correct horse battery").1, key);
        assert_ne!(derive("movie-night", "other password").1, key);
    }

    #[test]
    fn invites_round_trip() {
        let id = b64(&random(16));
        let key = b64(&random(32));
        let code = invite_code(&id, &key);
        assert_eq!(parse_invite(&code), Some((id.clone(), key.clone())));
        assert_eq!(parse_invite(&format!("https://x.app/join/{code}")), Some((id, key)));
        assert_eq!(parse_invite("KS-garbage"), None);
    }

    #[test]
    fn encrypts() {
        let key = b64(&random(32));
        let c = encrypt(&key, r#"{"name":"Alice"}"#).unwrap();
        assert!(!c.contains("Alice"));
        assert_eq!(decrypt(&key, &c).as_deref(), Some(r#"{"name":"Alice"}"#));
        assert_eq!(decrypt(&b64(&random(32)), &c), None);
        assert_eq!(decrypt(&key, "nope"), None);
        // Padded input (Java's encoder with padding) is accepted too.
        let padded = URL_SAFE.encode(unb64(&c).unwrap());
        assert!(decrypt(&key, &padded).is_some());
    }
}

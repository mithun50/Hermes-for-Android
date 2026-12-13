//! Signed rootfs manifest.
//!
//! CI publishes `manifest.json` plus `manifest.json.sig` (base64 of a detached
//! ed25519 signature over the exact bytes of `manifest.json`). The app embeds the
//! public key and refuses anything that does not verify.

use base64::{Engine as _, engine::general_purpose::STANDARD};
use ed25519_dalek::{Signature, VerifyingKey};
use serde::{Deserialize, Serialize};

pub const SCHEMA_VERSION: u32 = 1;

#[derive(Debug, thiserror::Error)]
pub enum ManifestError {
    #[error("bad public key: {0}")]
    BadKey(String),
    #[error("bad signature encoding: {0}")]
    BadSignatureEncoding(String),
    #[error("signature does not verify")]
    SignatureMismatch,
    #[error("manifest JSON invalid: {0}")]
    Json(#[from] serde_json::Error),
    #[error("manifest invalid: {0}")]
    Invalid(String),
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Layer {
    /// Directory name under the runtime root, e.g. `base` or `hermes`.
    pub name: String,
    pub version: String,
    pub url: String,
    /// Lowercase hex sha256 of the compressed archive.
    pub sha256: String,
    /// Compressed size in bytes.
    pub size: u64,
    /// Approximate extracted size in bytes (used for the free-space check).
    pub unpacked_size: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Manifest {
    pub schema: u32,
    pub channel: String,
    /// Target architecture: `aarch64` or `x86_64`.
    pub arch: String,
    pub hermes_version: String,
    pub created: String,
    pub layers: Vec<Layer>,
}

impl Manifest {
    pub fn layer(&self, name: &str) -> Option<&Layer> {
        self.layers.iter().find(|l| l.name == name)
    }

    fn validate(&self) -> Result<(), ManifestError> {
        if self.schema != SCHEMA_VERSION {
            return Err(ManifestError::Invalid(format!(
                "unsupported schema {} (want {SCHEMA_VERSION})",
                self.schema
            )));
        }
        if self.layers.is_empty() {
            return Err(ManifestError::Invalid("no layers".into()));
        }
        let mut seen = std::collections::HashSet::new();
        for l in &self.layers {
            let name_ok = !l.name.is_empty()
                && l.name.len() <= 32
                && l.name
                    .bytes()
                    .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-');
            if !name_ok {
                return Err(ManifestError::Invalid(format!(
                    "bad layer name {:?}",
                    l.name
                )));
            }
            if !seen.insert(l.name.as_str()) {
                return Err(ManifestError::Invalid(format!(
                    "duplicate layer {}",
                    l.name
                )));
            }
            if !l.url.starts_with("https://") {
                return Err(ManifestError::Invalid(format!(
                    "layer {} url must be https",
                    l.name
                )));
            }
            if l.sha256.len() != 64
                || !l
                    .sha256
                    .bytes()
                    .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
            {
                return Err(ManifestError::Invalid(format!(
                    "layer {} sha256 malformed",
                    l.name
                )));
            }
        }
        Ok(())
    }
}

/// Verify `sig_b64` over `manifest_bytes` with `pubkey` (32 raw bytes), then parse.
pub fn verify_and_parse(
    manifest_bytes: &[u8],
    sig_b64: &str,
    pubkey: &[u8],
) -> Result<Manifest, ManifestError> {
    let key = VerifyingKey::try_from(pubkey).map_err(|e| ManifestError::BadKey(e.to_string()))?;
    let raw = STANDARD
        .decode(sig_b64.trim())
        .map_err(|e| ManifestError::BadSignatureEncoding(e.to_string()))?;
    let sig = Signature::from_slice(&raw)
        .map_err(|e| ManifestError::BadSignatureEncoding(e.to_string()))?;
    key.verify_strict(manifest_bytes, &sig)
        .map_err(|_| ManifestError::SignatureMismatch)?;
    let m: Manifest = serde_json::from_slice(manifest_bytes)?;
    m.validate()?;
    Ok(m)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    fn key() -> SigningKey {
        SigningKey::from_bytes(&[7u8; 32])
    }

    fn sample() -> Vec<u8> {
        serde_json::to_vec(&Manifest {
            schema: 1,
            channel: "stable".into(),
            arch: "aarch64".into(),
            hermes_version: "1.2.3".into(),
            created: "2026-12-13T00:00:00Z".into(),
            layers: vec![Layer {
                name: "base".into(),
                version: "1".into(),
                url: "https://example.com/base.tar.zst".into(),
                sha256: "a".repeat(64),
                size: 10,
                unpacked_size: 20,
            }],
        })
        .unwrap()
    }

    fn sign(bytes: &[u8]) -> String {
        STANDARD.encode(key().sign(bytes).to_bytes())
    }

    #[test]
    fn valid_signature_parses() {
        let bytes = sample();
        let m = verify_and_parse(&bytes, &sign(&bytes), key().verifying_key().as_bytes()).unwrap();
        assert_eq!(m.layer("base").unwrap().size, 10);
    }

    #[test]
    fn tampered_manifest_rejected() {
        let bytes = sample();
        let sig = sign(&bytes);
        let mut tampered = bytes.clone();
        let pos = tampered.iter().position(|&b| b == b'1').unwrap();
        tampered[pos] = b'9';
        assert!(matches!(
            verify_and_parse(&tampered, &sig, key().verifying_key().as_bytes()),
            Err(ManifestError::SignatureMismatch)
        ));
    }

    #[test]
    fn wrong_key_rejected() {
        let bytes = sample();
        let other = SigningKey::from_bytes(&[9u8; 32]);
        assert!(matches!(
            verify_and_parse(&bytes, &sign(&bytes), other.verifying_key().as_bytes()),
            Err(ManifestError::SignatureMismatch)
        ));
    }

    #[test]
    fn http_url_rejected_even_if_signed() {
        let s = String::from_utf8(sample())
            .unwrap()
            .replace("https://", "http://");
        let bytes = s.into_bytes();
        assert!(matches!(
            verify_and_parse(&bytes, &sign(&bytes), key().verifying_key().as_bytes()),
            Err(ManifestError::Invalid(_))
        ));
    }
}

//! Release signing helper for rootfs manifests.
//!
//!   hfa-sign keygen <secret-key-file>      writes a new key, prints the public key (base64)
//!   hfa-sign pubkey <secret-key-file>      prints the public key (base64)
//!   hfa-sign sign <secret-key-file> <file> writes <file>.sig (base64 detached signature)
//!
//! The secret key file holds the 32-byte seed, base64-encoded. In CI it comes
//! from the `MANIFEST_SIGNING_KEY` secret.

use std::process::ExitCode;

use base64::{Engine as _, engine::general_purpose::STANDARD};
use ed25519_dalek::{Signer, SigningKey};

fn load(path: &str) -> Result<SigningKey, String> {
    let text = std::fs::read_to_string(path).map_err(|e| format!("read {path}: {e}"))?;
    let raw = STANDARD
        .decode(text.trim())
        .map_err(|e| format!("decode key: {e}"))?;
    let seed: [u8; 32] = raw
        .try_into()
        .map_err(|_| "key must be 32 bytes".to_string())?;
    Ok(SigningKey::from_bytes(&seed))
}

fn run(args: &[String]) -> Result<(), String> {
    match args {
        [cmd, key] if cmd == "keygen" => {
            if std::path::Path::new(key).exists() {
                return Err(format!("{key} already exists; refusing to overwrite"));
            }
            let mut seed = [0u8; 32];
            getrandom::fill(&mut seed).map_err(|e| e.to_string())?;
            std::fs::write(key, STANDARD.encode(seed)).map_err(|e| e.to_string())?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = std::fs::set_permissions(key, std::fs::Permissions::from_mode(0o600));
            }
            println!(
                "{}",
                STANDARD.encode(SigningKey::from_bytes(&seed).verifying_key().as_bytes())
            );
            Ok(())
        }
        [cmd, key] if cmd == "pubkey" => {
            println!("{}", STANDARD.encode(load(key)?.verifying_key().as_bytes()));
            Ok(())
        }
        [cmd, key, file] if cmd == "sign" => {
            let data = std::fs::read(file).map_err(|e| format!("read {file}: {e}"))?;
            let sig = load(key)?.sign(&data);
            std::fs::write(format!("{file}.sig"), STANDARD.encode(sig.to_bytes()))
                .map_err(|e| e.to_string())
        }
        _ => Err("usage: hfa-sign keygen|pubkey <key> | sign <key> <file>".into()),
    }
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match run(&args) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("hfa-sign: {e}");
            ExitCode::FAILURE
        }
    }
}

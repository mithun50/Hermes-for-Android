//! First-run / every-start preparation of host-side files the guest needs.
//!
//! Everything here is idempotent: safe to run before every runtime start.

use std::fs;
use std::io;
use std::os::unix::fs::{PermissionsExt, symlink};
use std::path::Path;

use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};

use crate::proot::{FAKE_PROC, Layout};

pub const API_PORT: u16 = 8642;
pub const DASHBOARD_PORT: u16 = 9119;

#[derive(Debug, thiserror::Error)]
pub enum PrepareError {
    #[error("io at {path}: {source}")]
    Io { path: String, source: io::Error },
    #[error("rng failure")]
    Rng,
    #[error("runtime not installed: {0} missing")]
    NotInstalled(String),
}

fn io_at(path: &Path) -> impl FnOnce(io::Error) -> PrepareError + '_ {
    move |source| PrepareError::Io {
        path: path.display().to_string(),
        source,
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Secrets {
    pub api_server_key: String,
    pub dashboard_token: String,
}

pub struct PrepareInput<'a> {
    pub layout: &'a Layout,
    /// DNS servers from Android's `LinkProperties`; falls back to public resolvers.
    pub dns_servers: &'a [String],
    /// Supplementary gids of the app process (to name them in /etc/group).
    pub gids: &'a [u32],
    pub kernel_release: &'a str,
}

pub fn random_token(bytes: usize) -> Result<String, PrepareError> {
    let mut b = vec![0u8; bytes];
    getrandom::fill(&mut b).map_err(|_| PrepareError::Rng)?;
    Ok(URL_SAFE_NO_PAD.encode(b))
}

fn write_if_changed(path: &Path, contents: &str, mode: u32) -> Result<(), PrepareError> {
    if fs::read_to_string(path)
        .map(|c| c == contents)
        .unwrap_or(false)
    {
        return Ok(());
    }
    if let Some(p) = path.parent() {
        fs::create_dir_all(p).map_err(io_at(p))?;
    }
    let tmp = path.with_extension("hfa-tmp");
    fs::write(&tmp, contents).map_err(io_at(&tmp))?;
    fs::set_permissions(&tmp, fs::Permissions::from_mode(mode)).map_err(io_at(&tmp))?;
    fs::rename(&tmp, path).map_err(io_at(path))
}

/// Parse a dotenv file into ordered (key, raw line) pairs, keeping comments.
fn parse_env(text: &str) -> Vec<(Option<String>, String)> {
    text.lines()
        .map(|line| {
            let t = line.trim_start();
            let t = t.strip_prefix("export ").unwrap_or(t);
            let key = if t.starts_with('#') {
                None
            } else {
                t.split_once('=').map(|(k, _)| k.trim().to_owned())
            };
            (key, line.to_owned())
        })
        .collect()
}

fn env_get(lines: &[(Option<String>, String)], key: &str) -> Option<String> {
    lines
        .iter()
        .rev()
        .find(|(k, _)| k.as_deref() == Some(key))
        .map(|(_, l)| {
            let v = l.split_once('=').map(|x| x.1).unwrap_or("").trim();
            v.trim_matches(|c| c == '"' || c == '\'').to_owned()
        })
}

fn valid_env_key(k: &str) -> bool {
    !k.is_empty()
        && k.len() <= 128
        && k.bytes().all(|b| {
            b.is_ascii_uppercase() || b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_'
        })
        && !k.as_bytes()[0].is_ascii_digit()
}

/// Quote a value for dotenv: bare when safe, else double-quoted with escapes.
fn env_quote(v: &str) -> String {
    if !v.is_empty()
        && v.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"-_./:@+=,".contains(&b))
    {
        v.to_owned()
    } else {
        format!(
            "\"{}\"",
            v.replace('\\', "\\\\")
                .replace('"', "\\\"")
                .replace('\n', "\\n")
        )
    }
}

/// Upsert (`Some`) or remove (`None`) keys in `~/.hermes/.env`, preserving comments and order.
/// Atomic, mode 0600. Rejects malformed keys rather than writing a broken file.
pub fn set_env(
    hermes_home: &Path,
    entries: &[(String, Option<String>)],
) -> Result<(), PrepareError> {
    for (k, _) in entries {
        if !valid_env_key(k) {
            return Err(PrepareError::Io {
                path: k.clone(),
                source: io::Error::new(io::ErrorKind::InvalidInput, "invalid env var name"),
            });
        }
    }
    fs::create_dir_all(hermes_home).map_err(io_at(hermes_home))?;
    let path = hermes_home.join(".env");
    let mut lines = parse_env(&fs::read_to_string(&path).unwrap_or_default());
    for (k, v) in entries {
        let pos = lines
            .iter()
            .position(|(lk, _)| lk.as_deref() == Some(k.as_str()));
        lines.retain(|(lk, _)| lk.as_deref() != Some(k.as_str()));
        if let Some(v) = v {
            let line = (Some(k.clone()), format!("{k}={}", env_quote(v)));
            match pos {
                Some(i) if i <= lines.len() => lines.insert(i, line),
                _ => lines.push(line),
            }
        }
    }
    let mut out = String::new();
    for (_, l) in &lines {
        out.push_str(l);
        out.push('\n');
    }
    write_if_changed(&path, &out, 0o600)
}

/// Names of the keys set in `~/.hermes/.env` (never the values).
pub fn env_keys(hermes_home: &Path) -> Vec<String> {
    let text = fs::read_to_string(hermes_home.join(".env")).unwrap_or_default();
    let lines = parse_env(&text);
    let mut keys: Vec<String> = lines
        .iter()
        .filter_map(|(k, _)| k.clone())
        .filter(|k| env_get(&lines, k).is_some_and(|v| !v.is_empty()))
        .collect();
    keys.sort();
    keys.dedup();
    keys
}

/// Ensure `~/.hermes/.env` has the settings the app depends on, never
/// clobbering values the user set. Returns the secrets in effect.
pub fn ensure_hermes_env(hermes_home: &Path) -> Result<Secrets, PrepareError> {
    fs::create_dir_all(hermes_home).map_err(io_at(hermes_home))?;
    let path = hermes_home.join(".env");
    let existing = fs::read_to_string(&path).unwrap_or_default();
    let mut lines = parse_env(&existing);

    let mut set_default = |key: &str, value: String| -> String {
        match env_get(&lines, key) {
            // API server silently refuses keys shorter than 16 chars.
            Some(v) if !(key == "API_SERVER_KEY" && v.len() < 16) && !v.is_empty() => v,
            _ => {
                lines.retain(|(k, _)| k.as_deref() != Some(key));
                lines.push((Some(key.to_owned()), format!("{key}={value}")));
                value
            }
        }
    };

    let api_server_key = set_default("API_SERVER_KEY", random_token(32)?);
    let dashboard_token = set_default("HERMES_DASHBOARD_SESSION_TOKEN", random_token(32)?);
    set_default("API_SERVER_ENABLED", "true".into());
    set_default("API_SERVER_HOST", "127.0.0.1".into());
    set_default("API_SERVER_PORT", API_PORT.to_string());

    let mut out = String::new();
    if existing.is_empty() {
        out.push_str("# Managed in part by Hermes for Android. Your own entries are preserved.\n");
    }
    for (_, l) in &lines {
        out.push_str(l);
        out.push('\n');
    }
    write_if_changed(&path, &out, 0o600)?;
    Ok(Secrets {
        api_server_key,
        dashboard_token,
    })
}

fn fake_proc_contents(rel: &str, kernel_release: &str) -> String {
    match rel {
        "loadavg" => "0.12 0.07 0.02 2/165 765\n".into(),
        "stat" => "cpu  1957 0 2877 93280 262 342 254 87 0 0\ncpu0 31 0 226 12027 82 10 4 9 0 0\nintr 0\nctxt 0\nbtime 0\nprocesses 0\nprocs_running 1\nprocs_blocked 0\n".into(),
        "uptime" => "124.08 932.80\n".into(),
        "version" => format!("Linux version {kernel_release} (proot@hermes-android) #1 SMP PREEMPT\n"),
        "vmstat" => "nr_free_pages 1743136\nnr_zone_inactive_anon 179281\nnr_zone_active_anon 7183\npgpgin 0\npgpgout 0\n".into(),
        "sys/kernel/cap_last_cap" => "40\n".into(),
        "sys/fs/inotify/max_user_watches" => "4096\n".into(),
        _ => String::new(),
    }
}

/// Prepare everything host-side. Requires the `base` and `hermes` layers to exist.
pub fn prepare(input: &PrepareInput) -> Result<Secrets, PrepareError> {
    let l = input.layout;
    for (name, p) in [("base", l.base()), ("hermes", l.hermes())] {
        if p.join(if name == "base" {
            "usr/bin/env"
        } else {
            "venv"
        })
        // symlink_metadata: guest symlinks are often absolute (/usr/bin/env -> /bin/busybox)
        // and only resolve inside proot, so don't follow them here.
        .symlink_metadata()
        .is_err()
        {
            return Err(PrepareError::NotInstalled(name.into()));
        }
    }
    for d in [l.home(), l.tmp(), l.fakeproc(), l.libdir(), l.logs()] {
        fs::create_dir_all(&d).map_err(io_at(&d))?;
    }
    fs::set_permissions(l.tmp(), fs::Permissions::from_mode(0o1777)).map_err(io_at(&l.tmp()))?;

    // proot links against libtalloc.so.2; jniLibs can only ship `lib*.so` names.
    let soname = l.libdir().join("libtalloc.so.2");
    let target = l.native_lib_dir.join("libtalloc.so");
    if fs::read_link(&soname).ok().as_deref() != Some(target.as_path()) {
        let _ = fs::remove_file(&soname);
        symlink(&target, &soname).map_err(io_at(&soname))?;
    }

    for rel in FAKE_PROC {
        write_if_changed(
            &l.fakeproc().join(rel),
            &fake_proc_contents(rel, input.kernel_release),
            0o644,
        )?;
    }

    let etc = l.base().join("etc");
    let dns: Vec<&str> = if input.dns_servers.is_empty() {
        vec!["1.1.1.1", "8.8.8.8"]
    } else {
        input.dns_servers.iter().map(String::as_str).collect()
    };
    let mut resolv = String::new();
    for s in dns.iter().take(3) {
        resolv.push_str(&format!("nameserver {s}\n"));
    }
    // resolv.conf may be a dangling symlink to systemd-resolved in the image.
    let _ = fs::remove_file(etc.join("resolv.conf"));
    write_if_changed(&etc.join("resolv.conf"), &resolv, 0o644)?;

    let hosts = "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n";
    write_if_changed(&etc.join("hosts"), hosts, 0o644)?;

    // Name the Android gids so `id`/getgrgid() don't fail (some tools abort on that).
    let group_path = etc.join("group");
    let mut group = fs::read_to_string(&group_path).unwrap_or_default();
    let mut changed = false;
    for gid in input.gids {
        let needle = format!(":{gid}:");
        if !group.lines().any(|line| line.contains(&needle)) {
            group.push_str(&format!("aid_{gid}:x:{gid}:root\n"));
            changed = true;
        }
    }
    if changed {
        write_if_changed(&group_path, &group, 0o644)?;
    }

    ensure_hermes_env(&l.hermes_home_host())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn env_preserves_user_values_and_fixes_short_key() {
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        fs::write(
            home.join(".env"),
            "# mine\nOPENROUTER_API_KEY=sk-or-123\nAPI_SERVER_KEY=short\nexport API_SERVER_PORT=9000\n",
        )
        .unwrap();
        let s = ensure_hermes_env(home).unwrap();
        let text = fs::read_to_string(home.join(".env")).unwrap();
        assert!(text.contains("OPENROUTER_API_KEY=sk-or-123"));
        assert!(text.contains("# mine"));
        assert!(
            text.contains("export API_SERVER_PORT=9000"),
            "user port kept"
        );
        assert!(!text.contains("API_SERVER_PORT=8642"));
        assert!(s.api_server_key.len() >= 16 && s.api_server_key != "short");
        assert_eq!(
            fs::metadata(home.join(".env"))
                .unwrap()
                .permissions()
                .mode()
                & 0o777,
            0o600
        );

        // Idempotent: second run keeps the same secrets.
        let s2 = ensure_hermes_env(home).unwrap();
        assert_eq!(s, s2);
    }

    #[test]
    fn prepare_requires_layers_then_writes_files() {
        let tmp = tempfile::tempdir().unwrap();
        let l = Layout {
            files_dir: tmp.path().join("files"),
            native_lib_dir: tmp.path().join("nlib"),
            shared_dir: None,
        };
        let input = PrepareInput {
            layout: &l,
            dns_servers: &["9.9.9.9".into()],
            gids: &[3003],
            kernel_release: "6.1",
        };
        assert!(matches!(
            prepare(&input),
            Err(PrepareError::NotInstalled(_))
        ));

        fs::create_dir_all(l.base().join("usr/bin")).unwrap();
        // Absolute, guest-only symlink (as in Alpine/busybox images): dangling on the host.
        symlink("/bin/busybox-guest-only", l.base().join("usr/bin/env")).unwrap();
        fs::create_dir_all(l.hermes().join("venv")).unwrap();
        fs::create_dir_all(l.base().join("etc")).unwrap();
        symlink(
            "/run/systemd/resolve/stub-resolv.conf",
            l.base().join("etc/resolv.conf"),
        )
        .unwrap();
        fs::write(l.base().join("etc/group"), "root:x:0:\n").unwrap();

        prepare(&input).unwrap();
        prepare(&input).unwrap();
        assert_eq!(
            fs::read_to_string(l.base().join("etc/resolv.conf")).unwrap(),
            "nameserver 9.9.9.9\n"
        );
        let group = fs::read_to_string(l.base().join("etc/group")).unwrap();
        assert_eq!(group.matches("aid_3003").count(), 1);
        assert!(l.fakeproc().join("sys/kernel/cap_last_cap").exists());
        assert!(fs::read_link(l.libdir().join("libtalloc.so.2")).is_ok());
        assert!(l.hermes_home_host().join(".env").exists());
    }

    #[test]
    fn set_env_upserts_removes_and_quotes() {
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        fs::write(home.join(".env"), "# top\nA=1\nB=2\n").unwrap();
        set_env(
            home,
            &[
                ("A".into(), Some("new".into())),
                ("B".into(), None),
                ("TELEGRAM_BOT_TOKEN".into(), Some("12:ab cd\"e".into())),
            ],
        )
        .unwrap();
        let text = fs::read_to_string(home.join(".env")).unwrap();
        assert_eq!(text, "# top\nA=new\nTELEGRAM_BOT_TOKEN=\"12:ab cd\\\"e\"\n");
        assert_eq!(env_keys(home), vec!["A", "TELEGRAM_BOT_TOKEN"]);
        assert!(set_env(home, &[("BAD KEY".into(), Some("x".into()))]).is_err());
        assert!(set_env(home, &[("1X".into(), Some("x".into()))]).is_err());
    }
}

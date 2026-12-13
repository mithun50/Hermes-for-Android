//! Resumable, checksum-verified HTTPS downloads.
//!
//! Data goes to `<dest>.part`; an interrupted transfer resumes with a `Range`
//! request. The file is only renamed to `<dest>` after its sha256 matches.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use sha2::{Digest, Sha256};

#[derive(Debug, thiserror::Error)]
pub enum FetchError {
    #[error("network: {0}")]
    Network(String),
    #[error("http status {0}")]
    Status(u16),
    #[error("io at {path}: {source}")]
    Io { path: PathBuf, source: io::Error },
    #[error("checksum mismatch: expected {expected}, got {actual}")]
    Checksum { expected: String, actual: String },
    #[error("cancelled")]
    Cancelled,
}

impl FetchError {
    /// Worth retrying (as opposed to a hard failure like a 404 or a bad checksum).
    pub fn is_transient(&self) -> bool {
        match self {
            FetchError::Network(_) => true,
            FetchError::Status(s) => *s == 408 || *s == 429 || *s >= 500,
            _ => false,
        }
    }
}

pub trait Progress {
    fn on_progress(&mut self, downloaded: u64, total: Option<u64>);
}

impl<F: FnMut(u64, Option<u64>)> Progress for F {
    fn on_progress(&mut self, downloaded: u64, total: Option<u64>) {
        self(downloaded, total)
    }
}

pub fn agent(user_agent: &str) -> ureq::Agent {
    ureq::Agent::config_builder()
        .user_agent(user_agent)
        .http_status_as_error(false)
        .timeout_connect(Some(Duration::from_secs(20)))
        .timeout_recv_response(Some(Duration::from_secs(30)))
        .timeout_per_read(Some(Duration::from_secs(60)))
        .build()
        .into()
}

fn part_path(dest: &Path) -> PathBuf {
    let mut s = dest.as_os_str().to_owned();
    s.push(".part");
    PathBuf::from(s)
}

fn io_at(path: &Path) -> impl FnOnce(io::Error) -> FetchError + '_ {
    move |source| FetchError::Io {
        path: path.to_path_buf(),
        source,
    }
}

/// Hash an existing file (used to seed the hasher when resuming).
fn hash_file(path: &Path, hasher: &mut Sha256) -> Result<u64, FetchError> {
    let mut f = File::open(path).map_err(io_at(path))?;
    let mut buf = vec![0u8; 1 << 16];
    let mut n_total = 0u64;
    loop {
        let n = f.read(&mut buf).map_err(io_at(path))?;
        if n == 0 {
            return Ok(n_total);
        }
        hasher.update(&buf[..n]);
        n_total += n as u64;
    }
}

pub fn sha256_file(path: &Path) -> Result<String, FetchError> {
    let mut h = Sha256::new();
    hash_file(path, &mut h)?;
    Ok(hex::encode(h.finalize()))
}

fn finish(part: &Path, dest: &Path, hasher: Sha256, expected: &str) -> Result<(), FetchError> {
    let actual = hex::encode(hasher.finalize());
    if !actual.eq_ignore_ascii_case(expected) {
        let _ = fs::remove_file(part);
        return Err(FetchError::Checksum {
            expected: expected.to_owned(),
            actual,
        });
    }
    fs::rename(part, dest).map_err(io_at(dest))
}

/// One download attempt, resuming from `<dest>.part` if present.
pub fn download_once(
    agent: &ureq::Agent,
    url: &str,
    dest: &Path,
    expected_sha256: &str,
    progress: &mut dyn Progress,
    cancel: &AtomicBool,
) -> Result<(), FetchError> {
    if dest.exists() && sha256_file(dest)?.eq_ignore_ascii_case(expected_sha256) {
        return Ok(());
    }
    if let Some(parent) = dest.parent() {
        fs::create_dir_all(parent).map_err(io_at(parent))?;
    }
    let part = part_path(dest);
    let mut hasher = Sha256::new();
    let have = if part.exists() {
        hash_file(&part, &mut hasher)?
    } else {
        0
    };

    let mut req = agent.get(url);
    if have > 0 {
        req = req.header("Range", format!("bytes={have}-"));
    }
    let resp = req.call().map_err(|e| FetchError::Network(e.to_string()))?;
    let status = resp.status().as_u16();

    let (mut file, mut done, total) = match status {
        206 if have > 0 => {
            let total = resp
                .headers()
                .get("content-range")
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.rsplit('/').next())
                .and_then(|v| v.parse::<u64>().ok());
            let f = OpenOptions::new()
                .append(true)
                .open(&part)
                .map_err(io_at(&part))?;
            (f, have, total)
        }
        200 => {
            hasher = Sha256::new();
            let total = resp.body().content_length();
            let f = File::create(&part).map_err(io_at(&part))?;
            (f, 0, total)
        }
        416 if have > 0 => {
            // Server says we already have everything; verify what we've got.
            return finish(&part, dest, hasher, expected_sha256);
        }
        s => return Err(FetchError::Status(s)),
    };

    let mut reader = resp.into_body().into_reader();
    let mut buf = vec![0u8; 1 << 16];
    let mut since_report = 0u64;
    progress.on_progress(done, total);
    loop {
        if cancel.load(Ordering::Relaxed) {
            let _ = file.flush();
            return Err(FetchError::Cancelled);
        }
        let n = reader
            .read(&mut buf)
            .map_err(|e| FetchError::Network(e.to_string()))?;
        if n == 0 {
            break;
        }
        file.write_all(&buf[..n]).map_err(io_at(&part))?;
        hasher.update(&buf[..n]);
        done += n as u64;
        since_report += n as u64;
        if since_report >= 1 << 18 {
            since_report = 0;
            progress.on_progress(done, total);
        }
    }
    file.sync_all().map_err(io_at(&part))?;
    drop(file);
    progress.on_progress(done, total);
    if let Some(t) = total
        && done < t
    {
        return Err(FetchError::Network(format!(
            "connection closed at {done}/{t} bytes"
        )));
    }
    finish(&part, dest, hasher, expected_sha256)
}

/// Download with retries and exponential backoff on transient errors.
/// A checksum mismatch is retried once from scratch (the `.part` is discarded).
pub fn download(
    agent: &ureq::Agent,
    url: &str,
    dest: &Path,
    expected_sha256: &str,
    max_attempts: u32,
    progress: &mut dyn Progress,
    cancel: &AtomicBool,
) -> Result<(), FetchError> {
    let mut checksum_retry_used = false;
    let mut attempt = 0;
    loop {
        attempt += 1;
        match download_once(agent, url, dest, expected_sha256, progress, cancel) {
            Ok(()) => return Ok(()),
            Err(FetchError::Checksum { .. }) if !checksum_retry_used => {
                // The bad .part was already deleted; start over once.
                checksum_retry_used = true;
            }
            Err(e) if e.is_transient() && attempt < max_attempts => {
                let delay = Duration::from_millis(500u64 << attempt.min(6));
                let mut waited = Duration::ZERO;
                while waited < delay {
                    if cancel.load(Ordering::Relaxed) {
                        return Err(FetchError::Cancelled);
                    }
                    std::thread::sleep(Duration::from_millis(100));
                    waited += Duration::from_millis(100);
                }
            }
            Err(e) => return Err(e),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;
    use std::sync::atomic::AtomicUsize;

    fn sha(data: &[u8]) -> String {
        hex::encode(Sha256::digest(data))
    }

    /// Serves `data`; honours Range; the first `cut_first` responses are truncated after `cut_at` bytes.
    fn serve(data: Vec<u8>, cut_first: usize, cut_at: usize) -> (String, Arc<AtomicUsize>) {
        let server = tiny_http::Server::http("127.0.0.1:0").unwrap();
        let addr = server.server_addr().to_ip().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits2 = hits.clone();
        std::thread::spawn(move || {
            for req in server.incoming_requests() {
                let n = hits2.fetch_add(1, Ordering::SeqCst);
                let start = req
                    .headers()
                    .iter()
                    .find(|h| h.field.equiv("Range"))
                    .and_then(|h| h.value.as_str().strip_prefix("bytes=").map(str::to_owned))
                    .and_then(|v| v.trim_end_matches('-').parse::<usize>().ok());
                let (code, body, extra) = match start {
                    Some(s) if s >= data.len() => (416, Vec::new(), None),
                    Some(s) => (
                        206,
                        data[s..].to_vec(),
                        Some(format!("bytes {s}-{}/{}", data.len() - 1, data.len())),
                    ),
                    None => (200, data.clone(), None),
                };
                let full_len = body.len();
                let body = if n < cut_first {
                    body[..cut_at.min(full_len)].to_vec()
                } else {
                    body
                };
                let mut resp = tiny_http::Response::new(
                    tiny_http::StatusCode(code),
                    vec![],
                    io::Cursor::new(body),
                    Some(full_len),
                    None,
                );
                if let Some(cr) = extra {
                    resp.add_header(tiny_http::Header::from_bytes("Content-Range", cr).unwrap());
                }
                let _ = req.respond(resp);
            }
        });
        (format!("http://{addr}/f"), hits)
    }

    fn payload() -> Vec<u8> {
        (0..300_000u32).map(|i| (i % 251) as u8).collect()
    }

    #[test]
    fn downloads_and_verifies() {
        let data = payload();
        let (url, _) = serve(data.clone(), 0, 0);
        let tmp = tempfile::tempdir().unwrap();
        let dest = tmp.path().join("x.tar.zst");
        let mut last = 0;
        download(
            &agent("t"),
            &url,
            &dest,
            &sha(&data),
            3,
            &mut |d, _| last = d,
            &AtomicBool::new(false),
        )
        .unwrap();
        assert_eq!(fs::read(&dest).unwrap(), data);
        assert_eq!(last, data.len() as u64);
        assert!(!part_path(&dest).exists());
    }

    #[test]
    fn resumes_after_cut_connection() {
        let data = payload();
        let (url, hits) = serve(data.clone(), 1, 100_000);
        let tmp = tempfile::tempdir().unwrap();
        let dest = tmp.path().join("x");
        download(
            &agent("t"),
            &url,
            &dest,
            &sha(&data),
            3,
            &mut |_, _| {},
            &AtomicBool::new(false),
        )
        .unwrap();
        assert_eq!(fs::read(&dest).unwrap(), data);
        assert_eq!(
            hits.load(Ordering::SeqCst),
            2,
            "second request should be a ranged resume"
        );
    }

    #[test]
    fn bad_checksum_is_rejected_and_part_removed() {
        let data = payload();
        let (url, _) = serve(data, 0, 0);
        let tmp = tempfile::tempdir().unwrap();
        let dest = tmp.path().join("x");
        let err = download(
            &agent("t"),
            &url,
            &dest,
            &"0".repeat(64),
            3,
            &mut |_, _| {},
            &AtomicBool::new(false),
        )
        .unwrap_err();
        assert!(matches!(err, FetchError::Checksum { .. }));
        assert!(!dest.exists());
        assert!(!part_path(&dest).exists());
    }

    #[test]
    fn already_downloaded_is_noop() {
        let data = payload();
        let (url, hits) = serve(data.clone(), 0, 0);
        let tmp = tempfile::tempdir().unwrap();
        let dest = tmp.path().join("x");
        fs::write(&dest, &data).unwrap();
        download(
            &agent("t"),
            &url,
            &dest,
            &sha(&data),
            3,
            &mut |_, _| {},
            &AtomicBool::new(false),
        )
        .unwrap();
        assert_eq!(hits.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn not_found_is_not_retried() {
        let server = tiny_http::Server::http("127.0.0.1:0").unwrap();
        let addr = server.server_addr().to_ip().unwrap();
        std::thread::spawn(move || {
            for r in server.incoming_requests() {
                let _ = r.respond(tiny_http::Response::empty(404));
            }
        });
        let tmp = tempfile::tempdir().unwrap();
        let err = download(
            &agent("t"),
            &format!("http://{addr}/nope"),
            &tmp.path().join("x"),
            &"0".repeat(64),
            5,
            &mut |_, _| {},
            &AtomicBool::new(false),
        )
        .unwrap_err();
        assert!(matches!(err, FetchError::Status(404)));
    }
}

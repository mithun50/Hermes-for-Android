//! UniFFI surface consumed by the Android app (`core/ffi`).
//!
//! Everything here is blocking; Kotlin calls it from `Dispatchers.IO`.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use base64::Engine as _;
use hfa_proc::proot::{GuestOptions, Layout};
use hfa_proc::supervisor::{self, ServiceSpec, ServiceState as SupState, Supervisor};
use serde::{Deserialize, Serialize};

uniffi::setup_scaffolding!();

/// Release public key for rootfs manifests (base64, 32 bytes).
const MANIFEST_PUBKEY_B64: &str = include_str!("../manifest.pub");

// ---------------------------------------------------------------- errors

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum HfaError {
    #[error("network error: {msg}")]
    Network { msg: String },
    #[error("server returned HTTP {code}")]
    Http { code: u16 },
    #[error("checksum mismatch")]
    Checksum,
    #[error("signature check failed: {msg}")]
    Signature { msg: String },
    #[error("invalid data: {msg}")]
    Invalid { msg: String },
    #[error("i/o error: {msg}")]
    Io { msg: String },
    #[error("runtime not installed: {msg}")]
    NotInstalled { msg: String },
    #[error("cancelled")]
    Cancelled,
}

impl From<hfa_fetch::FetchError> for HfaError {
    fn from(e: hfa_fetch::FetchError) -> Self {
        use hfa_fetch::FetchError as F;
        match e {
            F::Network(msg) => HfaError::Network { msg },
            F::Status(code) => HfaError::Http { code },
            F::Checksum { .. } => HfaError::Checksum,
            F::Cancelled => HfaError::Cancelled,
            e @ F::Io { .. } => HfaError::Io { msg: e.to_string() },
        }
    }
}

impl From<hfa_unpack::UnpackError> for HfaError {
    fn from(e: hfa_unpack::UnpackError) -> Self {
        match e {
            e @ hfa_unpack::UnpackError::Io { .. } => HfaError::Io { msg: e.to_string() },
            e => HfaError::Invalid { msg: e.to_string() },
        }
    }
}

impl From<hfa_manifest::ManifestError> for HfaError {
    fn from(e: hfa_manifest::ManifestError) -> Self {
        use hfa_manifest::ManifestError as M;
        match e {
            M::SignatureMismatch | M::BadKey(_) | M::BadSignatureEncoding(_) => {
                HfaError::Signature { msg: e.to_string() }
            }
            e => HfaError::Invalid { msg: e.to_string() },
        }
    }
}

impl From<hfa_proc::prepare::PrepareError> for HfaError {
    fn from(e: hfa_proc::prepare::PrepareError) -> Self {
        match e {
            hfa_proc::prepare::PrepareError::NotInstalled(msg) => HfaError::NotInstalled { msg },
            e => HfaError::Io { msg: e.to_string() },
        }
    }
}

fn io_err(e: std::io::Error) -> HfaError {
    HfaError::Io { msg: e.to_string() }
}

// ---------------------------------------------------------------- records

#[derive(Debug, Clone, uniffi::Record)]
pub struct RuntimePaths {
    pub files_dir: String,
    pub native_lib_dir: String,
    pub shared_dir: Option<String>,
}

impl RuntimePaths {
    fn layout(&self) -> Layout {
        Layout {
            files_dir: PathBuf::from(&self.files_dir),
            native_lib_dir: PathBuf::from(&self.native_lib_dir),
            shared_dir: self.shared_dir.as_ref().map(PathBuf::from),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LayerInfo {
    pub name: String,
    pub version: String,
    pub url: String,
    pub sha256: String,
    pub size: u64,
    pub unpacked_size: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ManifestInfo {
    pub channel: String,
    pub arch: String,
    pub hermes_version: String,
    pub created: String,
    pub layers: Vec<LayerInfo>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct InstalledLayer {
    pub name: String,
    pub version: String,
    pub sha256: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Secrets {
    pub api_server_key: String,
    pub dashboard_token: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct HostCommand {
    pub program: String,
    pub args: Vec<String>,
    /// `KEY=VALUE` strings, ready for a process environment.
    pub env: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ServiceState {
    Stopped,
    Starting {
        pid: i32,
    },
    Running {
        pid: i32,
    },
    Backoff {
        attempt: u32,
        retry_in_ms: u64,
        last_exit: String,
    },
    Failed {
        reason: String,
    },
}

impl From<SupState> for ServiceState {
    fn from(s: SupState) -> Self {
        match s {
            SupState::Stopped => ServiceState::Stopped,
            SupState::Starting { pid } => ServiceState::Starting { pid },
            SupState::Running { pid } => ServiceState::Running { pid },
            SupState::Backoff {
                attempt,
                retry_in_ms,
                last_exit,
            } => ServiceState::Backoff {
                attempt,
                retry_in_ms,
                last_exit,
            },
            SupState::Failed { reason } => ServiceState::Failed { reason },
        }
    }
}

// ---------------------------------------------------------------- callbacks

#[uniffi::export(with_foreign)]
pub trait ProgressListener: Send + Sync {
    /// `total` is 0 when unknown.
    fn on_progress(&self, done: u64, total: u64);
}

#[uniffi::export(with_foreign)]
pub trait RuntimeListener: Send + Sync {
    fn on_state(&self, service: String, state: ServiceState);
    fn on_log(&self, service: String, line: String);
}

#[derive(Debug, Default, uniffi::Object)]
pub struct CancelToken {
    flag: AtomicBool,
}

#[uniffi::export]
impl CancelToken {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }
    pub fn cancel(&self) {
        self.flag.store(true, Ordering::SeqCst);
    }
    pub fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::SeqCst)
    }
}

// ---------------------------------------------------------------- functions

fn manifest_pubkey() -> Vec<u8> {
    base64::engine::general_purpose::STANDARD
        .decode(MANIFEST_PUBKEY_B64.trim())
        .expect("embedded manifest.pub must be valid base64")
}

fn to_info(m: hfa_manifest::Manifest) -> ManifestInfo {
    ManifestInfo {
        channel: m.channel,
        arch: m.arch,
        hermes_version: m.hermes_version,
        created: m.created,
        layers: m
            .layers
            .into_iter()
            .map(|l| LayerInfo {
                name: l.name,
                version: l.version,
                url: l.url,
                sha256: l.sha256,
                size: l.size,
                unpacked_size: l.unpacked_size,
            })
            .collect(),
    }
}

/// Verify a manifest against the embedded release key.
#[uniffi::export]
pub fn verify_manifest(
    manifest_json: Vec<u8>,
    signature_b64: String,
) -> Result<ManifestInfo, HfaError> {
    Ok(to_info(hfa_manifest::verify_and_parse(
        &manifest_json,
        &signature_b64,
        &manifest_pubkey(),
    )?))
}

/// Fetch `manifest_url` and `<manifest_url>.sig`, then verify against the release key.
#[uniffi::export]
pub fn fetch_manifest(manifest_url: String, user_agent: String) -> Result<ManifestInfo, HfaError> {
    let agent = hfa_fetch::agent(&user_agent);
    let get = |url: String| -> Result<Vec<u8>, HfaError> {
        let resp = agent
            .get(&url)
            .call()
            .map_err(|e| HfaError::Network { msg: e.to_string() })?;
        let code = resp.status().as_u16();
        if code != 200 {
            return Err(HfaError::Http { code });
        }
        resp.into_body()
            .with_config()
            .limit(1 << 20)
            .read_to_vec()
            .map_err(|e| HfaError::Network { msg: e.to_string() })
    };
    let manifest = get(manifest_url.clone())?;
    let sig = get(format!("{manifest_url}.sig"))?;
    verify_manifest(manifest, String::from_utf8_lossy(&sig).into_owned())
}

/// Download one layer archive (resumable, sha256-verified, retried).
#[uniffi::export]
pub fn download(
    url: String,
    dest: String,
    sha256: String,
    user_agent: String,
    listener: Arc<dyn ProgressListener>,
    cancel: Arc<CancelToken>,
) -> Result<(), HfaError> {
    let agent = hfa_fetch::agent(&user_agent);
    let mut cb = |done: u64, total: Option<u64>| listener.on_progress(done, total.unwrap_or(0));
    hfa_fetch::download(
        &agent,
        &url,
        Path::new(&dest),
        &sha256,
        6,
        &mut cb,
        &cancel.flag,
    )?;
    Ok(())
}

fn installed_path(paths: &RuntimePaths) -> PathBuf {
    paths.layout().runtime().join("installed.json")
}

#[uniffi::export]
pub fn installed_layers(paths: RuntimePaths) -> Vec<InstalledLayer> {
    std::fs::read(installed_path(&paths))
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default()
}

fn write_installed(paths: &RuntimePaths, layers: &[InstalledLayer]) -> Result<(), HfaError> {
    let p = installed_path(paths);
    let tmp = p.with_extension("json.tmp");
    std::fs::write(&tmp, serde_json::to_vec_pretty(layers).expect("serialize")).map_err(io_err)?;
    std::fs::rename(&tmp, &p).map_err(io_err)
}

/// Verify the archive's checksum again, extract it atomically into
/// `runtime/<layer.name>`, and record the installed version.
#[uniffi::export]
pub fn install_layer(
    paths: RuntimePaths,
    layer: LayerInfo,
    archive: String,
    listener: Arc<dyn ProgressListener>,
) -> Result<u64, HfaError> {
    let archive = Path::new(&archive);
    if !hfa_fetch::sha256_file(archive)?.eq_ignore_ascii_case(&layer.sha256) {
        return Err(HfaError::Checksum);
    }
    let layout = paths.layout();
    let total = layer.size;
    let mut cb = |bytes: u64, _entries: u64| listener.on_progress(bytes, total);
    let n = hfa_unpack::install_layer(archive, &layout.runtime(), &layer.name, &mut cb)?;
    let mut installed = installed_layers(paths.clone());
    let prev = installed
        .iter()
        .position(|l| l.name == layer.name)
        .map(|i| installed.remove(i));
    installed.push(InstalledLayer {
        name: layer.name.clone(),
        version: layer.version,
        sha256: layer.sha256,
    });
    write_installed(&paths, &installed)?;
    // Remember what `.prev` holds so a rollback can restore the record too.
    if let Some(prev) = prev {
        let p = layout.runtime().join(format!("{}.prev.json", layer.name));
        let _ = std::fs::write(p, serde_json::to_vec(&prev).expect("serialize"));
    }
    Ok(n)
}

/// Restore the previous version of a layer. Returns false if none is kept.
#[uniffi::export]
pub fn rollback_layer(paths: RuntimePaths, name: String) -> Result<bool, HfaError> {
    let layout = paths.layout();
    if !hfa_unpack::rollback_layer(&layout.runtime(), &name)? {
        return Ok(false);
    }
    let rec_path = layout.runtime().join(format!("{name}.prev.json"));
    let mut installed = installed_layers(paths.clone());
    installed.retain(|l| l.name != name);
    if let Some(prev) = std::fs::read(&rec_path)
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
    {
        installed.push(prev);
    }
    let _ = std::fs::remove_file(rec_path);
    write_installed(&paths, &installed)?;
    Ok(true)
}

/// Delete a downloaded archive and any partial download.
#[uniffi::export]
pub fn discard_download(dest: String) {
    let _ = std::fs::remove_file(&dest);
    let _ = std::fs::remove_file(format!("{dest}.part"));
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EnvEntry {
    pub key: String,
    /// `None` removes the key.
    pub value: Option<String>,
}

/// Upsert/remove secrets in `~/.hermes/.env` (bot tokens, service keys…). Preserves the rest.
#[uniffi::export]
pub fn env_set(paths: RuntimePaths, entries: Vec<EnvEntry>) -> Result<(), HfaError> {
    let e: Vec<(String, Option<String>)> = entries.into_iter().map(|e| (e.key, e.value)).collect();
    Ok(hfa_proc::prepare::set_env(
        &paths.layout().hermes_home_host(),
        &e,
    )?)
}

/// Which keys `~/.hermes/.env` sets (names only; values never leave Rust).
#[uniffi::export]
pub fn env_keys(paths: RuntimePaths) -> Vec<String> {
    hfa_proc::prepare::env_keys(&paths.layout().hermes_home_host())
}

/// Idempotent host-side setup; run before every start.
#[uniffi::export]
pub fn prepare_runtime(
    paths: RuntimePaths,
    dns_servers: Vec<String>,
    gids: Vec<u32>,
    kernel_release: String,
) -> Result<Secrets, HfaError> {
    let layout = paths.layout();
    let s = hfa_proc::prepare::prepare(&hfa_proc::prepare::PrepareInput {
        layout: &layout,
        dns_servers: &dns_servers,
        gids: &gids,
        kernel_release: &kernel_release,
    })?;
    Ok(Secrets {
        api_server_key: s.api_server_key,
        dashboard_token: s.dashboard_token,
    })
}

/// The host command that runs `argv` inside the rootfs (used by the terminal).
#[uniffi::export]
pub fn guest_command(paths: RuntimePaths, argv: Vec<String>, term: Option<String>) -> HostCommand {
    let argv: Vec<&str> = argv.iter().map(String::as_str).collect();
    let c = hfa_proc::proot::command(
        &paths.layout(),
        &argv,
        &GuestOptions {
            term,
            ..Default::default()
        },
    );
    HostCommand {
        program: c.program.to_string_lossy().into_owned(),
        args: c
            .args
            .iter()
            .map(|a| a.to_string_lossy().into_owned())
            .collect(),
        env: c
            .env
            .iter()
            .map(|(k, v)| format!("{k}={}", v.to_string_lossy()))
            .collect(),
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GuestResult {
    /// Exit code, or -1 if killed by a signal / timed out.
    pub code: i32,
    pub timed_out: bool,
    /// Combined stdout+stderr, truncated to the last 64 KiB.
    pub output: String,
}

/// Run a short command inside the rootfs and wait for it (e.g. `hermes config set ...`).
#[uniffi::export]
pub fn run_guest(
    paths: RuntimePaths,
    argv: Vec<String>,
    timeout_secs: u32,
) -> Result<GuestResult, HfaError> {
    use std::io::Read;
    use std::os::unix::process::CommandExt;
    let argv: Vec<&str> = argv.iter().map(String::as_str).collect();
    let c = hfa_proc::proot::command(
        &paths.layout(),
        &argv,
        &GuestOptions {
            term: Some("dumb".into()),
            ..Default::default()
        },
    );
    let mut cmd = std::process::Command::new(&c.program);
    cmd.args(&c.args)
        .envs(c.env.iter().map(|(k, v)| (k, v)))
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped())
        .process_group(0);
    let mut child = cmd.spawn().map_err(io_err)?;
    let mut out = child.stdout.take().expect("piped");
    let mut err = child.stderr.take().expect("piped");
    let t_out = std::thread::spawn(move || {
        let mut b = Vec::new();
        let _ = out.read_to_end(&mut b);
        b
    });
    let t_err = std::thread::spawn(move || {
        let mut b = Vec::new();
        let _ = err.read_to_end(&mut b);
        b
    });
    let deadline =
        std::time::Instant::now() + std::time::Duration::from_secs(timeout_secs.max(1) as u64);
    let pid = child.id() as i32;
    let (code, timed_out) = loop {
        if let Some(st) = child.try_wait().map_err(io_err)? {
            break (st.code().unwrap_or(-1), false);
        }
        if std::time::Instant::now() > deadline {
            // SAFETY: kill the process group we created.
            unsafe { libc::kill(-pid, libc::SIGKILL) };
            let _ = child.wait();
            break (-1, true);
        }
        std::thread::sleep(std::time::Duration::from_millis(50));
    };
    let mut buf = t_out.join().unwrap_or_default();
    buf.extend(t_err.join().unwrap_or_default());
    let start = buf.len().saturating_sub(64 * 1024);
    Ok(GuestResult {
        code,
        timed_out,
        output: String::from_utf8_lossy(&buf[start..]).into_owned(),
    })
}

/// Free bytes on the filesystem holding `path`.
#[uniffi::export]
pub fn free_space(path: String) -> u64 {
    let c = match std::ffi::CString::new(path) {
        Ok(c) => c,
        Err(_) => return 0,
    };
    // SAFETY: statvfs fills the zeroed struct; c is a valid NUL-terminated path.
    unsafe {
        let mut s: libc::statvfs = std::mem::zeroed();
        if libc::statvfs(c.as_ptr(), &mut s) == 0 {
            (s.f_bavail as u64).saturating_mul(s.f_frsize as u64)
        } else {
            0
        }
    }
}

// ---------------------------------------------------------------- runtime object

struct ListenerBridge(Arc<dyn RuntimeListener>);

impl supervisor::Listener for ListenerBridge {
    fn on_state(&self, service: &str, state: &SupState) {
        self.0.on_state(service.to_owned(), state.clone().into());
    }
    fn on_log(&self, service: &str, line: &str) {
        self.0.on_log(service.to_owned(), line.to_owned());
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ServiceDef {
    pub name: String,
    /// Command run inside the rootfs, e.g. `["hermes", "gateway", "run"]`.
    pub argv: Vec<String>,
    pub health_url: Option<String>,
    pub env: Vec<String>,
}

/// Owns the supervisor for the Hermes processes. One per app process.
#[derive(uniffi::Object)]
pub struct Runtime {
    paths: RuntimePaths,
    sup: Supervisor,
}

#[uniffi::export]
impl Runtime {
    #[uniffi::constructor]
    pub fn new(paths: RuntimePaths, listener: Arc<dyn RuntimeListener>) -> Arc<Self> {
        Arc::new(Runtime {
            paths,
            sup: Supervisor::new(
                supervisor::Policy::default(),
                Arc::new(ListenerBridge(listener)),
            ),
        })
    }

    pub fn start(&self, def: ServiceDef) {
        let layout = self.paths.layout();
        let argv: Vec<&str> = def.argv.iter().map(String::as_str).collect();
        let env = def
            .env
            .iter()
            .filter_map(|kv| {
                kv.split_once('=')
                    .map(|(k, v)| (k.to_owned(), v.to_owned()))
            })
            .collect();
        let command = hfa_proc::proot::command(
            &layout,
            &argv,
            &GuestOptions {
                term: Some("dumb".into()),
                env,
                ..Default::default()
            },
        );
        self.sup.start(ServiceSpec {
            log_path: layout.logs().join(format!("{}.log", def.name)),
            name: def.name,
            command,
            health_url: def.health_url,
        });
    }

    pub fn stop(&self, name: String) {
        self.sup.stop(&name);
    }

    pub fn stop_all(&self) {
        self.sup.stop_all();
    }

    pub fn state(&self, name: String) -> ServiceState {
        self.sup.state(&name).into()
    }

    pub fn sigkill_count(&self, name: String) -> u32 {
        self.sup.sigkill_count(&name)
    }

    pub fn tail(&self, name: String, lines: u32) -> Vec<String> {
        self.sup.tail(&name, lines as usize)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn embedded_pubkey_is_valid() {
        assert_eq!(manifest_pubkey().len(), 32);
    }

    #[test]
    fn install_and_rollback_track_versions() {
        let tmp = tempfile::tempdir().unwrap();
        let paths = RuntimePaths {
            files_dir: tmp.path().to_string_lossy().into(),
            native_lib_dir: "/nonexistent".into(),
            shared_dir: None,
        };
        struct Nop;
        impl ProgressListener for Nop {
            fn on_progress(&self, _: u64, _: u64) {}
        }
        let mk = |v: &str| {
            let mut b = tar::Builder::new(Vec::new());
            let mut h = tar::Header::new_gnu();
            h.set_size(v.len() as u64);
            h.set_mode(0o644);
            b.append_data(&mut h, "VERSION", v.as_bytes()).unwrap();
            let z = zstd::encode_all(std::io::Cursor::new(b.into_inner().unwrap()), 1).unwrap();
            let p = tmp.path().join(format!("{v}.tar.zst"));
            std::fs::write(&p, &z).unwrap();
            let sha = hfa_fetch::sha256_file(&p).unwrap();
            (
                p.to_string_lossy().into_owned(),
                LayerInfo {
                    name: "hermes".into(),
                    version: v.into(),
                    url: String::new(),
                    sha256: sha,
                    size: z.len() as u64,
                    unpacked_size: 0,
                },
            )
        };
        let (a1, l1) = mk("1");
        let (a2, l2) = mk("2");
        std::fs::create_dir_all(tmp.path().join("runtime")).unwrap();
        install_layer(paths.clone(), l1, a1, Arc::new(Nop)).unwrap();
        install_layer(paths.clone(), l2.clone(), a2.clone(), Arc::new(Nop)).unwrap();
        assert_eq!(installed_layers(paths.clone())[0].version, "2");

        let mut bad = l2;
        bad.sha256 = "0".repeat(64);
        assert!(matches!(
            install_layer(paths.clone(), bad, a2, Arc::new(Nop)),
            Err(HfaError::Checksum)
        ));

        assert!(rollback_layer(paths.clone(), "hermes".into()).unwrap());
        assert_eq!(installed_layers(paths.clone())[0].version, "1");
    }
}

// ---------------------------------------------------------------- gateway (JSON-RPC over WebSocket)

/// Events from a [`GatewayConnection`]. JSON travels as strings; Kotlin owns the typed models.
#[uniffi::export(with_foreign)]
pub trait GatewayListener: Send + Sync {
    fn on_notification(&self, method: String, params_json: String);
    /// Server-to-client request; answer with `respond`/`respond_error` using `id_json` verbatim.
    fn on_request(&self, id_json: String, method: String, params_json: String);
    fn on_open(&self);
    fn on_closed(&self, code: u16, reason: String);
}

struct GatewayBridge(Arc<dyn GatewayListener>);

impl hfa_gateway::Handler for GatewayBridge {
    fn on_notification(&self, method: &str, params: &serde_json::Value) {
        self.0
            .on_notification(method.to_owned(), params.to_string());
    }
    fn on_request(&self, id: &serde_json::Value, method: &str, params: &serde_json::Value) {
        self.0
            .on_request(id.to_string(), method.to_owned(), params.to_string());
    }
    fn on_state(&self, state: &hfa_gateway::ConnState) {
        match state {
            hfa_gateway::ConnState::Open => self.0.on_open(),
            hfa_gateway::ConnState::Closed { code, reason } => {
                self.0.on_closed(*code, reason.clone())
            }
        }
    }
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum GatewayException {
    #[error("connect failed: {msg}")]
    Connect { msg: String },
    #[error("connection closed")]
    Closed,
    #[error("timed out: {method}")]
    Timeout { method: String },
    #[error("rpc error {code}: {msg}")]
    Rpc {
        code: i64,
        msg: String,
        data: Option<String>,
    },
    #[error("bad json: {msg}")]
    BadJson { msg: String },
}

impl From<hfa_gateway::GatewayError> for GatewayException {
    fn from(e: hfa_gateway::GatewayError) -> Self {
        use hfa_gateway::GatewayError as G;
        match e {
            G::Connect(msg) => GatewayException::Connect { msg },
            G::Closed => GatewayException::Closed,
            G::Timeout(method) => GatewayException::Timeout { method },
            G::Rpc {
                code,
                message,
                data,
            } => GatewayException::Rpc {
                code,
                msg: message,
                data,
            },
            G::Protocol(msg) => GatewayException::BadJson { msg },
        }
    }
}

fn parse_json(s: &str) -> Result<serde_json::Value, GatewayException> {
    if s.is_empty() {
        return Ok(serde_json::Value::Object(Default::default()));
    }
    serde_json::from_str(s).map_err(|e| GatewayException::BadJson { msg: e.to_string() })
}

#[derive(uniffi::Object)]
pub struct GatewayConnection {
    client: Arc<hfa_gateway::Client>,
}

#[uniffi::export]
impl GatewayConnection {
    /// Open a WebSocket to `url` (ws:// or wss://). `headers` are `Name: value` strings.
    #[uniffi::constructor]
    pub fn connect(
        url: String,
        headers: Vec<String>,
        listener: Arc<dyn GatewayListener>,
    ) -> Result<Arc<Self>, GatewayException> {
        let mut opts = hfa_gateway::ConnectOptions::new(url);
        for h in headers {
            if let Some((k, v)) = h.split_once(':') {
                opts.headers
                    .push((k.trim().to_owned(), v.trim().to_owned()));
            }
        }
        let client = hfa_gateway::Client::connect(opts, Arc::new(GatewayBridge(listener)))?;
        Ok(Arc::new(GatewayConnection { client }))
    }

    /// Blocking request; returns the result as JSON text.
    pub fn call(
        &self,
        method: String,
        params_json: String,
        timeout_ms: u64,
    ) -> Result<String, GatewayException> {
        let params = parse_json(&params_json)?;
        Ok(self
            .client
            .call(
                &method,
                params,
                std::time::Duration::from_millis(timeout_ms),
            )?
            .to_string())
    }

    pub fn notify(&self, method: String, params_json: String) -> Result<(), GatewayException> {
        Ok(self.client.notify(&method, parse_json(&params_json)?)?)
    }

    pub fn respond(&self, id_json: String, result_json: String) -> Result<(), GatewayException> {
        Ok(self
            .client
            .respond(parse_json(&id_json)?, parse_json(&result_json)?)?)
    }

    pub fn respond_error(
        &self,
        id_json: String,
        code: i64,
        message: String,
    ) -> Result<(), GatewayException> {
        Ok(self
            .client
            .respond_error(parse_json(&id_json)?, code, &message)?)
    }

    pub fn is_closed(&self) -> bool {
        self.client.is_closed()
    }

    /// Close the socket (named to avoid UniFFI's generated `close()` destructor).
    pub fn disconnect(&self) {
        self.client.close();
    }
}

// ---------------------------------------------------------------- phone tools (MCP server for Hermes)

#[derive(Debug, Clone, uniffi::Record)]
pub struct PhoneToolSpec {
    pub name: String,
    pub description: String,
    /// JSON Schema of the arguments.
    pub input_schema_json: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PhoneToolResult {
    pub text: String,
    pub is_error: bool,
    pub image_base64: Option<String>,
    pub image_mime: Option<String>,
}

#[uniffi::export(with_foreign)]
pub trait PhoneToolHandler: Send + Sync {
    /// Runs on a server worker thread; may block.
    fn call(&self, name: String, arguments_json: String) -> PhoneToolResult;
}

struct PhoneBridge(Arc<dyn PhoneToolHandler>);

impl hfa_devmcp::ToolHandler for PhoneBridge {
    fn call(&self, name: &str, arguments_json: &str) -> hfa_devmcp::ToolOutput {
        let r = self.0.call(name.to_owned(), arguments_json.to_owned());
        hfa_devmcp::ToolOutput {
            text: r.text,
            is_error: r.is_error,
            image_base64: r.image_base64,
            image_mime: r.image_mime,
        }
    }
}

#[derive(uniffi::Object)]
pub struct PhoneToolServer {
    inner: std::sync::Mutex<Option<hfa_devmcp::DevMcpServer>>,
    port: u16,
}

#[uniffi::export]
impl PhoneToolServer {
    /// Serve `tools` at `http://127.0.0.1:<port>/mcp` for Hermes, guarded by `Bearer <token>`.
    #[uniffi::constructor]
    pub fn start(
        port: u16,
        token: String,
        tools: Vec<PhoneToolSpec>,
        handler: Arc<dyn PhoneToolHandler>,
    ) -> Result<Arc<Self>, HfaError> {
        let defs = tools
            .into_iter()
            .map(|t| hfa_devmcp::ToolDef {
                name: t.name,
                description: t.description,
                input_schema: t.input_schema_json,
            })
            .collect();
        let s =
            hfa_devmcp::DevMcpServer::start(port, token, defs, Arc::new(PhoneBridge(handler)), 4)
                .map_err(|e| HfaError::Io { msg: e.to_string() })?;
        let port = s.port();
        Ok(Arc::new(PhoneToolServer {
            inner: std::sync::Mutex::new(Some(s)),
            port,
        }))
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    pub fn shutdown(&self) {
        if let Some(s) = self.inner.lock().unwrap().take() {
            s.stop();
        }
    }
}

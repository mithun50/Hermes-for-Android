//! Keeps the Hermes processes alive.
//!
//! Each service gets its own thread that spawns the process in a new process
//! group, streams its output to a rotating log, waits for its health URL, and
//! restarts it with exponential backoff. Too many crashes in a short window
//! trips a breaker (state `Failed`) instead of looping forever.

use std::collections::{HashMap, VecDeque};
use std::fs::{self, File, OpenOptions};
use std::io::{BufRead, BufReader, Write};
use std::os::unix::process::{CommandExt, ExitStatusExt};
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use crate::proot::HostCommand;

#[derive(Debug, Clone, PartialEq, Eq)]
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

pub trait Listener: Send + Sync {
    fn on_state(&self, service: &str, state: &ServiceState);
    fn on_log(&self, service: &str, line: &str);
}

#[derive(Debug, Clone)]
pub struct Policy {
    pub base_backoff: Duration,
    pub max_backoff: Duration,
    /// Crashes are counted within this sliding window...
    pub crash_window: Duration,
    /// ...and this many trips the breaker.
    pub max_crashes: usize,
    /// Running this long clears the backoff level.
    pub stable_after: Duration,
    pub health_interval: Duration,
    /// No healthy response within this long after spawn counts as a crash.
    pub startup_timeout: Duration,
    pub stop_grace: Duration,
    pub log_max_bytes: u64,
}

impl Default for Policy {
    fn default() -> Self {
        Policy {
            base_backoff: Duration::from_secs(1),
            max_backoff: Duration::from_secs(30),
            crash_window: Duration::from_secs(180),
            max_crashes: 6,
            stable_after: Duration::from_secs(60),
            health_interval: Duration::from_secs(1),
            startup_timeout: Duration::from_secs(180),
            stop_grace: Duration::from_secs(6),
            log_max_bytes: 2 * 1024 * 1024,
        }
    }
}

#[derive(Debug, Clone)]
pub struct ServiceSpec {
    pub name: String,
    pub command: HostCommand,
    pub health_url: Option<String>,
    pub log_path: PathBuf,
}

/// Rotating log file + in-memory tail.
struct LogSink {
    path: PathBuf,
    file: Option<File>,
    written: u64,
    max: u64,
    tail: VecDeque<String>,
}

const TAIL_LINES: usize = 500;

impl LogSink {
    fn new(path: PathBuf, max: u64) -> Self {
        if let Some(p) = path.parent() {
            let _ = fs::create_dir_all(p);
        }
        let file = OpenOptions::new()
            .create(true)
            .append(true)
            .open(&path)
            .ok();
        let written = fs::metadata(&path).map(|m| m.len()).unwrap_or(0);
        LogSink {
            path,
            file,
            written,
            max,
            tail: VecDeque::with_capacity(TAIL_LINES),
        }
    }

    fn line(&mut self, line: &str) {
        if self.tail.len() == TAIL_LINES {
            self.tail.pop_front();
        }
        self.tail.push_back(line.to_owned());
        if self.written > self.max {
            let mut rotated = self.path.as_os_str().to_owned();
            rotated.push(".1");
            let _ = fs::rename(&self.path, rotated);
            self.file = File::create(&self.path).ok();
            self.written = 0;
        }
        if let Some(f) = &mut self.file
            && writeln!(f, "{line}").is_ok()
        {
            self.written += line.len() as u64 + 1;
        }
    }
}

struct Shared {
    state: Mutex<ServiceState>,
    stop: AtomicBool,
    pid: AtomicI32,
    sigkills: AtomicU32,
    log: Mutex<LogSink>,
}

struct Handle {
    shared: Arc<Shared>,
    thread: Option<JoinHandle<()>>,
}

pub struct Supervisor {
    policy: Policy,
    listener: Arc<dyn Listener>,
    services: Mutex<HashMap<String, Handle>>,
}

fn describe(status: std::process::ExitStatus) -> String {
    match (status.code(), status.signal()) {
        (Some(c), _) => format!("exit code {c}"),
        (None, Some(s)) => format!("killed by signal {s}"),
        _ => "unknown exit".into(),
    }
}

fn health_ok(agent: &ureq::Agent, url: &str) -> bool {
    agent
        .get(url)
        .call()
        .map(|r| r.status().is_success())
        .unwrap_or(false)
}

fn kill_group(pid: i32, sig: i32) {
    if pid > 0 {
        // SAFETY: plain syscall; negative pid targets the process group we created.
        unsafe {
            libc::kill(-pid, sig);
        }
    }
}

/// Sleep in small steps so a stop request is noticed quickly. Returns true if stopped.
fn interruptible_sleep(d: Duration, stop: &AtomicBool) -> bool {
    let end = Instant::now() + d;
    while Instant::now() < end {
        if stop.load(Ordering::Relaxed) {
            return true;
        }
        std::thread::sleep(Duration::from_millis(50).min(end - Instant::now()));
    }
    stop.load(Ordering::Relaxed)
}

impl Supervisor {
    pub fn new(policy: Policy, listener: Arc<dyn Listener>) -> Self {
        Supervisor {
            policy,
            listener,
            services: Mutex::new(HashMap::new()),
        }
    }

    /// Start (or restart) a service.
    pub fn start(&self, spec: ServiceSpec) {
        self.stop(&spec.name);
        let shared = Arc::new(Shared {
            state: Mutex::new(ServiceState::Stopped),
            stop: AtomicBool::new(false),
            pid: AtomicI32::new(0),
            sigkills: AtomicU32::new(0),
            log: Mutex::new(LogSink::new(
                spec.log_path.clone(),
                self.policy.log_max_bytes,
            )),
        });
        let name = spec.name.clone();
        let policy = self.policy.clone();
        let listener = self.listener.clone();
        let sh = shared.clone();
        let thread = std::thread::Builder::new()
            .name(format!("sup-{name}"))
            .spawn(move || run_loop(spec, policy, listener, sh))
            .expect("spawn supervisor thread");
        self.services.lock().unwrap().insert(
            name,
            Handle {
                shared,
                thread: Some(thread),
            },
        );
    }

    /// Stop a service (SIGTERM to its group, SIGKILL after the grace period) and wait.
    pub fn stop(&self, name: &str) {
        let handle = self.services.lock().unwrap().remove(name);
        if let Some(mut h) = handle {
            h.shared.stop.store(true, Ordering::SeqCst);
            if let Some(t) = h.thread.take() {
                let _ = t.join();
            }
        }
    }

    pub fn stop_all(&self) {
        let names: Vec<String> = self.services.lock().unwrap().keys().cloned().collect();
        // Signal all first so they shut down in parallel.
        for h in self.services.lock().unwrap().values() {
            h.shared.stop.store(true, Ordering::SeqCst);
        }
        for n in names {
            self.stop(&n);
        }
    }

    pub fn state(&self, name: &str) -> ServiceState {
        self.services
            .lock()
            .unwrap()
            .get(name)
            .map(|h| h.shared.state.lock().unwrap().clone())
            .unwrap_or(ServiceState::Stopped)
    }

    /// Times the process died from SIGKILL it didn't ask for (Android's phantom process killer, OOM).
    pub fn sigkill_count(&self, name: &str) -> u32 {
        self.services
            .lock()
            .unwrap()
            .get(name)
            .map(|h| h.shared.sigkills.load(Ordering::Relaxed))
            .unwrap_or(0)
    }

    pub fn tail(&self, name: &str, n: usize) -> Vec<String> {
        self.services
            .lock()
            .unwrap()
            .get(name)
            .map(|h| {
                let log = h.shared.log.lock().unwrap();
                let skip = log.tail.len().saturating_sub(n);
                log.tail.iter().skip(skip).cloned().collect()
            })
            .unwrap_or_default()
    }
}

impl Drop for Supervisor {
    fn drop(&mut self) {
        self.stop_all();
    }
}

fn set_state(name: &str, sh: &Shared, listener: &dyn Listener, st: ServiceState) {
    *sh.state.lock().unwrap() = st.clone();
    listener.on_state(name, &st);
}

fn spawn(spec: &ServiceSpec) -> std::io::Result<Child> {
    let mut cmd = Command::new(&spec.command.program);
    cmd.args(&spec.command.args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .process_group(0);
    for (k, v) in &spec.command.env {
        cmd.env(k, v);
    }
    cmd.spawn()
}

fn pump(
    name: String,
    stream: impl std::io::Read + Send + 'static,
    sh: Arc<Shared>,
    listener: Arc<dyn Listener>,
) {
    std::thread::spawn(move || {
        let reader = BufReader::new(stream);
        for line in reader.split(b'\n').map_while(Result::ok) {
            let line = String::from_utf8_lossy(&line);
            let line = line.trim_end_matches('\r');
            sh.log.lock().unwrap().line(line);
            listener.on_log(&name, line);
        }
    });
}

fn run_loop(spec: ServiceSpec, policy: Policy, listener: Arc<dyn Listener>, sh: Arc<Shared>) {
    let name = spec.name.as_str();
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .http_status_as_error(false)
        .timeout_global(Some(Duration::from_secs(2)))
        .build()
        .into();
    let mut crashes: VecDeque<Instant> = VecDeque::new();
    let mut level: u32 = 0;

    loop {
        if sh.stop.load(Ordering::SeqCst) {
            break;
        }
        let mut child = match spawn(&spec) {
            Ok(c) => c,
            Err(e) => {
                set_state(
                    name,
                    &sh,
                    &*listener,
                    ServiceState::Failed {
                        reason: format!("spawn failed: {e}"),
                    },
                );
                return;
            }
        };
        let pid = child.id() as i32;
        sh.pid.store(pid, Ordering::SeqCst);
        if let Some(out) = child.stdout.take() {
            pump(spec.name.clone(), out, sh.clone(), listener.clone());
        }
        if let Some(err) = child.stderr.take() {
            pump(spec.name.clone(), err, sh.clone(), listener.clone());
        }
        let started = Instant::now();
        let mut healthy = spec.health_url.is_none();
        set_state(
            name,
            &sh,
            &*listener,
            if healthy {
                ServiceState::Running { pid }
            } else {
                ServiceState::Starting { pid }
            },
        );

        let mut last_health = Instant::now() - policy.health_interval;
        let mut term_sent: Option<Instant> = None;
        let mut startup_killed = false;
        let status = loop {
            match child.try_wait() {
                Ok(Some(s)) => break Some(s),
                Ok(None) => {}
                Err(_) => break None,
            }
            if sh.stop.load(Ordering::SeqCst) {
                match term_sent {
                    None => {
                        kill_group(pid, libc::SIGTERM);
                        term_sent = Some(Instant::now());
                    }
                    Some(t) if t.elapsed() > policy.stop_grace => kill_group(pid, libc::SIGKILL),
                    _ => {}
                }
            } else if !healthy && last_health.elapsed() >= policy.health_interval {
                last_health = Instant::now();
                if health_ok(&agent, spec.health_url.as_deref().unwrap()) {
                    healthy = true;
                    set_state(name, &sh, &*listener, ServiceState::Running { pid });
                } else if started.elapsed() > policy.startup_timeout {
                    sh.log
                        .lock()
                        .unwrap()
                        .line("[supervisor] startup timed out; killing");
                    startup_killed = true;
                    kill_group(pid, libc::SIGKILL);
                }
            }
            std::thread::sleep(Duration::from_millis(100));
        };
        // Reap anything left in the group (e.g. proot's tracees).
        kill_group(pid, libc::SIGKILL);
        sh.pid.store(0, Ordering::SeqCst);

        if sh.stop.load(Ordering::SeqCst) {
            break;
        }

        let exit = status.map(describe).unwrap_or_else(|| "wait failed".into());
        if status.and_then(|s| s.signal()) == Some(libc::SIGKILL) && !startup_killed {
            sh.sigkills.fetch_add(1, Ordering::Relaxed);
        }
        sh.log
            .lock()
            .unwrap()
            .line(&format!("[supervisor] {name} exited: {exit}"));

        if started.elapsed() >= policy.stable_after {
            level = 0;
        }
        let now = Instant::now();
        crashes.push_back(now);
        while crashes
            .front()
            .is_some_and(|t| now.duration_since(*t) > policy.crash_window)
        {
            crashes.pop_front();
        }
        if crashes.len() >= policy.max_crashes {
            set_state(
                name,
                &sh,
                &*listener,
                ServiceState::Failed {
                    reason: format!(
                        "crashed {} times in {:?}; last: {exit}",
                        crashes.len(),
                        policy.crash_window
                    ),
                },
            );
            return;
        }
        level += 1;
        let delay = (policy.base_backoff * 2u32.saturating_pow(level - 1)).min(policy.max_backoff);
        set_state(
            name,
            &sh,
            &*listener,
            ServiceState::Backoff {
                attempt: level,
                retry_in_ms: delay.as_millis() as u64,
                last_exit: exit,
            },
        );
        if interruptible_sleep(delay, &sh.stop) {
            break;
        }
    }
    set_state(name, &sh, &*listener, ServiceState::Stopped);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Default)]
    struct Rec {
        states: Mutex<Vec<ServiceState>>,
        logs: Mutex<Vec<String>>,
    }
    impl Listener for Rec {
        fn on_state(&self, _: &str, s: &ServiceState) {
            self.states.lock().unwrap().push(s.clone());
        }
        fn on_log(&self, _: &str, l: &str) {
            self.logs.lock().unwrap().push(l.to_owned());
        }
    }

    fn sh(script: &str, log: PathBuf) -> ServiceSpec {
        ServiceSpec {
            name: "t".into(),
            command: HostCommand {
                program: "/bin/sh".into(),
                args: vec!["-c".into(), script.into()],
                env: vec![],
            },
            health_url: None,
            log_path: log,
        }
    }

    fn fast() -> Policy {
        Policy {
            base_backoff: Duration::from_millis(50),
            max_backoff: Duration::from_millis(200),
            crash_window: Duration::from_secs(10),
            max_crashes: 3,
            stable_after: Duration::from_secs(5),
            health_interval: Duration::from_millis(100),
            startup_timeout: Duration::from_secs(5),
            stop_grace: Duration::from_millis(500),
            log_max_bytes: 1 << 20,
        }
    }

    fn wait_for(cond: impl Fn() -> bool) {
        let end = Instant::now() + Duration::from_secs(10);
        while !cond() {
            assert!(Instant::now() < end, "timed out");
            std::thread::sleep(Duration::from_millis(20));
        }
    }

    #[test]
    fn crash_loop_trips_breaker_and_logs() {
        let tmp = tempfile::tempdir().unwrap();
        let rec = Arc::new(Rec::default());
        let sup = Supervisor::new(fast(), rec.clone());
        sup.start(sh("echo hello; exit 3", tmp.path().join("t.log")));
        wait_for(|| matches!(sup.state("t"), ServiceState::Failed { .. }));
        let states = rec.states.lock().unwrap().clone();
        assert_eq!(
            states
                .iter()
                .filter(|s| matches!(s, ServiceState::Backoff { .. }))
                .count(),
            2
        );
        assert!(
            matches!(states.last(), Some(ServiceState::Failed { reason }) if reason.contains("exit code 3"))
        );
        wait_for(|| rec.logs.lock().unwrap().iter().any(|l| l == "hello"));
        assert!(
            fs::read_to_string(tmp.path().join("t.log"))
                .unwrap()
                .contains("hello")
        );
    }

    #[test]
    fn stop_terminates_whole_group() {
        let tmp = tempfile::tempdir().unwrap();
        let rec = Arc::new(Rec::default());
        let sup = Supervisor::new(fast(), rec.clone());
        let marker = tmp.path().join("child.pid");
        // A grandchild that ignores nothing: it must die with the group.
        sup.start(sh(
            &format!("sleep 60 & echo $! > {}; wait", marker.display()),
            tmp.path().join("l"),
        ));
        wait_for(|| marker.exists() && !fs::read_to_string(&marker).unwrap().trim().is_empty());
        let gpid: i32 = fs::read_to_string(&marker).unwrap().trim().parse().unwrap();
        sup.stop("t");
        assert_eq!(sup.state("t"), ServiceState::Stopped);
        std::thread::sleep(Duration::from_millis(200));
        // SAFETY: probing with signal 0.
        let alive = unsafe { libc::kill(gpid, 0) } == 0;
        assert!(!alive, "grandchild survived stop");
    }

    #[test]
    fn external_sigkill_is_counted_and_restarted() {
        let tmp = tempfile::tempdir().unwrap();
        let rec = Arc::new(Rec::default());
        let sup = Supervisor::new(fast(), rec.clone());
        sup.start(sh("exec sleep 60", tmp.path().join("l")));
        wait_for(|| matches!(sup.state("t"), ServiceState::Running { .. }));
        let ServiceState::Running { pid } = sup.state("t") else {
            unreachable!()
        };
        // SAFETY: killing our own test child.
        unsafe { libc::kill(pid, libc::SIGKILL) };
        wait_for(|| sup.sigkill_count("t") == 1);
        wait_for(|| matches!(sup.state("t"), ServiceState::Running { pid: p } if p != pid));
        sup.stop_all();
    }

    #[test]
    fn waits_for_health_before_running() {
        let server = tiny_http::Server::http("127.0.0.1:0").unwrap();
        let addr = server.server_addr().to_ip().unwrap();
        let ready = Arc::new(AtomicBool::new(false));
        let r2 = ready.clone();
        std::thread::spawn(move || {
            for req in server.incoming_requests() {
                let code = if r2.load(Ordering::SeqCst) { 200 } else { 503 };
                let _ = req.respond(tiny_http::Response::empty(code));
            }
        });
        let tmp = tempfile::tempdir().unwrap();
        let rec = Arc::new(Rec::default());
        let sup = Supervisor::new(fast(), rec.clone());
        let mut spec = sh("exec sleep 60", tmp.path().join("l"));
        spec.health_url = Some(format!("http://{addr}/health"));
        sup.start(spec);
        wait_for(|| matches!(sup.state("t"), ServiceState::Starting { .. }));
        std::thread::sleep(Duration::from_millis(300));
        assert!(matches!(sup.state("t"), ServiceState::Starting { .. }));
        ready.store(true, Ordering::SeqCst);
        wait_for(|| matches!(sup.state("t"), ServiceState::Running { .. }));
    }
}

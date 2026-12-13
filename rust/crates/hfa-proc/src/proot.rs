//! Builds the proot command line for running things inside the Hermes rootfs.
//!
//! On-device layout (all under the app's `filesDir`):
//! ```text
//! runtime/base/      Debian rootfs layer        -> /
//! runtime/hermes/    Python + Hermes venv layer -> /opt/hermes
//! home/              persistent user data       -> /root   (holds ~/.hermes)
//! tmp/               proot + guest temp         -> /tmp, /dev/shm
//! fakeproc/          stand-ins for unreadable /proc files
//! ```
//! Layers can be replaced atomically without touching `home/`.

use std::ffi::OsString;
use std::path::{Path, PathBuf};

/// Guest paths for the fake /proc entries proot-distro also provides.
pub const FAKE_PROC: &[&str] = &[
    "loadavg",
    "stat",
    "uptime",
    "version",
    "vmstat",
    "sys/kernel/cap_last_cap",
    "sys/fs/inotify/max_user_watches",
];

pub const GUEST_PATH: &str = "/opt/hermes/venv/bin:/opt/hermes/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";

#[derive(Debug, Clone)]
pub struct Layout {
    /// The app's `filesDir`.
    pub files_dir: PathBuf,
    /// `applicationInfo.nativeLibraryDir` (holds libproot.so etc.).
    pub native_lib_dir: PathBuf,
    /// Optional host dir exposed as /root/shared (app-specific external storage).
    pub shared_dir: Option<PathBuf>,
}

impl Layout {
    pub fn runtime(&self) -> PathBuf {
        self.files_dir.join("runtime")
    }
    pub fn base(&self) -> PathBuf {
        self.runtime().join("base")
    }
    pub fn hermes(&self) -> PathBuf {
        self.runtime().join("hermes")
    }
    pub fn home(&self) -> PathBuf {
        self.files_dir.join("home")
    }
    pub fn tmp(&self) -> PathBuf {
        self.files_dir.join("tmp")
    }
    pub fn fakeproc(&self) -> PathBuf {
        self.files_dir.join("fakeproc")
    }
    /// Writable dir holding the `libtalloc.so.2` soname link.
    pub fn libdir(&self) -> PathBuf {
        self.files_dir.join("lib")
    }
    pub fn logs(&self) -> PathBuf {
        self.files_dir.join("logs")
    }
    pub fn downloads(&self) -> PathBuf {
        self.files_dir.join("downloads")
    }
    /// Present when proot's seccomp acceleration must stay off on this device.
    pub fn no_seccomp_marker(&self) -> PathBuf {
        self.files_dir.join("no-seccomp")
    }
    pub fn proot_bin(&self) -> PathBuf {
        self.native_lib_dir.join("libproot.so")
    }
    pub fn proot_loader(&self) -> PathBuf {
        self.native_lib_dir.join("libproot-loader.so")
    }
    /// Hermes data dir as seen from the host.
    pub fn hermes_home_host(&self) -> PathBuf {
        self.home().join(".hermes")
    }
}

/// A fully resolved host command: program, args, extra env vars.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HostCommand {
    pub program: PathBuf,
    pub args: Vec<OsString>,
    pub env: Vec<(String, OsString)>,
}

fn bind(args: &mut Vec<OsString>, host: impl AsRef<Path>, guest: &str) {
    let mut s = OsString::from(host.as_ref());
    s.push(":");
    s.push(guest);
    args.push("-b".into());
    args.push(s);
}

fn readable(p: &Path) -> bool {
    std::fs::File::open(p).is_ok()
}

#[derive(Debug, Clone, Default)]
pub struct GuestOptions {
    pub workdir: Option<String>,
    pub term: Option<String>,
    /// Extra guest env vars (after `env -i`).
    pub env: Vec<(String, String)>,
}

/// Build the proot invocation that runs `guest_argv` inside the rootfs.
pub fn command(layout: &Layout, guest_argv: &[&str], opts: &GuestOptions) -> HostCommand {
    let mut a: Vec<OsString> = vec![
        "--kill-on-exit".into(),
        "--link2symlink".into(),
        "-0".into(),
        "-L".into(),
        "--sysvipc".into(),
        "-r".into(),
        layout.base().into(),
    ];
    for d in ["/dev", "/proc", "/sys"] {
        a.push("-b".into());
        a.push(d.into());
    }
    bind(&mut a, "/dev/urandom", "/dev/random");
    bind(&mut a, "/proc/self/fd", "/dev/fd");
    bind(&mut a, "/proc/self/fd/0", "/dev/stdin");
    bind(&mut a, "/proc/self/fd/1", "/dev/stdout");
    bind(&mut a, "/proc/self/fd/2", "/dev/stderr");
    bind(&mut a, layout.tmp(), "/dev/shm");
    bind(&mut a, layout.tmp(), "/tmp");
    bind(&mut a, layout.hermes(), "/opt/hermes");
    bind(&mut a, layout.home(), "/root");
    if let Some(shared) = &layout.shared_dir {
        bind(&mut a, shared, "/root/shared");
    }
    for rel in FAKE_PROC {
        let real = Path::new("/proc").join(rel);
        let fake = layout.fakeproc().join(rel);
        if !readable(&real) && fake.exists() {
            bind(&mut a, &fake, real.to_str().unwrap_or_default());
        }
    }
    a.push("-w".into());
    a.push(
        opts.workdir
            .clone()
            .unwrap_or_else(|| "/root".into())
            .into(),
    );

    a.push("/usr/bin/env".into());
    a.push("-i".into());
    let mut guest_env: Vec<(String, String)> = vec![
        ("HOME".into(), "/root".into()),
        ("USER".into(), "root".into()),
        ("LOGNAME".into(), "root".into()),
        ("SHELL".into(), "/bin/bash".into()),
        ("PATH".into(), GUEST_PATH.into()),
        ("LANG".into(), "C.UTF-8".into()),
        ("TMPDIR".into(), "/tmp".into()),
        (
            "TERM".into(),
            opts.term.clone().unwrap_or_else(|| "xterm-256color".into()),
        ),
        ("HERMES_HOME".into(), "/root/.hermes".into()),
        ("PYTHONDONTWRITEBYTECODE".into(), "1".into()),
    ];
    for (k, v) in &opts.env {
        guest_env.retain(|(ek, _)| ek != k);
        guest_env.push((k.clone(), v.clone()));
    }
    for (k, v) in guest_env {
        a.push(format!("{k}={v}").into());
    }
    a.extend(guest_argv.iter().map(OsString::from));

    let mut env: Vec<(String, OsString)> = vec![
        ("PROOT_TMP_DIR".into(), layout.tmp().into()),
        ("PROOT_LOADER".into(), layout.proot_loader().into()),
        ("LD_LIBRARY_PATH".into(), {
            let mut s = OsString::from(layout.libdir());
            s.push(":");
            s.push(&layout.native_lib_dir);
            s
        }),
    ];
    // Seccomp acceleration makes proot noticeably faster, but crashes on some vendor kernels.
    // The app turns it off for good on this phone (by creating the marker) if Hermes fails to
    // come up with it on.
    if layout.no_seccomp_marker().exists() {
        env.push(("PROOT_NO_SECCOMP".into(), "1".into()));
    }
    HostCommand {
        program: layout.proot_bin(),
        args: a,
        env,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_expected_shape() {
        let l = Layout {
            files_dir: "/data/user/0/app/files".into(),
            native_lib_dir: "/data/app/x/lib/arm64".into(),
            shared_dir: None,
        };
        let c = command(
            &l,
            &["hermes", "gateway", "run"],
            &GuestOptions {
                env: vec![("TERM".into(), "dumb".into())],
                ..Default::default()
            },
        );
        assert_eq!(c.program, Path::new("/data/app/x/lib/arm64/libproot.so"));
        let args: Vec<String> = c
            .args
            .iter()
            .map(|s| s.to_string_lossy().into_owned())
            .collect();
        let r = args.iter().position(|a| a == "-r").unwrap();
        assert_eq!(args[r + 1], "/data/user/0/app/files/runtime/base");
        assert!(args.contains(&"/data/user/0/app/files/home:/root".to_string()));
        assert!(args.contains(&"/data/user/0/app/files/runtime/hermes:/opt/hermes".to_string()));
        assert!(args.contains(&"TERM=dumb".to_string()));
        assert_eq!(args.iter().filter(|a| a.starts_with("TERM=")).count(), 1);
        assert_eq!(&args[args.len() - 3..], ["hermes", "gateway", "run"]);
        assert!(c.env.iter().any(|(k, _)| k == "PROOT_LOADER"));
    }

    #[test]
    fn seccomp_on_unless_marker() {
        let dir = tempfile::tempdir().unwrap();
        let l = Layout {
            files_dir: dir.path().into(),
            native_lib_dir: "/lib".into(),
            shared_dir: None,
        };
        let off = |c: &HostCommand| c.env.iter().any(|(k, _)| k == "PROOT_NO_SECCOMP");
        assert!(!off(&command(&l, &["true"], &GuestOptions::default())));
        std::fs::write(l.no_seccomp_marker(), b"").unwrap();
        assert!(off(&command(&l, &["true"], &GuestOptions::default())));
    }
}

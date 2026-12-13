//! Streaming `.tar.zst` extraction for rootfs layers.
//!
//! Guarantees:
//! * no entry is written outside `dest` (absolute paths, `..`, and writes
//!   through symlinks are rejected);
//! * setuid/setgid bits are stripped;
//! * hardlinks become real hardlinks when the filesystem allows it, otherwise
//!   copies (Android app storage often refuses `link(2)`);
//! * device nodes and FIFOs are skipped (proot binds the host `/dev`);
//! * [`install_layer`] extracts into a staging dir and swaps it in atomically,
//!   keeping the previous version as `<name>.prev` for rollback.

use std::fs::{self, File};
use std::io::{self, BufReader, Read};
use std::os::unix::fs::{PermissionsExt, symlink};
use std::path::{Component, Path, PathBuf};

use tar::EntryType;

#[derive(Debug, thiserror::Error)]
pub enum UnpackError {
    #[error("io error at {path}: {source}")]
    Io { path: PathBuf, source: io::Error },
    #[error("unsafe path in archive: {0}")]
    UnsafePath(String),
    #[error("write through symlink refused: {0}")]
    ThroughSymlink(String),
    #[error("archive error: {0}")]
    Archive(io::Error),
}

fn io_at(path: &Path) -> impl FnOnce(io::Error) -> UnpackError + '_ {
    move |source| UnpackError::Io {
        path: path.to_path_buf(),
        source,
    }
}

/// Progress callback: (compressed bytes consumed, entries written).
pub trait Progress {
    fn on_progress(&mut self, compressed_bytes: u64, entries: u64);
}

impl<F: FnMut(u64, u64)> Progress for F {
    fn on_progress(&mut self, compressed_bytes: u64, entries: u64) {
        self(compressed_bytes, entries)
    }
}

/// Counts bytes pulled from the compressed stream.
struct CountingReader<R> {
    inner: R,
    count: std::rc::Rc<std::cell::Cell<u64>>,
}

impl<R: Read> Read for CountingReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let n = self.inner.read(buf)?;
        self.count.set(self.count.get() + n as u64);
        Ok(n)
    }
}

/// Normalise an archive path into a safe relative path.
fn sanitize(raw: &Path) -> Result<Option<PathBuf>, UnpackError> {
    let mut out = PathBuf::new();
    for c in raw.components() {
        match c {
            Component::Normal(p) => out.push(p),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(UnpackError::UnsafePath(raw.display().to_string()));
            }
        }
    }
    Ok(if out.as_os_str().is_empty() {
        None
    } else {
        Some(out)
    })
}

/// Ensure no existing ancestor of `rel` inside `dest` is a symlink, so a
/// write can never be redirected outside `dest`.
fn check_ancestors(dest: &Path, rel: &Path) -> Result<(), UnpackError> {
    let mut cur = dest.to_path_buf();
    let comps: Vec<_> = rel.components().collect();
    for c in &comps[..comps.len().saturating_sub(1)] {
        cur.push(c);
        match fs::symlink_metadata(&cur) {
            Ok(m) if m.file_type().is_symlink() => {
                return Err(UnpackError::ThroughSymlink(rel.display().to_string()));
            }
            Ok(_) => {}
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(()),
            Err(e) => {
                return Err(UnpackError::Io {
                    path: cur,
                    source: e,
                });
            }
        }
    }
    Ok(())
}

fn remove_existing(path: &Path) -> Result<(), UnpackError> {
    match fs::symlink_metadata(path) {
        Ok(m) if m.is_dir() => fs::remove_dir_all(path).map_err(io_at(path)),
        Ok(_) => fs::remove_file(path).map_err(io_at(path)),
        Err(_) => Ok(()),
    }
}

fn safe_mode(mode: u32) -> u32 {
    // Drop setuid/setgid; keep sticky + rwx bits.
    mode & 0o1777
}

/// Extract a zstd-compressed tar stream into `dest` (created if missing).
/// Returns the number of entries written.
pub fn unpack_tar_zst<R: Read>(
    reader: R,
    dest: &Path,
    progress: &mut dyn Progress,
) -> Result<u64, UnpackError> {
    fs::create_dir_all(dest).map_err(io_at(dest))?;
    let counter = std::rc::Rc::new(std::cell::Cell::new(0u64));
    let counting = CountingReader {
        inner: reader,
        count: counter.clone(),
    };
    let decoder = zstd::stream::read::Decoder::new(counting).map_err(UnpackError::Archive)?;
    let mut archive = tar::Archive::new(decoder);

    let mut dir_modes: Vec<(PathBuf, u32)> = Vec::new();
    let mut entries_written = 0u64;

    for entry in archive.entries().map_err(UnpackError::Archive)? {
        let mut entry = entry.map_err(UnpackError::Archive)?;
        let raw = entry.path().map_err(UnpackError::Archive)?.into_owned();
        let Some(rel) = sanitize(&raw)? else { continue };
        check_ancestors(dest, &rel)?;
        let target = dest.join(&rel);
        let mode = entry.header().mode().unwrap_or(0o644);

        match entry.header().entry_type() {
            EntryType::Directory => {
                if fs::symlink_metadata(&target)
                    .map(|m| !m.is_dir())
                    .unwrap_or(false)
                {
                    remove_existing(&target)?;
                }
                fs::create_dir_all(&target).map_err(io_at(&target))?;
                // Make sure we can write into it during extraction; apply real mode at the end.
                fs::set_permissions(&target, fs::Permissions::from_mode(0o755))
                    .map_err(io_at(&target))?;
                dir_modes.push((target, safe_mode(mode)));
            }
            EntryType::Regular | EntryType::Continuous => {
                if let Some(parent) = target.parent() {
                    fs::create_dir_all(parent).map_err(io_at(parent))?;
                }
                remove_existing(&target)?;
                let mut f = File::create(&target).map_err(io_at(&target))?;
                io::copy(&mut entry, &mut f).map_err(io_at(&target))?;
                drop(f);
                fs::set_permissions(&target, fs::Permissions::from_mode(safe_mode(mode)))
                    .map_err(io_at(&target))?;
            }
            EntryType::Symlink => {
                let link = entry
                    .link_name()
                    .map_err(UnpackError::Archive)?
                    .ok_or_else(|| {
                        UnpackError::UnsafePath(format!("{} has no link target", rel.display()))
                    })?
                    .into_owned();
                if let Some(parent) = target.parent() {
                    fs::create_dir_all(parent).map_err(io_at(parent))?;
                }
                remove_existing(&target)?;
                // Symlink targets may be absolute: they resolve inside the guest under proot.
                symlink(&link, &target).map_err(io_at(&target))?;
            }
            EntryType::Link => {
                let link = entry
                    .link_name()
                    .map_err(UnpackError::Archive)?
                    .ok_or_else(|| {
                        UnpackError::UnsafePath(format!("{} has no link target", rel.display()))
                    })?
                    .into_owned();
                let Some(src_rel) = sanitize(&link)? else {
                    return Err(UnpackError::UnsafePath(link.display().to_string()));
                };
                check_ancestors(dest, &src_rel)?;
                let src = dest.join(&src_rel);
                if let Some(parent) = target.parent() {
                    fs::create_dir_all(parent).map_err(io_at(parent))?;
                }
                remove_existing(&target)?;
                if fs::hard_link(&src, &target).is_err() {
                    fs::copy(&src, &target).map_err(io_at(&target))?;
                }
            }
            // Devices, FIFOs, GNU long-name headers etc.: nothing to write.
            _ => continue,
        }
        entries_written += 1;
        if entries_written.is_multiple_of(256) {
            progress.on_progress(counter.get(), entries_written);
        }
    }

    // Apply directory modes deepest-first so restrictive parents don't block children.
    dir_modes.sort_by_key(|d| std::cmp::Reverse(d.0.components().count()));
    for (dir, mode) in dir_modes {
        // Keep owner rwx so we can update/remove the layer later.
        let mode = mode | 0o700;
        fs::set_permissions(&dir, fs::Permissions::from_mode(mode)).map_err(io_at(&dir))?;
    }
    progress.on_progress(counter.get(), entries_written);
    Ok(entries_written)
}

/// Make everything under `path` owner-writable, then delete it.
pub fn force_remove(path: &Path) -> Result<(), UnpackError> {
    if fs::symlink_metadata(path).is_err() {
        return Ok(());
    }
    fn chmod_tree(p: &Path) {
        if fs::symlink_metadata(p).is_ok_and(|m| m.is_dir()) {
            let _ = fs::set_permissions(p, fs::Permissions::from_mode(0o700));
            if let Ok(rd) = fs::read_dir(p) {
                for e in rd.flatten() {
                    chmod_tree(&e.path());
                }
            }
        }
    }
    chmod_tree(path);
    remove_existing(path)
}

/// Extract `archive` into `root/<name>` atomically.
///
/// The new tree is built in `root/.staging-<name>`; on success the current
/// `root/<name>` (if any) becomes `root/<name>.prev` and staging is renamed in.
pub fn install_layer(
    archive: &Path,
    root: &Path,
    name: &str,
    progress: &mut dyn Progress,
) -> Result<u64, UnpackError> {
    fs::create_dir_all(root).map_err(io_at(root))?;
    let staging = root.join(format!(".staging-{name}"));
    let live = root.join(name);
    let prev = root.join(format!("{name}.prev"));

    force_remove(&staging)?;
    let file = File::open(archive).map_err(io_at(archive))?;
    let n = match unpack_tar_zst(BufReader::with_capacity(1 << 20, file), &staging, progress) {
        Ok(n) => n,
        Err(e) => {
            let _ = force_remove(&staging);
            return Err(e);
        }
    };

    force_remove(&prev)?;
    if live.exists() {
        fs::rename(&live, &prev).map_err(io_at(&live))?;
    }
    if let Err(e) = fs::rename(&staging, &live) {
        // Put the old one back.
        if prev.exists() {
            let _ = fs::rename(&prev, &live);
        }
        return Err(UnpackError::Io {
            path: live,
            source: e,
        });
    }
    Ok(n)
}

/// Swap `root/<name>.prev` back into place. Returns false if there is nothing to roll back to.
pub fn rollback_layer(root: &Path, name: &str) -> Result<bool, UnpackError> {
    let live = root.join(name);
    let prev = root.join(format!("{name}.prev"));
    if !prev.exists() {
        return Ok(false);
    }
    let broken = root.join(format!(".broken-{name}"));
    force_remove(&broken)?;
    if live.exists() {
        fs::rename(&live, &broken).map_err(io_at(&live))?;
    }
    fs::rename(&prev, &live).map_err(io_at(&prev))?;
    force_remove(&broken)?;
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn build(f: impl FnOnce(&mut tar::Builder<Vec<u8>>)) -> Vec<u8> {
        let mut b = tar::Builder::new(Vec::new());
        f(&mut b);
        let tar = b.into_inner().unwrap();
        zstd::encode_all(Cursor::new(tar), 3).unwrap()
    }

    fn header(kind: EntryType, size: u64, mode: u32) -> tar::Header {
        let mut h = tar::Header::new_gnu();
        h.set_entry_type(kind);
        h.set_size(size);
        h.set_mode(mode);
        h
    }

    fn add_file(b: &mut tar::Builder<Vec<u8>>, path: &str, data: &[u8], mode: u32) {
        let mut h = header(EntryType::Regular, data.len() as u64, mode);
        b.append_data(&mut h, path, data).unwrap();
    }

    /// Write a raw path into the header, bypassing tar-rs's own sanitising.
    fn add_raw(
        b: &mut tar::Builder<Vec<u8>>,
        path: &str,
        kind: EntryType,
        link: Option<&str>,
        data: &[u8],
    ) {
        let mut h = header(kind, data.len() as u64, 0o644);
        let gnu = h.as_gnu_mut().unwrap();
        gnu.name[..path.len()].copy_from_slice(path.as_bytes());
        if let Some(l) = link {
            gnu.linkname[..l.len()].copy_from_slice(l.as_bytes());
        }
        h.set_cksum();
        b.append(&h, data).unwrap();
    }

    fn noop() -> impl FnMut(u64, u64) {
        |_, _| {}
    }

    #[test]
    fn extracts_files_dirs_symlinks_hardlinks() {
        let data = build(|b| {
            let mut d = header(EntryType::Directory, 0, 0o755);
            b.append_data(&mut d, "usr/bin/", io::empty()).unwrap();
            add_file(b, "usr/bin/python3.14", b"#!elf", 0o4755);
            let mut s = header(EntryType::Symlink, 0, 0o777);
            b.append_link(&mut s, "usr/bin/python3", "python3.14")
                .unwrap();
            let mut l = header(EntryType::Link, 0, 0o755);
            b.append_link(&mut l, "usr/bin/py-hard", "usr/bin/python3.14")
                .unwrap();
        });
        let tmp = tempfile::tempdir().unwrap();
        let dest = tmp.path().join("root");
        let n = unpack_tar_zst(Cursor::new(data), &dest, &mut noop()).unwrap();
        assert_eq!(n, 4);
        let exe = dest.join("usr/bin/python3.14");
        assert_eq!(fs::read(&exe).unwrap(), b"#!elf");
        assert_eq!(
            fs::metadata(&exe).unwrap().permissions().mode() & 0o7777,
            0o755,
            "setuid stripped"
        );
        assert_eq!(
            fs::read_link(dest.join("usr/bin/python3")).unwrap(),
            Path::new("python3.14")
        );
        assert_eq!(fs::read(dest.join("usr/bin/py-hard")).unwrap(), b"#!elf");
    }

    #[test]
    fn rejects_parent_dir_traversal() {
        let data = build(|b| add_raw(b, "../evil", EntryType::Regular, None, b"x"));
        let tmp = tempfile::tempdir().unwrap();
        let err =
            unpack_tar_zst(Cursor::new(data), &tmp.path().join("r"), &mut noop()).unwrap_err();
        assert!(matches!(err, UnpackError::UnsafePath(_)), "{err}");
        assert!(!tmp.path().join("evil").exists());
    }

    #[test]
    fn absolute_paths_are_rejected() {
        let data = build(|b| add_raw(b, "/etc/evil", EntryType::Regular, None, b"x"));
        let tmp = tempfile::tempdir().unwrap();
        assert!(unpack_tar_zst(Cursor::new(data), &tmp.path().join("r"), &mut noop()).is_err());
    }

    #[test]
    fn rejects_write_through_symlink() {
        let tmp = tempfile::tempdir().unwrap();
        let outside = tmp.path().join("outside");
        fs::create_dir(&outside).unwrap();
        let out_str = outside.to_str().unwrap().to_owned();
        let data = build(|b| {
            let mut s = header(EntryType::Symlink, 0, 0o777);
            b.append_link(&mut s, "escape", &out_str).unwrap();
            add_file(b, "escape/pwned", b"x", 0o644);
        });
        let err =
            unpack_tar_zst(Cursor::new(data), &tmp.path().join("r"), &mut noop()).unwrap_err();
        assert!(matches!(err, UnpackError::ThroughSymlink(_)), "{err}");
        assert!(!outside.join("pwned").exists());
    }

    #[test]
    fn hardlink_to_outside_rejected() {
        let data = build(|b| add_raw(b, "h", EntryType::Link, Some("../../etc/passwd"), b""));
        let tmp = tempfile::tempdir().unwrap();
        assert!(matches!(
            unpack_tar_zst(Cursor::new(data), &tmp.path().join("r"), &mut noop()),
            Err(UnpackError::UnsafePath(_))
        ));
    }

    #[test]
    fn readonly_dirs_stay_removable() {
        let data = build(|b| {
            let mut d = header(EntryType::Directory, 0, 0o555);
            b.append_data(&mut d, "ro/", io::empty()).unwrap();
            add_file(b, "ro/f", b"x", 0o444);
        });
        let tmp = tempfile::tempdir().unwrap();
        let dest = tmp.path().join("r");
        unpack_tar_zst(Cursor::new(data), &dest, &mut noop()).unwrap();
        force_remove(&dest).unwrap();
        assert!(!dest.exists());
    }

    #[test]
    fn install_is_atomic_and_rollback_works() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        let write = |name: &str, body: &[u8]| {
            let p = root.join(name);
            fs::write(&p, build(|b| add_file(b, "VERSION", body, 0o644))).unwrap();
            p
        };
        let v1 = write("v1.tar.zst", b"1");
        let v2 = write("v2.tar.zst", b"2");
        install_layer(&v1, root, "hermes", &mut noop()).unwrap();
        install_layer(&v2, root, "hermes", &mut noop()).unwrap();
        assert_eq!(fs::read(root.join("hermes/VERSION")).unwrap(), b"2");
        assert_eq!(fs::read(root.join("hermes.prev/VERSION")).unwrap(), b"1");

        // A corrupt archive leaves the live layer untouched.
        let bad = root.join("bad.tar.zst");
        fs::write(&bad, b"not zstd").unwrap();
        assert!(install_layer(&bad, root, "hermes", &mut noop()).is_err());
        assert_eq!(fs::read(root.join("hermes/VERSION")).unwrap(), b"2");
        assert!(!root.join(".staging-hermes").exists());

        assert!(rollback_layer(root, "hermes").unwrap());
        assert_eq!(fs::read(root.join("hermes/VERSION")).unwrap(), b"1");
        assert!(!rollback_layer(root, "hermes").unwrap());
    }
}

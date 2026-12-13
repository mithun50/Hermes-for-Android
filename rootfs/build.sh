#!/usr/bin/env bash
# Build the two rootfs layers for the host architecture. Run as root on Linux
# (CI: ubuntu-24.04-arm for aarch64, ubuntu-24.04 for x86_64).
#
#   sudo rootfs/build.sh <out-dir>
#
# Produces <out-dir>/base-<arch>.tar.zst and <out-dir>/hermes-<arch>.tar.zst.
# Layout matches hfa_proc::proot::Layout: base is mounted at /, hermes at /opt/hermes.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=hermes.lock
source "$HERE/hermes.lock"

OUT="$(realpath -m "${1:?usage: build.sh <out-dir>}")"
ARCH="$(uname -m)"          # aarch64 | x86_64
case "$ARCH" in aarch64) DEB_ARCH=arm64 ;; x86_64) DEB_ARCH=amd64 ;; *) echo "unsupported arch $ARCH"; exit 1 ;; esac
WORK="${WORK:-$(mktemp -d /tmp/hfa-rootfs.XXXX)}"
BASE="$WORK/base"
HERMES="$WORK/hermes"
mkdir -p "$OUT" "$HERMES"

log() { printf '\n==> %s\n' "$*"; }

# ---------------------------------------------------------------- base layer
log "debootstrap $DEBIAN_SUITE ($DEB_ARCH)"
debootstrap --variant=minbase --arch="$DEB_ARCH" \
  --include="$(echo "$BASE_PACKAGES" | tr ' ' ',')" \
  "$DEBIAN_SUITE" "$BASE" "$DEBIAN_MIRROR"

cat > "$BASE/etc/apt/apt.conf.d/99hermes-android" <<'APT'
# proot fakes root but can't really drop privileges; keep apt working for users.
APT::Sandbox::User "root";
Dpkg::Options { "--force-unsafe-io"; };
Acquire::Languages "none";
APT
echo "hermes-android" > "$BASE/etc/hostname"
mkdir -p "$BASE/opt/hermes"

# ---------------------------------------------------------------- hermes layer (built inside the base chroot)
mount_chroot() {
  mount --bind /proc "$BASE/proc"; mount --bind /sys "$BASE/sys"; mount --bind /dev "$BASE/dev"
  mount --bind "$HERMES" "$BASE/opt/hermes"
  cp /etc/resolv.conf "$BASE/etc/resolv.conf"
}
umount_chroot() {
  for m in opt/hermes dev sys proc; do umount -l "$BASE/$m" 2>/dev/null || true; done
}
trap umount_chroot EXIT
mount_chroot

log "hermes layer"
cp "$HERE/hermes-layer.sh" "$HERE/hermes.lock" "$BASE/tmp/"
chroot "$BASE" /usr/bin/env -i HOME=/root PATH=/usr/bin:/bin LANG=C.UTF-8 \
  /bin/bash /tmp/hermes-layer.sh /tmp/hermes.lock
rm -f "$BASE/tmp/hermes-layer.sh" "$BASE/tmp/hermes.lock"
umount_chroot
trap - EXIT

# ---------------------------------------------------------------- prune + pack
log "prune"
"$HERE/prune.sh" "$BASE" "$HERMES"
# The device writes resolv.conf/hosts at start; don't ship the CI runner's.
rm -f "$BASE/etc/resolv.conf"

log "pack"
pack() { # dir name
  # No device nodes/FIFOs: proot binds the host /dev, and unprivileged extractors can't mknod them.
  tar --numeric-owner --owner=0 --group=0 --sort=name --mtime='2026-01-01' \
      --exclude='./dev/*' -C "$1" -cf - . | zstd -19 --long=27 -T0 -q -o "$OUT/$2-$ARCH.tar.zst"
  du -sb "$1" | cut -f1 > "$OUT/$2-$ARCH.unpacked"
}
pack "$BASE" base
pack "$HERMES" hermes
ls -la "$OUT"

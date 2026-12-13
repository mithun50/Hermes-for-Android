#!/usr/bin/env bash
# Boot the packed layers (chroot when run as root, as in CI; proot otherwise) and check that
# Hermes starts and its API answers. Args: <dist-dir> <arch>
set -euo pipefail
DIST="$(realpath "$1")"; ARCH="$2"
T="$(mktemp -d)"
mkdir -p "$T/runtime/base" "$T/runtime/hermes" "$T/home" "$T/tmp"
zstd -dc --long=27 "$DIST/base-$ARCH.tar.zst" | tar -x --exclude='./dev/*' -C "$T/runtime/base"
zstd -dc --long=27 "$DIST/hermes-$ARCH.tar.zst" | tar -x -C "$T/runtime/hermes"
printf 'nameserver 1.1.1.1\n' > "$T/runtime/base/etc/resolv.conf"
KEY="smoke-$(head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n')"
mkdir -p "$T/home/.hermes"
printf 'API_SERVER_ENABLED=true\nAPI_SERVER_KEY=%s\nAPI_SERVER_HOST=127.0.0.1\nAPI_SERVER_PORT=8642\n' "$KEY" > "$T/home/.hermes/.env"

ENVV=(/usr/bin/env -i HOME=/root PATH=/opt/hermes/venv/bin:/opt/hermes/bin:/usr/bin:/bin
      LANG=C.UTF-8 TMPDIR=/tmp HERMES_HOME=/root/.hermes TERM=dumb)

if [ "$(id -u)" = 0 ]; then
  # CI (root): boot the layers with a plain chroot. This checks the runtime itself (Python, Hermes,
  # gateway, API). Distro proot (Ubuntu 5.1.0) segfaults on aarch64; the app's Termux proot is
  # exercised on real devices instead.
  R="$T/runtime/base"
  mkdir -p "$R/opt/hermes" "$R/root" "$R/tmp"
  for m in dev proc sys; do mount --rbind "/$m" "$R/$m"; done
  mount --bind "$T/runtime/hermes" "$R/opt/hermes"
  mount --bind "$T/home" "$R/root"
  mount --bind "$T/tmp" "$R/tmp"
  cleanup() { for m in tmp root opt/hermes sys proc dev; do umount -lR "$R/$m" 2>/dev/null || true; done; }
  trap cleanup EXIT
  echo "boot: chroot"
  run() { chroot "$R" "${ENVV[@]}" sh -c 'cd /root && exec "$@"' sh "$@"; }
else
  # Without root: proot, passing each optional (Termux-only) flag only when this proot knows it.
  HELP="$(proot --help 2>&1 || true)"
  OPTS=(-0)
  for f in --kill-on-exit --link2symlink --sysvipc; do grep -q -- "$f" <<<"$HELP" && OPTS+=("$f"); done
  grep -qE -- '(^|[[:space:]])-L([,[:space:]]|$)' <<<"$HELP" && OPTS+=(-L)
  echo "boot: proot $(proot --version 2>&1 | grep -oE '[0-9]+\.[0-9.]+' | head -1), options: ${OPTS[*]}"
  run() {
    PROOT_TMP_DIR="$T/tmp" proot "${OPTS[@]}" \
      -r "$T/runtime/base" -b /dev -b /proc -b /sys \
      -b "$T/tmp:/tmp" -b "$T/runtime/hermes:/opt/hermes" -b "$T/home:/root" -w /root \
      "${ENVV[@]}" "$@"
  }
fi

echo "== hermes --version"; run hermes --version
echo "== config set gateway.api_port"; run hermes config set gateway.api_port 9119
echo "== gateway"
run hermes gateway run --replace > "$T/gateway.log" 2>&1 &
GW=$!
ok=""
for _ in $(seq 1 120); do
  if curl -fsS http://127.0.0.1:8642/health >/dev/null 2>&1; then ok=1; break; fi
  sleep 1
done
if [ -n "$ok" ]; then
  echo "health OK"
  curl -fsS -H "Authorization: Bearer $KEY" http://127.0.0.1:8642/v1/models && echo
fi
kill "$GW" 2>/dev/null || true; wait "$GW" 2>/dev/null || true
if [ -z "$ok" ]; then echo "gateway never became healthy"; tail -n 80 "$T/gateway.log"; exit 1; fi
if declare -F cleanup >/dev/null; then cleanup; fi  # unmount before measuring
du -shx "$T/runtime/base" "$T/runtime/hermes"

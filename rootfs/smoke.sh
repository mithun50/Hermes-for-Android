#!/usr/bin/env bash
# Boot the packed layers under proot the same way the app does, then check
# that Hermes starts and its API answers. Args: <dist-dir> <arch>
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

# The app ships Termux's proot; CI uses the distro one (e.g. Ubuntu 5.1.0), which lacks some
# Termux additions. Pass each optional flag only when this proot knows it.
HELP="$(proot --help 2>&1 || true)"
OPTS=(-0)
for f in --kill-on-exit --link2symlink --sysvipc; do grep -q -- "$f" <<<"$HELP" && OPTS+=("$f"); done
grep -qE -- '(^|[[:space:]])-L([,[:space:]]|$)' <<<"$HELP" && OPTS+=(-L)
echo "proot $(proot --version 2>&1 | grep -oE '[0-9]+\.[0-9.]+' | head -1), options: ${OPTS[*]}"
run() {
  PROOT_TMP_DIR="$T/tmp" proot "${OPTS[@]}" \
    -r "$T/runtime/base" -b /dev -b /proc -b /sys \
    -b "$T/tmp:/tmp" -b "$T/runtime/hermes:/opt/hermes" -b "$T/home:/root" -w /root \
    /usr/bin/env -i HOME=/root PATH=/opt/hermes/venv/bin:/opt/hermes/bin:/usr/bin:/bin \
    LANG=C.UTF-8 TMPDIR=/tmp HERMES_HOME=/root/.hermes TERM=dumb "$@"
}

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
du -sh "$T/runtime/base" "$T/runtime/hermes"

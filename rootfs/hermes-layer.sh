#!/usr/bin/env bash
# Build the Hermes layer into /opt/hermes. Runs INSIDE the base rootfs
# (CI: chroot; dev: proot on a phone). Needs curl, git, ca-certificates.
#   hermes-layer.sh <path-to-hermes.lock>
set -euo pipefail
# shellcheck disable=SC1090
source "${1:?usage: hermes-layer.sh <hermes.lock>}"
ARCH="$(uname -m)"
H=/opt/hermes
export UV_PYTHON_INSTALL_DIR=$H/python UV_CACHE_DIR=/tmp/uv-cache UV_LINK_MODE=copy \
       UV_PROJECT_ENVIRONMENT=$H/venv UV_PYTHON_PREFERENCE=only-managed \
       UV_CONCURRENT_DOWNLOADS=4 UV_HTTP_RETRIES=8 UV_HTTP_TIMEOUT=120
mkdir -p "$H/bin"

echo "==> uv $UV_VERSION"
tgz="uv-$ARCH-unknown-linux-gnu.tar.gz"
url="https://github.com/astral-sh/uv/releases/download/$UV_VERSION/$tgz"
curl -fsSL --retry 4 --retry-all-errors --connect-timeout 20 --max-time 600 -o "/tmp/$tgz" "$url"
curl -fsSL --retry 4 --retry-all-errors --connect-timeout 20 --max-time 600 -o "/tmp/$tgz.sha256" "$url.sha256"
(cd /tmp && sha256sum -c "$tgz.sha256")
tar -xzf "/tmp/$tgz" -C "$H/bin" --strip-components=1
export PATH="$H/bin:$PATH"

echo "==> hermes-agent $HERMES_REF"
rm -rf "$H/src"
git clone -q --depth 1 --branch "$HERMES_REF" "$HERMES_REPO" "$H/src"
git -C "$H/src" rev-parse HEAD > "$H/HERMES_COMMIT"
rm -rf "$H/src/.git"

extras=()
for e in $HERMES_EXTRAS; do extras+=(--extra "$e"); done
cd "$H/src"
uv python install "$PYTHON_VERSION"
rm -rf "$H/venv"
uv sync --frozen --no-dev --compile-bytecode --python "$PYTHON_VERSION" "${extras[@]}"
# Upstream's Termux package shipped without aiohttp, which silently disabled the API server.
"$H/venv/bin/python" -c 'import aiohttp, mcp' || uv pip install --python "$H/venv" aiohttp mcp
rm -rf /tmp/uv-cache "/tmp/$tgz" "/tmp/$tgz.sha256"
"$H/venv/bin/hermes" --version

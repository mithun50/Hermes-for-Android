#!/usr/bin/env bash
# Tiny stand-in rootfs for the on-device proot smoke test (core/runtime androidTest).
# Alpine minirootfs (~3 MB), sha256-pinned, repacked as .tar.zst like real layers.
set -euo pipefail
VER=3.25.0
declare -A SHA=(
  [x86_64]=2ca566adec81d9e0002c2a50366c3a139236bfc9b5763165fd02809613bab568
  [aarch64]=d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672
)
OUT="$(cd "$(dirname "$0")/.." && pwd)/core/runtime/src/androidTest/assets"
mkdir -p "$OUT"
for arch in "${!SHA[@]}"; do
  f="alpine-minirootfs-$VER-$arch.tar.gz"
  tmp="$(mktemp -d)"
  curl -fsSL -o "$tmp/$f" "https://dl-cdn.alpinelinux.org/alpine/v${VER%.*}/releases/$arch/$f"
  echo "${SHA[$arch]}  $tmp/$f" | sha256sum -c --quiet
  gzip -dc "$tmp/$f" | zstd -q -19 -o "$OUT/testbase-$arch.tar.zst" -f
  rm -rf "$tmp"
done
ls -la "$OUT"

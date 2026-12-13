#!/usr/bin/env bash
# Strip what a phone never needs. Args: <base-dir> <hermes-dir>
set -euo pipefail
BASE="$1"; HERMES="$2"
rm -rf "$BASE"/usr/share/{doc,man,info,lintian,linda,locale,i18n/locales}/* \
       "$BASE"/var/cache/apt/* "$BASE"/var/lib/apt/lists/* "$BASE"/var/log/* \
       "$BASE"/usr/share/zoneinfo/right "$BASE"/tmp/* 2>/dev/null || true
# Keep only C.UTF-8 locale data (built into glibc).
find "$BASE/usr/share/i18n" -mindepth 1 -maxdepth 1 ! -name charmaps -exec rm -rf {} + 2>/dev/null || true

# Python stdlib: test suite, GUI and build-only bits. (Site-packages are left intact.)
rm -rf "$HERMES"/python/*/lib/python3.*/{test,ensurepip,idlelib,tkinter,turtledemo,lib2to3} \
       "$HERMES"/python/*/lib/{libtcl*,libtk*,tcl*,tk*,itcl*,thread*} \
       "$HERMES"/python/*/share 2>/dev/null || true
find "$HERMES/venv" -name '*.pyi' -delete 2>/dev/null || true
find "$HERMES" \( -name '*.a' -o -name '*.la' \) -delete 2>/dev/null || true
rm -rf "$HERMES/src/tests" "$HERMES/src/apps/docs" "$HERMES/src/.github" 2>/dev/null || true
# Strip native extension debug info (large for pydantic-core, cryptography, ...).
find "$HERMES" -name '*.so*' -type f -exec strip --strip-unneeded {} + 2>/dev/null || true

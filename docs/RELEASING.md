# Releasing

## Versions
Date-based: **`vYYYY.MM.DD[.N][-beta[.M]]`**, e.g. `v2026.12.13-beta`, `v2026.12.20`, `v2026.12.20.1`.
- `versionName` = the tag without `v`; `versionCode = YYYYMMDD * 100 + N` (so newer dates and `.N` same-day
  rebuilds always upgrade). Impossible dates fail the build.
- A tag with a `-suffix` is published as a **pre-release**.
- Local builds without `-PhfaVersion` are `<today>-dev`.

## App release (automatic)
1. Move the **Unreleased** notes in `CHANGELOG.md` under a `## YYYY.MM.DD[-beta]` heading; commit to `develop`,
   merge to `main`.
2. Optional but recommended: write user-facing notes in `docs/releases/<version>.md` (highlights, install,
   known issues; see `docs/releases/2026.12.13-beta.md`). The release page shows them first, then the download
   table, then the full changelog section (collapsed).
3. Tag and push:
   ```sh
   git tag v2026.12.13-beta && git push origin v2026.12.13-beta
   ```
4. `release.yml` runs tests, builds and signs, verifies signatures, and publishes a GitHub release with:
   - `hermes-android-<ver>-arm64-v8a.apk`: most phones
   - `hermes-android-<ver>-universal.apk`: any device
   - `hermes-android-<ver>-x86_64.apk`: emulators / x86
   - `hermes-android-<ver>.aab`: app bundle
   - `SHA256SUMS`, build-provenance attestations, signing-certificate SHA-256 in the notes.

Required repository secrets: `KEYSTORE_B64` (base64 of the .jks), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Never commit keystores (`*.jks` is git-ignored).

## Runtime (rootfs) release
The app downloads Hermes from the signed manifests in the `rootfs-stable` release.
1. Bump `rootfs/hermes.lock` (Hermes tag, uv, Python, base packages).
2. Run **Actions → Rootfs → Run workflow** (channel `stable`). It builds both architectures, smoke-tests them under
   proot, publishes the layers to an immutable `rootfs-<ref>-<run>` release and re-points `rootfs-stable`.

Required secret: `MANIFEST_SIGNING_KEY` (its public key is `rust/crates/hfa-ffi/manifest.pub`).

## Verify a download
```sh
sha256sum -c SHA256SUMS --ignore-missing
gh attestation verify hermes-android-<ver>-arm64-v8a.apk -R mithun50/Hermes-for-Android
apksigner verify --print-certs hermes-android-<ver>-arm64-v8a.apk   # compare with the SHA-256 in the notes
```

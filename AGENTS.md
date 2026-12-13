# AGENTS.md — guide for AI coding agents (and humans in a hurry)

Hermes for Android runs [Hermes Agent](https://github.com/NousResearch/hermes-agent) on a phone
inside a proot Linux userland, plus a native Compose client. Read [README](README.md) and
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) first.

## Layout
| Path | What |
|---|---|
| `rust/crates/*` | Rust core (UniFFI): manifest signature, downloads, safe unpack, proot command builder, supervisor, JSON-RPC gateway client, phone-tools MCP server. |
| `core/ffi` | Generated Kotlin bindings + cargo-ndk Gradle wiring. |
| `core/runtime` | Bootstrapper, `HermesRuntime`, foreground service, boot receiver. |
| `core/gateway` | Kotlin client for Hermes (`/api/ws` JSON-RPC + REST). Protocol notes: [docs/GATEWAY.md](docs/GATEWAY.md). |
| `core/phone` | Phone tools exposed to Hermes over MCP. |
| `app/` | Compose UI. Screens in `ui/<feature>/`; navigation in `ui/HermesNav.kt`. |
| `rootfs/` | Builds the runtime layers in CI (Debian + uv Python 3.14 + pinned Hermes). |
| `.github/workflows` | `android.yml` (CI), `release.yml` (tag → signed release), `rootfs.yml` (runtime). |

## Commands
```sh
python3 -I scripts/fetch_proot.py            # once: proot binaries (sha256-pinned)
(cd rust && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test)
./gradlew testDebugUnitTest lintDebug        # Kotlin tests + lint (0 errors required)
./gradlew assembleDebug                      # debug APKs (app/build/outputs/apk/debug)
./gradlew assembleRelease -PhfaVersion=v2026.12.13-beta   # release APKs (per-ABI + universal)
./gradlew bundleRelease   -PhfaVersion=v2026.12.13-beta   # AAB — separate run (AGP limitation)
```
On-device testing (debug build, adb): [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

## Rules
- **Never install packages on the phone at runtime** (no apt/pip/npm in the app's flows for the core). Everything
  Hermes needs ships in the signed rootfs; bump `rootfs/hermes.lock` instead.
- **Talk to Hermes through its own APIs** (`/api/ws`, REST, `hermes_cli.config.set_config_value`), never by
  editing its files with regexes or scraping terminal output.
- **Secrets**: never log, commit or echo API keys/tokens. `.env` writes go through `env_set` (0600).
  Signing keys live only in GitHub secrets.
- **Robustness first**: Hermes may be starting (REST `503 gateway_not_ready`, WS 403) — retry, don't surface raw errors.
  Process death kills the gateway; `wantRunning` brings it back.
- **No new heavy dependencies** without a reason: arm64 release APK budget is 15 MiB (CI gate).
- **Phone tools**: risky tools stay off by default; each needs its Android permission at first use.
- Keep UI text plain and short; no jargon in user-facing strings.

## Versions & releases
Date-based: `vYYYY.MM.DD[.N][-beta[.M]]`. `versionCode = YYYYMMDD*100 + N`. Pushing the tag builds, signs and
publishes everything — see [docs/RELEASING.md](docs/RELEASING.md).

## Before you finish a change
1. Rust + Kotlin tests and lint pass.
2. Behaviour verified (unit test, or on a device for UI/runtime changes).
3. `CHANGELOG.md` updated under **Unreleased** (Added / Fixed / Verified on device).
4. Docs updated if you changed a protocol detail, a workflow, or a user-visible flow.

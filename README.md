# Hermes for Android

[![Android CI](https://github.com/mithun50/Hermes-for-Android/actions/workflows/android.yml/badge.svg)](https://github.com/mithun50/Hermes-for-Android/actions/workflows/android.yml)
[![Release](https://img.shields.io/github/v/release/mithun50/Hermes-for-Android?include_prereleases&label=release)](https://github.com/mithun50/Hermes-for-Android/releases)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

> **Beta.** Expect rough edges — please [report bugs](https://github.com/mithun50/Hermes-for-Android/issues/new/choose).

Run [Hermes Agent](https://github.com/NousResearch/hermes-agent) on your phone — no root, no Termux —
plus a native client. Community project, not affiliated with Nous Research.

## Install

1. Download from [Releases](https://github.com/mithun50/Hermes-for-Android/releases):
   `…-arm64-v8a.apk` for most phones, `…-universal.apk` if unsure (or `adb install -r <file>.apk`).
2. Open the app → it downloads the Hermes runtime (~150 MB, signed and checksummed) → pick an AI model
   (OpenRouter has free ones) → chat.

Android 10+ (arm64 or x86_64). No root.

## How it works

| Piece | What |
|---|---|
| `rust/` | Core in Rust (UniFFI → Kotlin): signed-manifest check, resumable sha256 downloads, safe `.tar.zst` unpack with atomic layer swap + rollback, proot command builder, process supervisor (backoff, crash breaker, phantom-kill detection). |
| `core/runtime` | Android side: bootstrapper, `HermesRuntimeService` (foreground), boot receiver. proot from Termux ships as `lib*.so` (W^X-safe). |
| `app/` | Compose UI: setup, status, terminal (Termux terminal-view), logs, settings. |
| `rootfs/` | CI builds the runtime: Debian minbase + uv Python 3.14 + Hermes pinned via its own `uv.lock`. Two layers (`base`, `hermes`), zstd, ed25519-signed manifest. Nothing is apt/pip/npm-installed on the phone. |

Device layout: `files/runtime/{base,hermes}` (replaceable layers), `files/home` → `/root` (your `~/.hermes`, never touched by updates).
Hermes runs as one process: `hermes gateway run` (API :8642, `/api/ws` :9119).

More: [Architecture](docs/ARCHITECTURE.md) · [Gateway protocol notes](docs/GATEWAY.md) · [Development & on-device testing](docs/DEVELOPMENT.md) · [Changelog](CHANGELOG.md)

## Features

- Runs Hermes Agent on the phone (no root, no Termux), kept alive by a foreground service.
- Native chat with streaming, tool calls, approvals and history.
- Guided setup: AI model (49 providers, OpenRouter free models), plus everything `hermes setup` asks — messaging apps (Telegram, Discord, Slack, …), web search, voice, memory, personality.
- Phone tools Hermes can use: notifications, speech, location, clipboard, apps, flashlight…
- Optional on-phone Chromium for real web browsing.
- Photos and voice input in chat, read-aloud replies, share-to-Hermes, background
  notifications with approve/deny.
- Skills and scheduled jobs, memory and SOUL.md editing.
- Connect to a Hermes on your PC/server instead of the phone (Settings → Servers).

### Using a Hermes on another computer
Run `hermes gateway run` there with `gateway.api_port` set, expose it on your LAN/Tailscale
(or behind HTTPS), and copy the `HERMES_DASHBOARD_SESSION_TOKEN` into Settings → Servers.

## Build

```sh
python3 -I scripts/fetch_proot.py          # proot/talloc from Termux, sha256-pinned in scripts/proot.lock
./gradlew assembleRelease                  # needs Rust + cargo-ndk + NDK r28; builds libhfa.so and bindings
(cd rust && cargo test)                    # host tests
scripts/make_test_rootfs.sh && ./gradlew :core:runtime:connectedDebugAndroidTest   # proot smoke test on a device
```

## Releasing

Date-based versions (`vYYYY.MM.DD[-beta]`). Pushing a tag builds, signs and publishes per-ABI and universal APKs,
an AAB, checksums and provenance. The runtime is released separately by the **Rootfs** workflow.
Details: [docs/RELEASING.md](docs/RELEASING.md).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md), [AGENTS.md](AGENTS.md) (also for AI coding agents) and the
[Code of Conduct](CODE_OF_CONDUCT.md). Security issues: [SECURITY.md](SECURITY.md).

## License

[Apache-2.0](LICENSE). Bundled third-party components (PRoot, talloc, Termux terminal) keep their own licenses —
see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Hermes Agent is MIT-licensed by Nous Research.

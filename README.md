# Hermes for Android

Run [Hermes Agent](https://github.com/NousResearch/hermes-agent) on your phone — no root, no Termux —
plus a native client. Community project, not affiliated with Nous Research.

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

## Releasing the runtime

1. Add repo secret `MANIFEST_SIGNING_KEY` (base64 seed; its public key is `rust/crates/hfa-ffi/manifest.pub`).
2. Bump `rootfs/hermes.lock`, run the **Rootfs** workflow. Layers go to an immutable release; `rootfs-stable` holds the signed manifests the app reads.

App releases: push a `v*` tag with `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` secrets. There is no debug-key fallback.

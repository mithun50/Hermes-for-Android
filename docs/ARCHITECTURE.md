# Architecture

```
┌──────────────────────── APK (~5 MB arm64) ────────────────────────┐
│ app/            Compose UI: home, setup, model setup, full-setup   │
│                 wizard, chat, chats list, phone tools, terminal,   │
│                 logs, settings                                     │
│ core/gateway    Hermes gateway client: connection lifecycle,       │
│                 typed RPCs, ChatReducer (events → chat state)      │
│ core/runtime    Bootstrapper (signed layers), HermesRuntime,       │
│                 HermesRuntimeService (foreground), boot receiver   │
│ core/phone      Phone tools (MCP) exposed to Hermes                │
│ core/ffi        UniFFI bindings to the Rust core (libhfa.so)       │
│ jniLibs         proot, loader, talloc, android-shmem (from Termux) │
└────────────────────────────────────────────────────────────────────┘
          │ proot (no root)                         ▲ ws://127.0.0.1:9119/api/ws
          ▼                                         │ http://127.0.0.1:8642 (OpenAI API)
   files/runtime/base    Debian trixie (→ /)       │ http://127.0.0.1:8765/mcp (phone tools)
   files/runtime/hermes  Python 3.14 + Hermes (→ /opt/hermes)
   files/home            persistent user data (→ /root, holds ~/.hermes)
```

## Rust core (`rust/crates`)

| Crate | Job |
|---|---|
| `hfa-manifest` | Parse + ed25519-verify the rootfs manifest |
| `hfa-fetch` | Resumable, sha256-checked HTTPS downloads with retry |
| `hfa-unpack` | Streaming `.tar.zst` extraction (path-traversal and symlink-escape safe), atomic layer swap + rollback |
| `hfa-proc` | proot command builder, host-side prep (`.env`, DNS, fake /proc), `.env` editor, process supervisor (backoff, crash breaker, SIGKILL counting, rotating logs) |
| `hfa-gateway` | JSON-RPC 2.0 over WebSocket client (calls, notifications, server requests, close codes) |
| `hfa-devmcp` | Minimal MCP server (streamable HTTP, JSON responses) for phone tools |
| `hfa-ffi` | UniFFI surface used by Kotlin |
| `hfa-sign` | Release tool: keygen / sign manifests |

## Process model

* One supervised process: `hermes gateway run --replace`. It serves the OpenAI API
  (8642), the session WebSocket + dashboard REST (9119, pinned via `gateway.api_port`),
  messaging platforms and cron.
* It runs inside `HermesRuntimeService` (foreground, `specialUse`). Without a foreground
  service Android **freezes** the whole process tree in the background.
* If Android kills the app process, the gateway dies with it (Android kills the app's
  process group). The service is sticky, and the app remembers the user wanted Hermes on
  (`wantRunning`), so opening the app restarts it.

## Auth between pieces

* `/api/ws` and dashboard REST: `HERMES_DASHBOARD_SESSION_TOKEN` (generated on first run,
  stored in `~/.hermes/.env`, passed to the gateway's environment).
* OpenAI API: `API_SERVER_KEY` (≥16 chars, generated).
* Phone tools MCP: random bearer token kept in app prefs, written to
  `mcp_servers.phone.headers.Authorization`.

## Config writes

The app never edits `config.yaml` by hand. Batches go through Hermes' own
`hermes_cli.config.set_config_value` in one Python process (`HermesRuntime.configSet`),
which validates keys, coerces types and routes `UPPER_SNAKE` keys to `.env`. Secrets the
app collects go to `.env` via the Rust editor (comments preserved, atomic, 0600).

## Memory & personality
Built-in memory is plain files in app storage, edited directly by the app (no API):
`~/.hermes/memories/USER.md` (about the user), `MEMORY.md` (agent notes), entries joined by
`"\n§\n"` (Hermes' `ENTRY_DELIMITER`), and `~/.hermes/SOUL.md` (identity; Hermes re-seeds
the default when the file is missing). New sessions pick up changes.

## Notifications
`ChatNotifier` (app process) watches gateway events for the sessions this client has open and,
only while no activity is visible, posts "Hermes replied" (tap → `MainActivity` with
`open_session`) and approval requests whose actions go to `ApprovalReceiver` →
`approval.respond`. `approval.settled`/`cancelled` clear them. Channels: `replies`,
`approvals` (high importance), plus `runtime` (foreground service) and `agent` (phone tools).

## Backup format
`HFABK1` | salt(16) | iv(12) | AES-256-GCM(zip of ~/.hermes). Key: PBKDF2-HMAC-SHA256, 210 000
iterations. Skips caches, logs, locks, sockets and the app's `.hfa-*` markers. Restore unpacks to
`files/home/.hermes-restore`, stops Hermes, swaps folders, restarts.

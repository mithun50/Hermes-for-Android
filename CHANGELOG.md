# Changelog

Versions are date-based (`YYYY.MM.DD[.N][-beta]`), see [docs/RELEASING.md](docs/RELEASING.md).

## Unreleased

### Changed
- Faster start-up: proot seccomp acceleration is on (Hermes warm-up 4 s instead of 10 to 13 s
  on a Nothing A001). If Hermes can't start with it, the app switches it off for that phone
  and retries automatically.

## 2026.12.13-beta: first public beta

### Added
- Open source (Apache-2.0): AGENTS.md, Code of Conduct, contributing and security guides,
  third-party notices; issue/PR templates; Dependabot.
- Date-based versions; tag push → signed release with per-ABI, universal APKs, AAB,
  checksums and provenance. Settings → About shows the version and project links.
- Messaging pairing: people who DM a bot appear under "Waiting for your approval" with
  one-tap Approve (no codes or terminal); "Allowed people" with Remove. Polls while open.
- Agent → Tools tab: switch Hermes toolsets (web, browser, terminal, files, code execution,
  vision, image/video generation…) on/off; applies to new chats.
- Usage & cost (Settings): tokens, cost, chats, model calls for 7/30/90 days; tokens-per-day
  chart (one slot per day, gaps shown); per-model and most-used tools (from
  `GET /api/analytics/usage`).
- Per-chat model switch: tap the model under the chat title → connected providers' models
  or any id; uses `session.mutate operation:model` (the default model is unchanged).
- Messaging apps screen: all 24 Hermes platforms (Telegram, WhatsApp, Discord, Slack,
  Signal, Matrix, Email, SMS, Teams…) with live state; forms generated from Hermes' own
  schema (labels, help links, secrets); Save hot-reloads the adapter; Test; Remove settings.
- MCP servers tab (Agent screen): list with live status and tool count, Test (lists
  tools), add HTTP (with optional bearer token) or command servers, remove; the app's own
  `phone` server is marked built-in.
- Backup & restore (Settings): one password-encrypted file (AES-256-GCM, PBKDF2 210k)
  with config, keys, memory, SOUL, skills and chat history; restore is verified in a
  staging folder, then swapped in with the old data kept until the swap succeeds.
- Quick Settings tile: shows Running/Starting/Off; tap to stop, or to start (opens the
  app with a START action, since Android 14+ blocks tiles from starting foreground
  services in the background).
- Launcher shortcuts: long-press the icon → New chat / Chats.
- Chats list: instant search; long-press → Rename (old title pre-selected) / Delete
  (confirmed). Uses `session.mutate` with fresh revision/generation from a resume.
- Remote servers: save Hermes gateways on a PC/VPS (address + session token, token
  encrypted with an Android Keystore key), Test connection (real WS handshake), switch the
  active server; chats/skills/jobs follow it. Plain http only for LAN/loopback/Tailscale.
- Background notifications: "Hermes replied" (tap opens that chat) and approval requests
  with Allow once / Deny actions, shown only while the app isn't visible; cleared when settled.
- Share to Hermes: "Ask Hermes" in Android's share sheet opens a new chat pre-filled
  with the shared text/link (works while the app is running, singleTask + onNewIntent).
- Read aloud: 🔊 under each finished reply, on-device TTS with markdown stripped.
- Voice input in chat: mic button (when the box is empty) uses Android's on-device
  SpeechRecognizer with live partial text; asks for the microphone on first use.
- Photos in chat: Android photo picker, downscaled to 1600 px JPEG, uploaded with
  `image.attach_bytes` and sent with the prompt. Choosing a text-only OpenRouter model now
  also sets a free vision model (`auxiliary.vision.*`) so Hermes can still read images.
- Memory & personality screen: what Hermes knows about you (USER.md), its own notes
  (MEMORY.md) entry by entry with add/forget, and a SOUL.md editor with restore-default.
- Agent screen: Skills (grouped, on/off) and Scheduled jobs (create, pause/resume,
  run now, delete) with times shown in the phone's timezone.
- Gateway client: authenticated REST helper for dashboard routes (loopback cleartext only).
- Rust core: signed manifest, resumable downloads, safe atomic unpack/rollback, proot
  runner, supervisor, gateway WebSocket client, phone-tools MCP server, `.env` editor.
- On-device runtime: Debian + Python 3.14 + Hermes v1.0.3 in proot; foreground service;
  auto-recovery after the app process is killed.
- Native chat: streaming, reasoning, tool rows, approvals/clarify, steer/stop, history.
- Model setup (49 providers; OpenRouter with free tool-capable models first).
- Full setup wizard covering `hermes setup`: reasoning, messaging apps (Telegram, Discord,
  Slack, Matrix, Mattermost, Email), web search, cloud browser, voice, images, agent
  behaviour, personality/SOUL.md, memory, timezone.
- Phone tools for Hermes: status, notify, speak, vibrate, flashlight, volume, clipboard,
  location, open URL, share, list/open apps.
- Optional on-phone Chromium for Hermes' browser tool.
- Redesigned UI: status card, setup checklist, tiles, animated transitions.

### Verified on device (Android 15, arm64)
- Phone tools via chat (battery, installed apps), terminal tool, approval round-trip
  (manual mode: card → Deny → command blocked), browser tool with on-phone Chromium.
- Switched a chat to google/gemma-4-31b-it:free; the next message went to Gemma (the free
  tier rate-limited it, reported cleanly).
- Tools: Code Execution off → Hermes config showed disabled → on again (restored).
- Telegram end to end: bot created with @BotFather, token saved in Messaging → connected
  live; /start → pairing request → Approve in app → "what is my battery level?" from
  Telegram answered by Hermes on the phone via the phone tools ("100%, charging").
- Messaging: enabled Webhooks from the app → hot-reloaded to "connected" without a
  restart; removed → keys deleted from .env.
- MCP: phone server connected with 11 tools; added public DeepWiki MCP (connected, 7
  tools), then removed it.
- Backup (343 files, 2 MB) → deleted a memory → restore brought it back; Hermes healthy.
- QS tile start → stop → start cycle; New chat / Chats shortcuts open the right screens.
- Chat search filtered 10 chats to 1; rename and delete reflected on the server.
- Remote profile (loopback): Test connection ✓, switched, chats listed through it, token
  not stored in plaintext; switched back and removed.
- Approval answered from the notification shade (Deny) while the app was in the background;
  the reply arrived as a notification and opened the right chat.
- Shared link → new chat → Hermes extracted and summarised the page; reply read aloud.
- Voice: phone spoke a sentence via the `speak` tool, the mic transcribed it into the
  input, and Hermes answered it.
- Photo of "HERMES 42" read correctly via the auxiliary vision model.
- Supervisor restarted a killed gateway by itself.
- Memory added in-app was used by Hermes in a new chat; forgetting it removed the file.
- Scheduled job created in-app, "Run now" delivered its phone notification, deleted in-app.
- Delayed reminder: "in 2 minutes notify me…" delivered a real phone notification.
- Full-setup wizard save path: values written via Hermes' config code, gateway restarted.

### Fixed (found testing on a real phone)
- Keyboard stayed open after leaving the Terminal: the IME is now hidden on every screen change.
- Hermes rejected Android's legacy zone id `Asia/Calcutta` and fell back to UTC: the app now
  sends canonical ids (`Asia/Kolkata`), and the rootfs adds `tzdata-legacy`.
- Screens opened right after Hermes (re)started showed `HTTP 503 gateway_not_ready`; REST
  now waits (up to 90 s) on not-ready / connection refused, which is safe since nothing was handled.
- Usage chart drew a single day as one full-width block; now fixed daily slots ending today.
- Keyboard auto-capitalised ids/URLs (`google/…` became `Google/…`, `mcp.` became `MCP.`):
  id, URL, token and command fields now disable capitalisation and autocorrect.
- "Read aloud" no longer offered on error replies.
- Debug-only DevReceiver was exported without a permission; now requires `DUMP`
  (adb shell has it, other apps don't).
- Android 10 to 11 crash paths in phone tools: `vibrate` (VibratorManager is API 31) and
  `location` (getCurrentLocation is API 30) now fall back on older Android (found by lint).
- Android 10 to 12: reply/approval notifications were never shown (POST_NOTIFICATIONS check).
- Wake lock now has a 12 h safety timeout.
- Chat history showed raw `@image:/root/...` paths; now "📎 1 attachment".
- Text-only model couldn't see photos (no vision model configured).
- Job times were raw UTC; now local ("today 22:33").
- Wizard kept an empty config value over the field default (timezone was saved as '').
- Approval buttons looked disabled (low-contrast card); now clear primary/tonal/deny styles.
- App showed "Stopped" after Android killed it although Hermes was meant to run.
- Start while running restarted the gateway.
- Chats list empty for chats without a stored reply.
- OpenRouter keys rejected by `model.save_key`.
- Idle infinite animation redrawing the home screen.

## Known issues
- `libtermux.so` (Termux terminal-emulator v0.118.3) is not 16 KB page-aligned; needs an
  updated build before targeting 16 KB-page devices.
- First REST call after a gateway start takes ~20 s on a phone (dashboard mounts lazily).

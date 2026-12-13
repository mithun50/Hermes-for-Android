# Changelog

## Unreleased

### Added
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

### Fixed (found testing on a real phone)
- App showed "Stopped" after Android killed it although Hermes was meant to run.
- Start while running restarted the gateway.
- Chats list empty for chats without a stored reply.
- OpenRouter keys rejected by `model.save_key`.
- Idle infinite animation redrawing the home screen.

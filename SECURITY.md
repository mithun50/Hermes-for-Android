# Security policy

## Reporting
Please **don't open a public issue** for vulnerabilities. Report privately via
[GitHub private vulnerability reporting](https://github.com/mithun50/Hermes-for-Android/security/advisories/new).
You'll get an acknowledgement within a few days; fixes ship in the next dated release.

## Supported versions
Only the latest release (and latest beta) get fixes.

## Scope and design notes
- The Hermes runtime is downloaded as layers listed in an **ed25519-signed manifest**; the app embeds the public
  key (`rust/crates/hfa-ffi/manifest.pub`) and checks every layer's sha256. Unpacking rejects path traversal,
  device files and setuid bits.
- Hermes listens on `127.0.0.1` only; the app authenticates with a per-install session token.
- The phone-tools MCP server is loopback-only with a bearer token; risky tools are off by default.
- API keys live in Hermes' `~/.hermes/.env` (mode 0600) inside app-private storage. Remote-server tokens are
  encrypted with an Android Keystore key. Backups are encrypted (PBKDF2 + AES-GCM).
- The app never requests `MANAGE_EXTERNAL_STORAGE`.
- Release APKs/AABs are signed in CI from repository secrets, with build provenance attestations and
  `SHA256SUMS`. The signing certificate's SHA-256 is printed in every release's notes.

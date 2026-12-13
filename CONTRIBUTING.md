# Contributing

Thanks for helping! Hermes for Android is Apache-2.0 and community-run (not affiliated with Nous Research).
By participating you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).

## Ways to help
- **Test on your phone** and [report bugs](https://github.com/mithun50/Hermes-for-Android/issues/new/choose) —
  include phone model, Android version, app version (Settings) and what you did.
- **Fix bugs / add features** — open an issue first for anything big so we can agree on the approach.
- **Docs and translations.**

## Development
Setup, build and test commands are in [AGENTS.md](AGENTS.md); running on a real phone over adb is in
[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

## Pull requests
- Branch from `develop`; target `develop`. `main` is what has been released.
- Keep PRs focused. Add or update tests. Run `cargo test`, `./gradlew testDebugUnitTest lintDebug`.
- Add a line to `CHANGELOG.md` under **Unreleased**.
- UI changes: include a screenshot.
- No secrets, keystores or personal data in commits.

## Commit messages
Imperative summary line (≤ 72 chars), then *why* in the body.

# Development

## Toolchain
Rust stable + targets `aarch64-linux-android`, `x86_64-linux-android`, `cargo-ndk`;
Android SDK with platform `android-37.2`, NDK `28.2.13676358`; JDK 25. Gradle builds the
Rust library and UniFFI bindings itself (`:core:ffi:cargoNdk`, `:core:ffi:uniffiBindgen`).

```sh
python3 -I scripts/fetch_proot.py           # proot & libs (sha256-pinned)
./gradlew assembleDebug                     # app
./gradlew testDebugUnitTest                 # Kotlin unit tests
(cd rust && cargo test && cargo clippy --all-targets -- -D warnings)
```

## Testing on a phone without a rootfs release (debug builds only)
`app/src/debug/.../DevReceiver.kt` exposes adb hooks:

```sh
P=io.github.mithun50.hermes.debug
R="$P/io.github.mithun50.hermes.dev.DevReceiver"
adb shell am broadcast -n $R -a sideload_base     # installs files/shared/dev/base-<arch>.tar.zst
adb shell am broadcast -n $R -a prepare           # writes files/dev/guest.sh (proot launcher)
adb shell run-as $P sh files/dev/guest.sh <cmd…>  # run inside the rootfs
adb shell am broadcast -n $R -a mark_installed    # after building the hermes layer in place
adb shell am broadcast -n $R -a start_service     # start the real foreground service
adb shell am broadcast -n $R -a phone_tools       # start the phone-tools MCP server
```

Base layer without root: `podman pull --platform linux/arm64 debian:trixie-slim`, export,
`zstd`. Then run `rootfs/base-setup.sh` and `rootfs/hermes-layer.sh` inside the guest.

### Gotchas
* `run-as` processes have no network unless the app is foreground or allow-listed
  (`cmd deviceidle whitelist +$P`; remove afterwards).
* Background apps without a foreground service get frozen, so start the service.
* `adb shell` re-splits quoted args; push a script for anything with spaces/brackets.
* `uiautomator dump` fails while an infinite animation runs; use screenshots then.
* QS tiles: `cmd statusbar add-tile <pkg>/<svc>`, `expand-settings`, then `click-tile` (the
  panel must be open or the tile isn't bound); `remove-tile` afterwards.
* Resource XML (e.g. shortcuts) can't use `${applicationId}`: debug has its own copy in
  `app/src/debug/res/xml/`.

## Releasing
See README → "Releasing the runtime" (signed manifest) and the `v*` tag workflow.

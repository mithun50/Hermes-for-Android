# Third-party software

The app itself is Apache-2.0 ([LICENSE](LICENSE)). It bundles or downloads the following.

## Bundled in the APK
| Component | License | Source |
|---|---|---|
| PRoot 5.1.107 (Termux build), loader | GPL-2.0-or-later | https://github.com/termux/proot (exact package versions + sha256 in `scripts/proot.lock`; prebuilt from the Termux package repository) |
| libtalloc 2.5.0 | LGPL-3.0-or-later | https://talloc.samba.org · https://github.com/termux/termux-packages |
| libandroid-shmem 0.7 | BSD-3-Clause | https://github.com/termux/libandroid-shmem |
| Termux terminal-view / terminal-emulator v0.118.3 | Apache-2.0 | https://github.com/termux/termux-app |
| AndroidX, Jetpack Compose, Kotlin, kotlinx | Apache-2.0 | https://developer.android.com/jetpack |
| Rust crates (see `rust/Cargo.lock`) | MIT / Apache-2.0 (and compatible) | crates.io |

PRoot and talloc are separate executables/libraries loaded at runtime; their source is available at the links
above. If you need the exact corresponding source for a release, open an issue and we'll provide it.

## Downloaded at first run (not in the APK)
| Component | License |
|---|---|
| Hermes Agent (Nous Research) | MIT — https://github.com/NousResearch/hermes-agent |
| Debian packages in the base layer | Various free licenses — https://www.debian.org/legal/licenses/ |
| CPython (python-build-standalone via uv) | PSF-2.0 |
| Python packages from Hermes' `uv.lock` | Various OSI licenses |

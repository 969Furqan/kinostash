# Licences and third-party components

## In short

- **Kinostash's own source code** (this repository) is under the [MIT licence](LICENSE).
- **The apps as released** (the Windows installer, the Linux package and the Android APKs, from
  version 0.17.0) include libmpv and FFmpeg, which are under the GPL, and the Slint UI toolkit, used
  under the GPL-3.0. **The released apps are therefore distributed under the
  [GNU General Public License version 3](rust/COPYING-GPL-3.0.txt)** (GPL-3.0). MIT code may be
  combined into a GPL program, so nothing changes for the source here: you may still use it under MIT.
- **Source code:** everything needed to rebuild a release is available for at least three years
  after it, from the same GitHub release:
  - Kinostash: the "Source code" archives of the release (or the `v<version>` tag of this repository).
  - The GPL/LGPL libraries in the packages: the `kinostash-<version>-gpl-sources.tar` file of the
    release (libmpv-android's build scripts and the mpv and FFmpeg sources they pin for Android; the
    MSYS2 source packages of the libmpv build and every (L)GPL library it uses for Windows), with a
    list of what's in it.
  - If a file is missing, ask (see [README](README.md)) and you will be sent the source.
- Each package carries this file, the GPL-3.0 text and the list of Rust crates it contains
  (`THIRD_PARTY_CRATES.txt`): Linux in `/usr/share/doc/kinostash/`, Windows in the program's
  `licenses` folder, Android inside the APK (`assets/licenses/`) and on Settings → About.

## Rust apps (released from 0.17.0)

| Component | How it is used | Licence | Source |
|---|---|---|---|
| [mpv / libmpv](https://mpv.io) | Video player engine, loaded at run time | GPL-2.0-or-later (with FFmpeg's GPL parts: GPL-3.0-or-later builds) | [mpv-player/mpv](https://github.com/mpv-player/mpv) |
| [FFmpeg](https://ffmpeg.org) | Decoding, used by libmpv | GPL-3.0-or-later builds (LGPL-2.1-or-later core) | [ffmpeg.org](https://ffmpeg.org/download.html) |
| [libmpv-android](https://github.com/jarnedemeulemeester/libmpv-android) (`dev.jdtech.mpv:libmpv` 0.5.1) | libmpv, FFmpeg and their libraries for Android, in the APK | GPL-3.0-or-later | its repository, and the gpl-sources file of each release |
| [MSYS2](https://www.msys2.org) `mingw-w64-ucrt-x86_64-mpv` and the libraries it needs | libmpv for Windows, in the installer | GPL/LGPL/permissive, per library (listed in `licenses/windows-libraries.txt`) | [MSYS2 source packages](https://repo.msys2.org/mingw/sources/), and the gpl-sources file of each release |
| Linux: the system's `libmpv2` | Installed by the package manager, not shipped | GPL | your distribution |
| [Slint](https://slint.dev) | User interface | GPL-3.0-only (chosen from its GPL-3.0 / royalty-free / commercial licences) | [slint-ui/slint](https://github.com/slint-ui/slint) |
| [Skia](https://skia.org) (via `skia-safe`), Android | Drawing the UI on Android | BSD-3-Clause | [rust-skia](https://github.com/rust-skia/rust-skia) |
| Other Rust crates (about 640) | Networking, TLS, images, fonts, … | MIT, Apache-2.0, BSD, ISC, Zlib, Unicode, … (all GPL-compatible) | listed with sources in [`rust/THIRD_PARTY_CRATES.txt`](rust/THIRD_PARTY_CRATES.txt) |
| [nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile) `libnode.so` v18.20.4 | Runs the streaming server on Android (SHA-256 pinned) | MIT (Node.js licence) | its repository |
| Node.js (desktop) | Downloaded on first use to run the streaming server | MIT | [nodejs.org](https://nodejs.org) |
| Android NDK `libc++_shared.so` | C++ runtime | Apache-2.0 with LLVM exception | [LLVM](https://github.com/llvm/llvm-project) |
| AndroidX Core, WorkManager | Android helpers (notifications, background checks) | Apache-2.0 | [androidx](https://github.com/androidx/androidx) |

## Kotlin app (source in `app/`, `desktop/`, `shared/`; released up to 0.16.2)

| Component | How it is used | Licence |
|---|---|---|
| Android NDK `libc++_shared.so` | Bundled C++ runtime needed by `libnode.so` | Apache-2.0 with LLVM exception |
| [AndroidX Media3](https://github.com/androidx/media) (ExoPlayer) | Video player | Apache-2.0 |
| Jetpack Compose, AndroidX, Kotlin coroutines | UI and app framework | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp) | HTTP client | Apache-2.0 |
| [Coil](https://github.com/coil-kt/coil) | Image loading | Apache-2.0 |
| [Timber](https://github.com/JakeWharton/timber) | Logging | Apache-2.0 |
| libVLC (Windows desktop) | Video player | LGPL-2.1-or-later |

**Not included in this repository or the APK:** Stremio's streaming server (`server.js`). Kinostash
downloads it at runtime from Stremio's own download server (`dl.strem.io`) and runs it on the device,
the same way Stremio's desktop apps obtain it. It remains subject to Stremio's terms.

Kinostash is not affiliated with or endorsed by Stremio. Addons are third-party services chosen by the user.

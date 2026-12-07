# Kinostash

**Watch and download your Stremio addon streams on Android, including torrents, and keep them for offline viewing.**

Kinostash is an independent, open-source Android and desktop player for the [Stremio addon](https://github.com/Stremio/stremio-addon-sdk)
ecosystem (Cinemeta, Torrentio, OpenSubtitles, …). It plays streams through **Stremio's own streaming server**, so streams
start and buffer like the official app, and adds what the official app lacks: **real offline downloads**.

> Not affiliated with Stremio. Only stream and download content you have the right to.

## Features

- **Browse & search** every catalog from your addons; movie and series pages with seasons and episodes.
- **Streams from all your addons** in one list, sorted by quality and seeders, with quality filters.
- **Watch now**: torrents stream through Stremio's official streaming server running on the phone; direct (debrid) links play directly.
- **Download for offline**: one tap per stream. Downloads run in the background, resume after interruptions,
  pause automatically while you stream, and respect a **Wi-Fi only** switch. Grouped by series/movie and season.
- **Offline playback** with resume position. Picking a stream you've downloaded plays the local file.
- **Subtitles** from your subtitle addons, plus the video's own audio/subtitle tracks.
- **Continue watching** row (stored on the phone only).
- **Stremio account import** (optional): sign in once to import the addons you installed in Stremio.
- **Self-updating streaming server**: Kinostash follows the server version Stremio ships and rolls back automatically if an update fails.

## Desktop (Windows and Linux)

The desktop app has the same features with a mouse-and-keyboard layout (sidebar, right-click menus,
keyboard shortcuts in the player). Download `kinostash-<version>-windows-x64.msi` or
`kinostash-<version>-linux-amd64.deb` from the [latest release](../../releases/latest).

- On first play, Kinostash downloads the official Node.js runtime (checked against pinned SHA-256
  hashes) to run Stremio's streaming server, the same way the Android app does.
- The Windows installer includes libmpv for playback. On Linux the .deb depends on libmpv.
- Windows installer signing: see the [code signing policy](CODE_SIGNING.md). Free code signing
  provided by [SignPath.io](https://signpath.io), certificate by [SignPath Foundation](https://signpath.org).

## How it works

Both apps are one Rust program (`rust/`) with a [Slint](https://slint.dev) interface:

```
rust/
 ├─ core/      Stremio addon client, addon list, account import, history, downloads, groups,
 │             the streaming server (Stremio's server.js on Node, auto-updated), libmpv player
 ├─ app/       Slint UI for desktop and Android; packaging (MSI, .deb)
 └─ android/   Android shell (Gradle): NativeActivity, services, libmpv, nodejs-mobile,
               node-launcher/ (tiny C launcher that runs libnode.so as a process)
relay/         Watch-party relay server
```

`server.js` is **not** in this repository: the app downloads it from Stremio's download server on first use
(the pinned baseline version is SHA-256 checked) and runs it locally. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Build

Desktop (Rust stable, libmpv development files):

```bash
cd rust && cargo run --release -p kinostash-app
```

Android (JDK 17, Android SDK platform 35, NDK 29.0.14206865, `cargo install cargo-ndk`, Rust targets
`aarch64-linux-android armv7-linux-androideabi`):

```bash
rust/android/gradlew -p rust/android :app:assembleRelease   # unsigned unless signing variables are set
```

`libnode.so` (nodejs-mobile v18.20.4) is downloaded and checksum-verified automatically during the build.

Release signing uses a private keystore passed through environment variables (never commit it):

| Variable | |
|---|---|
| `KINOSTASH_KEYSTORE` | path to the `.jks` file |
| `KINOSTASH_KEYSTORE_PASSWORD`, `KINOSTASH_KEY_ALIAS`, `KINOSTASH_KEY_PASSWORD` | keystore credentials |

On GitHub, set repository secrets `KINOSTASH_KEYSTORE_BASE64` (base64 of the `.jks`) and the three variables above.
Releases are published by the **Release** workflow (see [RELEASING.md](RELEASING.md)).

Rebuild the launcher (optional, binaries are committed):
`NDK=… NODE_LIBS=… rust/android/node-launcher/build.sh rust/android/app/src/main/jniLibs`.

## Code signing policy

Free code signing provided by [SignPath.io](https://signpath.io), certificate by
[SignPath Foundation](https://signpath.org). Details, team roles and the privacy policy:
[CODE_SIGNING.md](CODE_SIGNING.md) and [PRIVACY.md](PRIVACY.md).

## License

The source code is [MIT](LICENSE) © 2026 Furqan Azhar. The released apps include GPL components (libmpv, FFmpeg, Slint under GPL-3.0) and are distributed under the [GPL-3.0](rust/COPYING-GPL-3.0.txt); their full source, third-party libraries included, is attached to each release. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

# Kinostash

**Watch and download your Stremio addon streams on Android, including torrents, and keep them for offline viewing.**

Kinostash is an independent, open-source Android player for the [Stremio addon](https://github.com/Stremio/stremio-addon-sdk)
ecosystem (Cinemeta, Torrentio, OpenSubtitles, …). It plays streams through **Stremio's own streaming server**, so streams
start and buffer like the official app, and adds what the official app lacks: **real offline downloads**.

> Not affiliated with Stremio. Only stream and download content you have the right to.

## Features

- **Browse & search** every catalog from your addons; movie and series pages with seasons and episodes.
- **Open from a link**: share an IMDb, Letterboxd, TMDB, Netflix, YouTube… link with Kinostash (or paste it into search) and its title opens.
- **Streams from all your addons** in one list, sorted by quality and seeders, with quality filters.
- **Easy on mobile data**: choose how much an hour may take, and Play picks copies that fit.
- **Watch now**: torrents stream through Stremio's official streaming server running on the phone; direct (debrid) links play directly.
- **Download for offline**: one tap per stream. Downloads run in the background, resume after interruptions,
  pause automatically while you stream, and respect a **Wi-Fi only** switch. Grouped by series/movie and season.
  Keep them on the phone or its memory card (on Windows: in any folder), and move them when space runs low.
- **Offline playback** with resume position. Picking a stream you've downloaded plays the local file.
- **Plays what your phone can't**: decoders of its own for ten-bit video (donghua, anime) and for Dolby's and DTS's sound.
  A small picture over the seek bar shows where you're jumping to.
- **On your TV**: most TVs (Samsung, LG, Sony, Panasonic, Philips, …) play films that Kinostash hands them over your home
  network, without an app on them, with the phone or PC as the remote. Android TV has [an app of its own](#android-tv).
- **Subtitles** from your subtitle addons, plus the video's own audio/subtitle tracks. Anime subtitles look the way they were made.
- **Continue watching** row (stored on the phone only).
- **Stremio account import** (optional): sign in once to import the addons you installed in Stremio.
- **Self-updating streaming server**: Kinostash follows the server version Stremio ships and rolls back automatically if an update fails.

## Desktop (Windows)

The desktop app has the same features with a mouse-and-keyboard layout (sidebar, right-click menus,
keyboard shortcuts in the player). Download `kinostash-<version>-windows-x64.msi` from the
[latest release](../../releases/latest).

- On first play, Kinostash downloads the official Node.js runtime (checked against pinned SHA-256
  hashes) to run Stremio's streaming server, the same way the Android app does.
- The Windows installer includes libVLC for playback.
- Windows installer signing: see the [code signing policy](CODE_SIGNING.md). Free code signing
  provided by [SignPath.io](https://signpath.io), certificate by [SignPath Foundation](https://signpath.org).
- Run from source: `./gradlew :desktop:run` (add `-PrunArgs=/path/to/video.mkv` to open a file).

## Android TV

A lightweight TV app driven entirely by the remote, laid out like Crunchyroll's TV app: a side menu
(Search, Home, My List, Settings), a large header that follows the title in focus, rows of cards, title
pages with seasons and episodes, and a player with Skip intro, Up next and audio/subtitle panels. It has
the phone's library, Stremio sync, addons and player engine, but no downloads. Download
`kinostash-tv-<version>-arm32.apk` (most TVs and streaming sticks) or `-arm64.apk` from the
[latest release](../../releases/latest); it updates itself like the phone app.

Code layout: `shared/` holds everything the apps use (data, sync, downloads, screens);
`app/` is Android, `desktop/` is the desktop app, and `tv/` is the TV app (its own screens on top of
the phone's Android code, shrunk in release builds).

## How it works

```
Kinostash (Kotlin, Jetpack Compose, Media3)
 ├─ data/       Stremio addon protocol client, addon list, Stremio account import, watch history
 ├─ server/     Runs Stremio's server.js on nodejs-mobile in its own process; auto-updates it
 ├─ downloads/  Download queue: reads the torrent through the local server into a file (Wi-Fi only, resume)
 ├─ cast/       Films on TVs in the home network (DLNA/UPnP): finds them, hands them the film, leads them
 ├─ player/     Media3 ExoPlayer: torrents via 127.0.0.1:11470, direct links, local files
 └─ ui/         Home, Search, Details, Streams, Downloads, Settings
node-launcher/  Tiny C launcher that runs libnode.so as a process (built with the Android NDK)
```

`server.js` is **not** in this repository: the app downloads it from Stremio's download server on first use
(the pinned baseline version is SHA-256 checked) and runs it locally. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Build

Requirements: JDK 17+, Android SDK (platform 35).

```bash
./gradlew assembleDebug          # debug APK (app/build/outputs/apk/debug)
./gradlew assembleRelease        # release APKs; unsigned unless signing variables are set
```

`libnode.so` (nodejs-mobile v18.20.4) is downloaded and checksum-verified automatically during the build.

Release signing uses a private keystore passed through environment variables (never commit it):

| Variable | |
|---|---|
| `KINOSTASH_KEYSTORE` | path to the `.jks` file |
| `KINOSTASH_KEYSTORE_PASSWORD`, `KINOSTASH_KEY_ALIAS`, `KINOSTASH_KEY_PASSWORD` | keystore credentials |

On GitHub, set repository secrets `KINOSTASH_KEYSTORE_BASE64` (base64 of the `.jks`) and the three variables above;
the **Build** workflow then publishes signed APKs as artifacts.

Rebuild the launcher (optional, binaries are committed): `NDK=… NODE_LIBS=… node-launcher/build.sh app/src/main/jniLibs`.

## Code signing policy

Free code signing provided by [SignPath.io](https://signpath.io), certificate by
[SignPath Foundation](https://signpath.org). Details, team roles and the privacy policy:
[CODE_SIGNING.md](CODE_SIGNING.md) and [PRIVACY.md](PRIVACY.md).

## License

[MIT](LICENSE) © 2026 Furqan Azhar. Third-party components: see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

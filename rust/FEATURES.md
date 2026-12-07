# Kinostash → Rust: feature list

The Kotlin app (`shared/`, `app/`, `desktop/`) is being rewritten in Rust, one feature at a time,
in this order. Each item is ported with its behaviour, its stored-data format (so existing users keep
their library, history, downloads and settings) and its tests. The Kotlin app stays in place and keeps
shipping until the Rust app covers everything.

Stack: Rust core (`kinostash-core`: tokio, reqwest/rustls, serde_json), Slint UI shared by Android and
desktop (`kinostash-app`), libmpv for playback on every platform. The relay (`relay/`, a Cloudflare
Worker) is server-side and stays in JavaScript.

Legend: `[x]` done · `[~]` in progress · `[ ]` to do

## 0. Foundation
- [x] 0.1 Cargo workspace (`rust/`), crates `kinostash-core` and `kinostash-app`, CI job (fmt, clippy, tests)
- [x] 0.2 Platform trait (data/cache/downloads dirs, toast, open URL, share text, online/unmetered, start downloads)
- [x] 0.3 Prefs store, same `.properties` files as the desktop app (`<data>/prefs/<name>.properties`)
- [x] 0.4 Shared HTTP client (timeouts, User-Agent), atomic file replace, JSON file helpers

## 1. Core data
- [x] 1.1 Models: Addon, CatalogDef, MetaPreview, Video, MetaDetail, StreamItem (seeders, size, quality, key), SubtitleItem
- [x] 1.2 Addon protocol client: manifest URL normalising, manifest parsing, catalog (search/genre/skip), meta, streams, subtitles
- [x] 1.3 Addon repository: `addons.json`, default addons, install/remove/reorder/replace, home catalogs, search, aggregated meta/streams/subtitles
- [x] 1.4 Anime ids (Fribb anime-lists, weekly refresh, `anime_ids.txt`)
- [x] 1.5 App settings (every setting and enum: quality, player, seek, swipes, auto-delete, relay, home rows, subtitles, updates…)
- [x] 1.6 Library + categories (`library.json`, `library_categories.json`)
- [x] 1.7 Watch history: resume points, continue watching, watched marks (`watch_history.json`)
- [x] 1.8 Search history (`search_history.json`)
- [x] 1.9 Stream picker and quality preference
- [x] 1.10 Watched bitfield (stremio-core compatible)
- [x] 1.11 Stremio account: login, register, logout, addon collection, library datastore get/put
- [x] 1.12 Watch sync with Stremio (two-way, last change wins, first-sync merge, debounced push)
- [x] 1.13 After-sign-in sync (addons both ways, library both ways, watched)
- [x] 1.14 Upcoming episodes for library series (`series_schedule.json`)
- [x] 1.15 Upcoming movies (relay TMDB catalog + installed catalogs, grouped by month)
- [x] 1.16 Home rows and tabs: row list, effective types, order, on/off, genres, row loading (up next, new episodes, because you watched, latest, catalogs, genres, anime, library, downloaded)
- [x] 1.17 Core: wires everything together at start (library push, account pull on start)

## 2. Streaming server
- [x] 2.1 Server URLs (torrent URL with trackers, download flag)
- [x] 2.2 Server updater: pinned baseline + SHA-256, Stremio Service version discovery, candidate/good/bad versions, validation
- [x] 2.3 Node streaming server process: launch order, pid file, log file, readiness, rollback, restart
- [x] 2.4 Node runtime: official Node download with pinned SHA-256 (desktop); nodejs-mobile launcher (Android)

## 3. Downloads
- [x] 3.1 Download item + store (`offline_downloads.json`, atomic writes, restart re-queues)
- [x] 3.2 Download engine: queue (2 at a time), Wi-Fi only, pause while streaming, range resume, retry with backoff, server speed caps, torrent stats, finish/rename, release torrent
- [x] 3.3 Offline downloads API: enqueue, completed file for a stream, pause/resume/delete, position
- [x] 3.4 Offline subtitles saved with downloads
- [x] 3.5 Auto-clean of watched downloads (delay, movies, only when storage is low)
- [x] 3.6 Byte formatting

## 4. Groups and watch parties
- [x] 4.1 Group crypto: PBKDF2 derive (id/key/token), AES-256-GCM, invite codes, legacy tokens
- [x] 4.2 Relay connection: WebSocket, auth, reconnect with backoff, pending queue, clock offset
- [x] 4.3 Groups: create/join/join by code/leave/rename, members, auto-download shared downloads, auto-join parties (`groups.json`)
- [x] 4.4 Watch party session: follow/lead sync, rate nudging, buffering hold, chat, reactions, presence

## 5. Player
- [x] 5.1 Subtitles: SRT/VTT parser, delay shift, language names
- [x] 5.2 libmpv player core (desktop and Android): load URL/file, tracks, subtitles, seek, rate, events, software rendering, player session (resume, progress, torrent status, switch source, party)
- [~] 5.3 Player UI: controls, seek bar, double-tap seek, swipe brightness/volume/seek, tracks, subtitle style/delay, resume, history updates, party overlay — desktop done (OpenGL video under the UI, software fallback with KINOSTASH_VIDEO=sw, controls, keys, mouse gestures, menus for tracks/delay/style/speed/sources, fit, fullscreen, VLC hand-off, party start/label, chat panel); phones: tap toggles the controls, compact top bar, no volume slider — double-tap seek and swipes still to try on a real phone (the emulator here is too slow)
- [x] 5.4 libmpv on Android: libmpv (dev.jdtech.mpv 0.5.1, GPL) packaged; mpv draws with the GPU into a SurfaceView behind the see-through UI (vo=gpu, gpu-context=android), with MediaCodec decoding; it lets go of the surface when the app goes to the background; software rendering stays as a fallback when there's no surface — verified on an emulator
- [x] 5.5 External players (VLC, MX, mpv, Just Player, ask every time): shared request, desktop VLC, Android intent (FileProvider for downloads) and keep-alive service

## 6. App updates
- [x] 6.1 Release check from GitHub Releases, version compare, frequency
- [x] 6.2 Desktop install (MSI / .deb), download once and resume
- [x] 6.3 Android install (APK download, SHA-256 verify, installer hand-off, background check): download/verify/check, ABI asset choice, same-key signature check, PackageInstaller, and a check twice a day while the app is closed (WorkManager → Rust) with a notification

## 7. UI (Slint, shared)
- [x] 7.1 Theme and components (poster cards, rows, buttons, dialogs, snackbar)
- [x] 7.2 Root navigation: tabs with their own stacks, back handling, start page
- [x] 7.3 Home: tabs (All/Movies/Series/Anime/Upcoming), rows, search with history and type filter (poster menu opens the title until the menu sheet lands with 7.5)
- [x] 7.4 Catalog ("See all") with genre filter and paging
- [x] 7.5 Title details: info, seasons/episodes, filters/sort, watched marks, library and categories, next episode
- [x] 7.6 Streams: list, quality filters, play, download, play local copy
- [x] 7.7 Library: categories, filters, search
- [x] 7.8 Downloads: grouped by title (episode order), live progress and status, play/watch now, pause/resume/retry, delete (all, with confirmation), show in folder, open/change the downloads folder, free space (Wi-Fi only stays a mobile setting, with 8.2)
- [x] 7.9 Groups: list, create/join (username + password, or an old invite code), your name, relay address, group page (invite copy/share, members, shared downloads with download/play/stop sharing, auto-download, auto-join, rename, leave), party card and join, "started a watch party" banner, auto-join, party chat panel beside the video (messages, reactions, everyone-can-control)
- [x] 7.10 Settings: general, home rows (genres, order, on/off), player, subtitles (live preview), downloads (folder, auto-delete), app updates, Stremio account (sign in / create, sync), addons (+ recommended catalogs), groups (relay, your name), streaming server (status, log), about — two panes on wide windows (new-episode notifications stay with 8.2)
- [x] 7.11 Upcoming calendar (episodes and movies) (Library: Upcoming / New episodes; Home: Upcoming movies)
- [x] 7.12 Desktop layout: sidebar (bottom bar on narrow windows), right-click menus on posters and categories, keyboard shortcuts (Esc / Alt+← back, Ctrl+1…5 tabs, Ctrl+F or / search, player keys)

## 8. Platform and packaging
- [x] 8.1 Desktop app: window (title shows download progress), keep awake while playing, background downloads (resumed at start, watched ones auto-deleted), open a file or http(s) link from the command line, update check every 6 h with a snackbar, on close: stop player and server, install a ready update
- [~] 8.2 Android app: NativeActivity + Slint (rust/android), JNI bridge (toasts, links, share, network, keep screen on), foreground download service with progress notification, back button, settings migration on first start, crash reports, system bar insets, phone layouts; new-episode and update notifications twice a day while closed (core/src/background.rs via WorkManager); runs on an emulator (UI, touch, Downloads, playback) — still to do: trying it on a real phone
- [x] 8.3 Data migration from the Kotlin app: desktop needs none (same folders and formats); Android SharedPreferences XML → prefs files (core/src/migrate.rs), run at first start; the APK keeps the package name app.kinostash.android
- [x] 8.4 Packaging and CI: rust-package.yml builds the Linux .deb, the per-user Windows MSI (same UpgradeCode, libmpv from MSYS2) and the signed APKs; release.yml publishes them from 0.17.0 with the Kotlin apps' asset names, signing key and package ids (launcher alias, old jobs cancelled), so the Kotlin apps update to them in-app; GPL-3.0 for the packages (GPL text, notices and crate list shipped, About links, gpl-sources archive per release); dry runs build without publishing

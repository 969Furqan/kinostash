# UI iteration log

Iterative passes over the screens to make Kinostash snappier and nicer. Screens can be looked at
without a phone: `KS_SHOTS=/some/dir ./gradlew :desktop:test --tests '*ScreenshotTest*'` renders the
shared (Android) screens to PNGs at phone size with real addon data (`KS_SHOTS_ONLY=home,detail-series`
for a few).

## Pass 1: recomposition (all screens)

- Download progress and resume-point saves update their flows several times a second. Home, the
  catalog grid, Library, title pages, Streams, the auto-delete settings and every desktop poster
  collected the whole list, so each tick redrew them (and each poster scanned every download).
  They now collect only what they show (`collectDerived`, `rememberDownloadedMetaIds`,
  `WatchHistory.watchedIds`); title pages collect only their own title's downloads and history.
- `WatchHistory.isWatched` is a set lookup instead of a scan of the whole history.
- Addon catalog rows on Home no longer collect history at all.
- Auto-delete settings no longer read file sizes from disk on every progress tick.
- Library looks up each title's next episode once per refresh instead of a scan per poster.

## Pass 2: Downloads and Streams

- Downloads is a lazy list (only what's on screen is laid out), with titles downloading now first
  and titles where everything failed last. The header shows live speed and free space, and has
  **Pause all / Resume all**. A proper empty state (`EmptyState`, reusable).
- Streams: the title loads when the page is opened directly; cards are denser (no separate play
  icon, two description lines) with size and seeders always in the top line; "Play · 1080p" no
  longer wraps. Stream quality/size/seeders are parsed once per stream with precompiled patterns
  (they were re-parsed, and the regex recompiled, on every sort comparison and redraw).
- Bottom navigation labels never wrap.
- The title-details cache keeps the 48 latest titles and is thread-safe (it grew without limit).

## Pass 3: images and title pages

- One image setup for both apps (`Images.install`): posters fade in (150 ms) instead of popping,
  memory for pictures is capped at 15% of the app's memory, and a 256 MB disk cache keeps posters
  across restarts. Before, each platform used Coil's defaults.
- **Play in one tap (new):** movie pages have **Play** (your downloaded copy, or the best stream by
  your quality setting) next to **Choose stream**; series pages have **Resume S1E3 / Next: S1E4 /
  Play S1E1** above the seasons. The button shows "Finding a stream…" while it looks.
- Horizontally scrolling chip rows (Home tabs, seasons, Library tabs) fade out at the edge instead
  of cutting a chip in half (`Modifier.fadeEnd`).

## Pass 4: Groups and empty states

- Groups: "Your name" was squeezed beside the Create/Join buttons and wrapped a few letters per
  line on phones. It's now its own row (initial, name, Edit); Create and Join share the width. A
  running party's "Join party" button sits under the group's details instead of squeezing them.
- Empty and error screens use one `EmptyState` (icon, what's missing, what to do): no groups, empty
  library, no downloads, search with no results (names the query).
- **Try again** where a load can fail: a title that didn't load (with a back button, which was
  missing) and a stream list that came back empty.

## Pass 5: player and desktop library

- The Android app now builds here too (Android SDK in /opt/android-sdk), so shared changes are
  checked against both apps; the Android unit tests pass except LaunchTest's update check, which
  expected no newer release than the build (0.18.1 is out; fixed by merging main's VERSION bump).
- Android player: subtitles are their own composable, so a new subtitle line redraws only the
  subtitles instead of the whole player UI (gesture layers, controls); the subtitle style is
  applied when it changes, not on every line.
- Desktop Library: the grid collects only the watch order and watched titles, not every resume
  point save; the History tab collects history itself.

## Pass 6: Continue watching

- **Remove from Continue watching (new):** long-press a Continue watching poster on Android
  (Remove / Open) or right-click it on desktop. Only the resume points go; watched episodes stay
  watched (`WatchHistory.dismissContinue`, tested in `WatchHistoryTest`).

## Pass 7: Home rows and desktop Downloads

- Home rows declare a `contentType`, so scrolling reuses row compositions. (Row scroll positions
  were already kept: `LazyRow`'s default state is saveable inside a keyed lazy list.)
- Desktop Downloads matches the phone: downloading first, failed last, live speed, **Pause all /
  Resume all**, and free space is read from the disk when a download finishes, not on every tick.
- The screenshot harness also draws the desktop Downloads page (`desktop-downloads`).

## Pass 8: loading states

- "See all" catalogs open on a grid of poster-shaped blanks instead of a lone spinner; the first
  page lands in place. Later pages still show a spinner at the bottom.
- Searching shows two rows shaped like the results instead of a spinner.

## Pass 9: Home hero

- Home (phone) opens on a featured banner: the first catalog's top titles, with backdrops and logos
  straight from Metahub, so it needs no extra details request. It moves on every 8 s and pauses
  while you swipe. Details and Library buttons are on the banner.
- Poster titles take a fixed two-line block, so a one-line title's subtitle sits right under it
  and rows stay aligned.

## Pass 10: speed, sources, player

- Search and stream lists fill in as each addon answers (`fanOut`), with recent results kept and
  shared between a prefetch and the screen (`ProgressiveCache`). A thin bar shows while slower
  addons are still answering.
- Streams from every addon are merged by `StreamAggregator`: one entry per torrent file (credited
  "Torrentio +1"), every addon's trackers combined, cams hidden, sorted by quality then seeders.
  TorrentsDB is bundled.
- Torrents: public trackers plus DHT on every play URL (the server replaces its own peer sources
  with the `tr` list, so DHT has to be in it), the torrent is created on Play, the server is
  started when a title opens, and Stremio's Fast torrent profile is the default.
- Desktop player: one native copy per frame into the bitmap, frames capped at screen size,
  hardware decoding, and only the video canvas redraws per frame. Android: 1.5 s start buffer.
- Up next card for series in both players.
- Title page (phone): taller backdrop with the title's logo, which replaces the plain-text name
  when there is a logo.

## Pass 11: desktop banner, catalog grid

- `Artwork` (Metahub backdrop/logo for IMDb ids) is shared by the phone hero, the title page and
  the desktop banner. The desktop banner no longer waits for details, preloads the next backdrop
  (`Images.Preload`), pauses on hover, has side arrows, keeps a fixed description height so the
  buttons don't jump, and watches only its own title's library state.
- Catalog grid: the "near the end" check is keyed on the current grid state (it used to keep
  watching the first genre's grid), loads about three rows early, and merging pages uses a set.
- Screenshot harness draws the desktop Home (`desktop-board`).

## Pass 12: Downloads list

- Group cards show progress for paused items too (grey bar, "paused at N%"), failed titles get an
  inline Retry and paused ones an inline Resume, and every bar uses one plain `ProgressBar`
  (no gap or end dot; red for failed items).

## Pass 13: Home search always reachable

- Search field and tabs moved out of the LazyColumn into a fixed header (hairline divider once
  the list is scrolled); re-tapping the current tab scrolls to the top; a new query scrolls the
  list to its start; the remaining unkeyed items got stable keys so scroll anchoring holds while
  many addons' rows load.

## Pass 14: Library

- Sort chip (Recently added / A–Z / Next episode), counts on filter chips, filtering and sorting
  memoized outside the grid builder, a message for empty filters; watch history grouped under day
  headers with a progress strip on unfinished posters. Screenshot fixture now seeds a library.

## Pass 15: search duplicates, desktop library and downloads

- `SearchDedupe` (shared): each title once across search sections (by id, and by name + year),
  empty sections dropped, an addon's collapsed catalogs retitled "Type · Addon"; unit tested.
- Desktop Library: Next-episode sort, counts in menus, filter-aware empty message. Desktop
  Downloads: group summary with progress/failures and bulk Retry/Resume, status-coloured bars.

## Pass 16: watched status in the library

- `LibraryWatch.states` (shared, unit tested): movies watched/in progress from history; series
  watched when every aired episode (from Upcoming's schedule) is watched, else "N unwatched" with
  a share-watched bar. Used for poster labels, badges and Watched/Unwatched filters on both apps.

## Pass 17: Groups

- `Avatar` (name-coloured initials, optional online dot) for me / groups / members, stacked member
  faces on group cards; shared downloads get posters, thin status bars, Retry/Resume and a bulk
  "Download all missing"; download state collected as whole-percent derived state.

## Pass 18: Settings

- Menu regrouped into three divided list cards with one-line subtitles. Addon rows: Avatar
  fallback for missing/broken logos, friendly resource labels without wrapping (the "stray dot"
  was a third resource wrapped to a hidden line), paste-from-clipboard, remove confirmation.

## Pass 19: player gestures

- Hold-to-2× via detectTapGestures onPress (450 ms, restores the chosen speed on release, off in
  parties) with a top pill; lock mode disables taps/drags and hides controls, a tap shows an
  Unlock pill for 2.5 s.

## Pass 20: catalog grid

- `CatalogPages` LRU (12 entries, 30 min) restores loaded pages per catalog + genre; load errors
  surface as Retry rather than an empty grid; small back-to-top FAB past item 30. New `catalog`
  screenshot.

## Pass 21: title page

- Description/director/cast moved to an `AboutTitle` item after the play row (3-line clamp with
  More/Less via hasVisualOverflow, animateContentSize); `MetaDetail.trailerYt` parsed from
  Cinemeta trailerStreams/trailers and offered on phone and desktop.

## Pass 22: streams list

- `StreamItem.tags` (regex over name/description/filename), FlowRow of `StreamTag` pills (quality
  highlighted, up to 3 tech tags), source credit beside the name; `StreamAggregator` treats
  featurettes/samples/bonus discs as junk. Unit tests for both.

## Pass 23: stream filters, desktop stream tags

- Tag filter chips (only tags present in the list) combined with quality, toggle-off on re-tap;
  `StreamTag` shared with the desktop StreamsPanel, which now shows the same tag row.

## Pass 24: Home refresh, time left

- `PullToRefreshBox` around the Home list; `HomeRows.refresh()` marks the row/catalog caches stale
  (keeping data) and bumps `refreshTick`, which row and hero loaders key on. Continue-watching
  subtitles add remaining time.

## Pass 25: desktop refresh

- F5 / Ctrl+R in the main window call `HomeRows.refresh()` (+ forced episode schedule refresh);
  the board's featured loader keys on `refreshTick`; desktop Continue watching uses `timeLeft`.

## Pass 26: player time label

- Shared `TimeLabel` (length / remaining / end clock, speed-aware, persisted) used by both seek
  bars; unit tested.

## Pass 27: episode lists

- `ReleaseList`: watched check, one-tap play via `TitleActions.playBest` (meta from MetaCache or
  the addons, spinner while starting), countdown for future air times.

## Pass 28: desktop calendar

- Calendar cards: watched check and one-tap play (same flow as the phone's ReleaseList).

## Pass 29: What's new

- `WhatsNew()` (called from `UpdatePrompt`, so both apps get it): on a version change, fetches the
  GitHub release body for v<version>; `ReleaseNotes.clean` strips headings/footer, joins wrapped
  lines, bullets list items; `ReleaseNotes.Body` renders **bold**. Unit tested.

## Pass 30: desktop player keys

- New keys: [ ] speed steps, 0–9 percent seek, N next episode (UpNext.playNow), H/? toggles a
  shortcuts panel (also a keyboard button in the control bar); Esc closes the panel first.

## Pass 31: search top result

- Shared `SearchTop`: `pick` (exact / word-prefix name match, ties by how many catalogs returned
  it, then rating) and `libraryMatches` (every query word as a word start, accent-insensitive).
  Phone and desktop search show a Top result card (Open, Library toggle) and an "In your
  library" row. Unit tested; LaunchTest scrolls to its title now that the card sits above it.

## Pass 32: downloads storage

- Shared `StorageCard` (phone Downloads list and desktop Downloads page): bar split into
  unwatched / watched downloads / free (`StorageSplit.fractions`, unit tested), low-space warning,
  "Free N GB" clean-up of watched downloads via `AutoClean` with a confirmation. Recounts only when
  a download completes or something is watched (collectDerived).

## Pass 33: last played stream

- `LastStreams` (Core.lastStreams, last_streams.json, 300 newest): both player launchers record
  the stream key per videoId; phone StreamsScreen and desktop StreamsPanel pin it first
  (`pinFirst`, unit tested) with a "Last played" tag.

## Pass 34: sleep timer

- Shared `SleepTimer` (global, so it survives Up next): timed pause or end-of-episode stop.
  Both players check `consumeIfDue` in their position loops; `UpNext` skips its countdown and
  autoplay when stopping after the episode. Phone: moon icon + dialog; desktop: moon button with
  remaining time and a dropdown. Unit tested.

## Pass 35: hide watched in catalogs

- `CatalogPrefs.hideWatched` (prefs "catalog"): phone CatalogScreen chip and desktop Discover
  pill, shown only when the loaded grid has watched movies (or the option is on). The grids'
  near-end loaders keep fetching pages, so hidden titles don't leave a short grid.

## Pass 36: desktop keyboard navigation

- `DesktopShortcuts` (nav + search FocusRequester): window keys Ctrl+F/K focus search,
  Ctrl+1…8 switch sections. Search box: Esc clears first; a non-focusable Popup lists recent
  searches while the box is focused and empty (kept open while hovered so clicks land).

## Pass 37: settings search

- `SettingsIndex` (labels + keywords per `SettingsPage`, word-prefix match via `SearchTop.norm`);
  phone Settings has a search field whose results open the matching page. Unit tested, including
  that every page is reachable.

## Pass 38: desktop settings search

- Desktop SettingsPage: search field over the section list using `SettingsIndex`, limited to the
  sections that page shows (Addons and Library have their own desktop pages).

## Pass 39: group members

- GroupPage Members: online count in the section title, sorted online → host → most recently
  seen, relative `SeenLabel` (unit tested), online status in the accent colour.

## Pass 40: offline banner

- Shared `OfflineBanner` (polls `Platform.isOnline` on IO: every 10 s online, 3 s offline): in the
  phone Home's pinned header and at the top of the desktop board, with a Downloads shortcut when
  completed downloads exist. LaunchTest scrolls to the results (Robolectric counts as offline).

## Pass 41: share a title

- `ShareTitle` (name + year + IMDb/Kitsu link, unit tested): phone DetailScreen share icon
  button (system share sheet), desktop DetailPage "Copy link" (clipboard only, no file).

## Pass 42: surprise me

- `LibraryPick.pick` (unwatched from what's shown, avoids the previous pick; unit tested): phone
  Library chip after the sort chip, desktop Library button (respects type and category filters).

## Pass 43: navigation badges

- Shared `NavBadges` (active downloads via collectDerived, today's unwatched library episodes
  (unit tested), party running). Phone NavigationBar uses BadgedBox; desktop SideItem gets a
  count pill, the party dot and a TooltipArea with the Ctrl shortcut.

## Pass 44: stream links

- `StreamLinks` (magnet with name + "tracker:" sources, or the http URL; unit tested). Phone
  stream cards: long-press dialog (copy, open in another app, share); desktop stream rows:
  ContextMenuArea (copy, open). Header hint mentions the long-press.

## Pass 45: desktop history by day

- Desktop LibraryPage History: full-span day headers (dayLabel + count), posters with episode,
  clock time and "watched"; shared `dayKey`/`clockLabel` made internal for reuse. Capped at 300.

## Pass 46: time left on Resume

- Phone DetailScreen (movie and series play buttons) and desktop DetailPage (series) append
  `timeLeft(entry)` to Resume labels.

## Pass 47: desktop movie Play

- Desktop DetailPage Info: for movies without a download, a Play / "Resume · Xm left" button
  using `TitleActions.playBest` with a spinner, next to Library and Categories.

## Pass 48: download filters

- Shared `DownloadFilter` (+ `available`: only with 4+ titles and when a filter narrows the list;
  unit tested). Phone Downloads chips under the storage card; desktop pills above the groups.
  A filter that stops matching falls back to All.

## Pass 49: clear data

- General settings "Clear data": recent searches (`SearchHistory.clear`) and the image/subtitle
  cache (`Images.cachedBytes` / `Images.clearCache`: Coil memory + disk cache, cache/subs), sized
  off the main thread. Leaves the server temp and update folders alone. Indexed for search.

## Pass 50: per-show track languages (Android)

- `TrackMemory` (prefs "track_memory", audio:/sub: per metaId, "off" for no subtitles):
  `selectTrack` records the chosen track's language; the player's initial track parameters and
  the addon-subtitle auto-attach use it before the global subtitle language.

## Pass 51: per-show track languages (desktop)

- DesktopPlayer: `selectAudio`/`selectSubtitle` record to `TrackMemory` (VLC "[Language]" names
  for built-in tracks, addon language codes, "off"); playback start applies the remembered audio
  after VLC lists tracks and uses `preferredSubtitleLanguage()` for built-in and addon subtitles.

## Pass 52: desktop window memory

- `SavedWindow` (prefs "desktop" → "window": x,y,w,h,max): restored when its title bar is
  reasonably on a connected screen (`fitsOn`, unit tested); saved 500 ms after moves/resizes
  settle, keeping the floating bounds while maximized.

## Pass 53: recent-search suggestions

- `SearchTop.recentMatches` (prefix / word-start, accent-insensitive, 5 max; unit tested): phone
  search shows matching recent searches as chips at the top of the results while typing.

## Pass 54: desktop search suggestions
- The recent-searches popup under the desktop search box stays useful while typing: it lists recent searches matching the text (word starts, accents ignored) under "From your searches", via `SearchTop.recentMatches`.

## Pass 55: hide watched episodes
- `CatalogPrefs.hideWatchedEpisodes` (prefs "catalog"). Phone Library › New episodes gets a "Hide watched (N)" chip and "N to watch"; desktop Calendar gets the same pill. When everything is watched an "all caught up" message shows instead of an empty list.

## Pass 56: undo Continue watching removal
- `WatchHistory.dismissContinue` returns the entries it removed; new `restore` puts them back (no duplicates). Shared `ContinueUndo` + `ContinueUndoBar` (8 s) on phone Home and desktop Board. WatchHistoryTest covers dismiss and restore.

## Pass 57: remembered Library view
- New `LibraryViewPrefs` (prefs "library_view"). Phone Library saves filter + sort; desktop Library saves seen/type/category/sort. Stale category filters reset to All. LibraryViewPrefsTest.

## Pass 58: desktop shortcut list
- `DesktopShortcuts.help()` builds the list from the sidebar order; `ShortcutHelpDialog` toggled by F1 / Ctrl+/ in Main.kt or the top-bar Keyboard button. ShortcutHelpTest.

## Pass 59: per-show playback speed
- `TrackMemory.speed`/`rememberSpeed`/`validSpeed` (key `speed:<metaId>`). PlayerActivity applies it after building ExoPlayer and saves in `setSpeed`; DesktopPlayer sets it on each fresh `start` (1× when none) and saves in `setSpeed`. SpeedMemoryTest.

## Pass 60: forget per-show choices
- `TrackMemory` keeps a "shows" set and gains `forgetAll()`. ClearDataSection lists the count with a Forget button; new SettingsIndex entry.

## Pass 61: desktop back to top
- New `BackToTop.kt` (BoxScope extensions for LazyGridState / LazyListState). Wrapped the Discover, Library and History grids and the Board list in a Box with the button, like the phone catalog grid.

## Pass 62: downloads sort
- New `DownloadSort` (SMART / NEWEST / NAME / SIZE, saved in prefs "downloads_view"). Phone: sort chip with a menu at the start of the filter row; desktop: "Sort:" dropdown before the filter pills. Shown with 4+ titles. DownloadFilterTest.sortOrders.

## Pass 63: undo library removal
- ContinueUndo.kt replaced by `Undo.kt`: a global `Undo` (one pending action, 8 s), `ContinueUndo`, `LibraryUndo` and `UndoHost` (phone Scaffold snackbarHost, desktop Main overlay). New `Library.restore(item, categories)`. Every remove call site uses `LibraryUndo.remove`. LibraryRestoreTest.

## Pass 64: faster torrent downloads
- DownloadEngine raises `btMaxConnections` to 200 alongside the speed caps (saved and restored with them) and POSTs `/create` with `peerSearch` min 80 / max 400 before reading a torrent. `ServerUrls.createBody` takes min/max. ServerUrlsTest.

## Pass 65: multi-connection direct downloads
- New `Segments` (4 byte ranges, progress saved in `download.segments`). DownloadEngine probes with `Range: bytes=0-0`; files of 32 MB+ on hosts that answer 206 are fetched in parallel with positional FileChannel writes into a preallocated part file. A failing part cancels the others; a host refusing parts (non-206) switches that download to one connection at once. Torrents are unchanged. SplitDownloadTest runs real downloads against a local server (byte-identical, 4 connections, fallback).

## Pass 66: download queue throughput
- `Slots.count`: base 2 slots plus one per download slow (< `SLOW_SPEED` 150 KB/s) for 90 s, at most +2; running jobs over the limit are left to finish (no churn). The first queued torrent past the slots is started early via `/create` (once per hash). SlotsTest.

## Pass 67: colour themes
- Theme.kt: `AccentColor`, `BackgroundStyle` and `Appearance` (prefs "appearance", Compose state). `Accent`, `AccentDim`, `Bg`, `Surface1/2` and `Muted` became getters, so every screen follows the choice without per-screen changes; KinostashTheme rebuilds the colour scheme. Gradients that hard-coded the dark background now use `Bg`. Appearance section (swatches + background previews) in General settings, two SettingsIndex entries. Screenshot test takes a look per shot; new theme shots.

## Pass 68: text size
- `TextSize` (1.0 / 1.12 / 1.25) in `Appearance`, applied in KinostashTheme by scaling `LocalDensity.fontScale`. Chips in the Appearance section; SettingsIndex entry. DetailScreen action buttons in a FlowRow. Screenshot shots at Extra large.

## Pass 69: download status in plain words
- New shared `DownloadStatusText` (tag + tone, `timeLeft`, `friendlyError`, `detail`) and `DownloadStatusTag` composable, used by the phone DownloadRow and desktop DownloadLine (old statusLine/statusOf removed). DownloadStatusTextTest.

## Pass 70: best pick in the streams list
- Phone StreamsScreen and desktop DetailPage streams: `StreamPicker.pick` result tagged "★ Best pick" and pinned (LastStreams.pinFirst, then last played above it).

## Pass 71: overall download progress
- `DownloadStatusText.overall` (count, speed, done/total, time left once every size is known and speed is steady). Phone DownloadsHeader shows its line and a ProgressBar; desktop header uses its line. DownloadStatusTextTest.overallAcrossDownloads.

## Pass 72: smart downloads
- `WatchHistory.onFinished` (once per video watched to the end in the player; not for synced history). New `SmartDownloads` (prefs "downloads" `smart_ahead` 0–3, `nextEpisodes`, `onFinished` → `TitleActions.autoDownload` for aired, unwatched, not-yet-downloaded episodes after a downloaded one). Settings section + SettingsIndex entry. Tests in NextEpisodeTest.

## Pass 73: settings at a glance
- `SettingsPage.summary` (live text for GENERAL and DOWNLOADS, the static subtitle elsewhere), used on the phone menu and the desktop section header. Updated static subtitles.

## Pass 74: downloads with the screen off
- Android DownloadService holds a PARTIAL_WAKE_LOCK (re-armed each tick, 5 min timeout) and a WIFI_MODE_FULL_HIGH_PERF lock only while an item is DOWNLOADING; released on idle/destroy. WAKE_LOCK + ACCESS_WIFI_STATE permissions. Notification uses `DownloadStatusText.overall`. Desktop `KeepAwake.setDownloading` (system-required only, combined with the player's display request).

## Pass 75: streams in plain language
- `data/StreamLabels` (quality "4K", seed health FAST/GOOD/SLOW/POOR with labels). `StreamTag` gains `quiet` (outlined) and `dot`; shared `StreamFacts` used on the phone streams list and the desktop detail streams. Test: StreamLabelsTest.

## Pass 76: downloads at a glance
- `DownloadSort.Section` + `section(group)`; SMART orders by section (downloading, ready, unfinished, failed) and both lists show `DownloadSectionTitle` headings when more than one section is present. StorageCard copy and a visible free-space colour. `DownloadStatusText.subtitle(d, dropSize)` tidies quality names and drops the duplicate size. Tests: sortOrders extended, tidySubtitle.

## Pass 77: no slow tail on split downloads
- `Segments.steal()` splits the range with the most left (both halves at least `MIN_STEAL` / 2; ranges' `end` is now movable, locked per range); each split-download worker loops over stolen ranges after its own. Writes keep only bytes still inside the range. Saved progress is ordered by start, so resume still validates. Tests: steal unit test, slow-connection integration test.

## Pass 78: swap a stuck torrent for a better-seeded copy
- `downloads/FasterCopy`: `stuck` StateFlow fed by `pollTorrentStats` (`isStuck` after `GRACE_MS`, average below `SLOW_SPEED`, under 5 peers; cleared when polling stops), `pick` (other infoHash, at least `MIN_SEEDS`, same quality first), `switch` (enqueue the new copy with the same meta, delete the old). `FasterCopyButton` on the phone DownloadRow and desktop DownloadLine. New screenshot `desktop-downloads-tall`. Test: FasterCopyTest.

## Pass 79: the curtain loading screen
- `ui/CinemaLoader` + `LoadStage` (steps per source, stage from the status line, curtain opening per stage, facts from MetaDetail and the resume point). Desktop `LoadingBackdrop` uses it; Android shows it until `onRenderedFirstFrame` (new `firstFrame` state) and the buffering spinner only appears after it. Screenshots `loader`, `desktop-loader`. Test: LoadStageTest.

## Pass 80: watch party ready check and countdown
- `Party.lobby` (JSON "lobby") and `playingAt`/`expectedAt` that treat a future start time as the countdown. `PartySession` sends "ready" events while in the lobby, holds players at the start point, exposes `lobby` (`LobbyState`) and `countdown`; the host starts when `Lobby.shouldStart` (all present members ready, 15 s alone, 45 s at most) with `at = now + 3 s`. `WatchParties.start(lobby = true)` from both players. `PartyStartOverlay`/`PartyStartView` (ready card, film-leader countdown ring). Screenshots `party-lobby`, `party-countdown`. Test: GroupsRelayTest.readyCheckThenCountdown (two instances through the real relay).

## Pass 81: desktop search hint on one line
- TopBar search hint: one line, no wrap, ellipsis; "Search" when the box is narrower than the full hint; box `widthIn(min = 300.dp)`. TopBar made internal for screenshots `desktop-topbar-narrow` / `desktop-topbar-wide`.

## Pass 82: movie nights
- `groups/MovieNights.kt`: `MovieNight` (relay key `n:<id>`, current until 3 h after, startable from 30 min before), `NightTimes` (options, labels, countdown, reminders). `Groups.planNight` (also shares the download) / `cancelNight`, `GroupLive.nights`, reminder check every 30 s in the existing loop (announce now every 2 min via tick). `WatchParties.startNight` (lobby party, local copy first). `TitleActions.planNight` + `PlanNightDialog`; menu entries on phone and desktop; `MovieNightsSection` on the group page. Tests: NightTimesTest, GroupsRelayTest.movieNightReachesMembers. Screenshot `movie-nights`.

## Pass 83: watch nights for episodes
- `TitleActions.planNight(meta, groupId, at, video)` (episode meta with season/episode, streams for the episode id) and `nextToWatch(meta)`. `PlanNightDialog(type, id, videoId)`: an episode, or the next one for a show. Menus: show title menu (phone/desktop), episode menu (phone DetailScreen, desktop EpisodeRow). `startNight` labels "S2E3 · Title". Relay test extended with an episode night.

## Pass 84: host handoff and waiting banner
- `PartySession.stop()`: a leaving host publishes the party with the most recently present member as host (position and time refreshed, hold cleared); ends it only when alone. Sessions notice a host change (chat line, toast for the new host via `Groups.platformToast`). `PartyStartOverlay` shows `PartyWaitingPill` for "Waiting for …" statuses. Relay test extended (host leaves, guest becomes host, party continues).

## Pass 85: group watchlist with votes
- Relay keys `w:<metaId>` (suggestion) and `v:<metaId>:<memberId>` (one per vote, so concurrent votes don't race). `GroupLive.watchlist` (`WatchItem`, sorted by votes then age). `Groups.addToWatchlist` / `removeFromWatchlist` / `vote`. Menu "Suggest to a group's watchlist…" (phone TitleMenu, desktop context menu); `WatchlistSection` on the group page with vote pills and Plan (`PlanNightDialog(groupId = …)`). Test: GroupsRelayTest.watchlistVotes. Screenshot `group-watchlist`.

## Pass 86: shows watched together and alone
- `groups/Together.kt`: `Ep` (season/episode from ids, ordered), `TogetherShow` (`nextTogether`, `yourPosition`). Relay keys `t:<metaId>` (show + together point) and `p:<metaId>:<member>` (each member's furthest episode). `Groups.startTogether/stopTogether/setTogetherPoint/publishProgress/myFurthest/onEpisodeFinished` (point moves only for episodes finished in that group's party; `WatchParties.currentGroup`). `TogetherCard` on phone and desktop show pages (publishes your progress, incl. hand-marked episodes), `TitleActions.watchTogetherNow`, group page list. Tests: TogetherTest, GroupsRelayTest.showWatchedTogether. Screenshot `together`.

## Pass 87: "Watch together" row
- `TogetherRow.entries` (next together episode when the show's details are known, else "After S1E4"; most recently active first). `rememberTogetherRow()` (loads missing show details once) feeds a row on phone Home and the desktop board (All/Series/Anime tabs). Test: TogetherTest.homeRowSaysWhatsNextWithWhom.

## Pass 88: links open without freezing (0.21.59)
- Desktop `openUrl` and folder opening run on a background thread, with a quick toast and a 1.5 s double-click guard; Android posts `startActivity` after the tap so the ripple finishes, and says so if no browser is found.

## Pass 89: overflow sweep, early swap of dead torrents (0.21.60)
- Every button label gets maxLines = 1 + ellipsis; rows of buttons became FlowRow; equal-weight pairs use the new ButtonPair (side by side or stacked); headers use MainWithAction; buttons beside stretchy text use Modifier.capWidth() (at most half the row).
- New narrow-width / largest-text screenshots (phone 320dp, desktop 900-960dp) cover detail, streams, downloads, settings, groups and library.
- FasterCopy.isDead/autoSwitch: no bytes and 0 peers after 90 s -> swap once per video.

## Pass 90: single restart on Windows updates (0.21.61)
- install.cmd now polls tasklist for our PID (up to 60 s) instead of a fixed 2 s ping, retries msiexec 3x (0/3010 = success), writes install-failed.txt with the exit code on failure; the next start shows the reason as the ReadyToInstall note in the update prompt.
- Launched through wscript + install.vbs (window style 0) so no console appears; player and server stopped first.

## Pass 91: stall rescue for torrent streams (0.21.62)
- server.js keeps dead-quiet wires and (DHT) only looks up once per run; PeerSearch only re-runs from a paused state. StallWatch: buffering <16 KB/s for 15 s -> /remove + /create (min 60, max 250 peers) and reload at the same position (skipped if a download uses the torrent); still stuck 20 s later -> suggest a copy with >= max(20, 2x) seeds.

## Pass 92: catch up on shows watched together (0.21.63)
- TogetherShow.catchUp (episodes after my furthest, up to the together point) and rangeLabel; TogetherGroupCard shows the count/range and "Watch S1E4 on your own". Screenshot: together-behind.

## Pass 93: surprise me in catalogs (0.21.64)
- CatalogPick.pick (unwatched, not the last pick, rating >= 6.5 when 5+ such); dice icon in the phone catalog header, "Surprise me" button on desktop Discover; Discover filter row is a FlowRow. Screenshot: narrow-catalog.

## Pass 94: settings at the smallest size (0.21.65)
- Screenshots of every settings page at 320dp + largest text (narrow-settings-*). Addon rows and the add-link row use MainWithAction (new wholeWords = false for self-ellipsizing content); text-size chips, subtitle swatches and language chips are FlowRows.

## Pass 95: desktop pages in a narrow window (0.21.66)
- Screenshots at 900dp + largest text for Library, Discover, Calendar, Settings, Addons and Search (desktop-*-narrow). Only the Library filter row overflowed ("Recently added" cut off): it is now a FlowRow, dropping the weighted spacer so "Surprise me" follows the filters.

## Pass 96: player top bar on small screens (0.21.67)
- Phone player top bar had 11 icons (~530dp); with a 640dp landscape phone, multi-window or the party chat panel open the title collapsed and icons overflowed. BoxWithConstraints: under 640dp, Speed / Sleep / Fit / Lock / Open externally go into a MoreVert DropdownMenu (icon tinted when a sleep timer is on). Subtitle delay rows (phone and desktop) are FlowRows. PlayerUiTest opens the menu when an icon isn't in the bar.

## Pass 97: fresh peers for crawling downloads (0.21.68)
- server.js searches for peers once per torrent start, so long downloads bled peers. PeerRefresh.sample(speed, peers, bytesDone): < 32 KB/s with <= 6 peers for 75 s (bytes already received; zero-byte cases stay with FasterCopy) -> refresh, at most every 5 min. DownloadEngine.refreshPeers marks the id, GETs /{hash}/remove and cancels the read; the catch requeues it without a failure count, and resolveUrl re-creates the torrent with the wide (80-400 peers) search and resumes via Range. Tested in PeerRefreshTest.

## Pass 98: say when a download is reconnecting (0.21.69)
- The peer refresh requeues with error = DownloadEngine.REFRESH_NOTE; DownloadStatusText maps it to the "Reconnecting" tag and a "Finding more people sharing this file… · N%" detail (cleared as soon as it downloads again).

## Pass 99: keep "Wi-Fi" on one line (0.21.70)
- narrow-downloads showed "Download on Wi-" / "Fi only". Displayed strings use a non-breaking hyphen (U+2011) in DownloadsScreen, SettingsScreen, SettingsPages and DownloadStatusText; the glyph renders in the screenshot font. SettingsIndex keeps "Wi-Fi" so typing "wi-fi" in settings search still matches. Note: SplitDownloadTest failed once under full-suite load and passed 3/3 alone (timing-sensitive).

## Pass 100: download speed limit (0.21.71)
- SpeedLimit: a token bucket shared by every connection (holds at most 1 s of allowance, rate read live and cached in memory), called after each read in the single-stream and split loops. With a limit set, boostServerSpeed gives the streaming server the same cap instead of 100 MB/s. Settings → Downloads "Download speed" (No limit / 1 / 2 / 5 / 10 MB/s), plus a settings search entry. SpeedLimitTest; SplitDownloadTest now reports the item's error on failure.

## Pass 101: high contrast (0.21.72)
- Appearance.highContrast (persisted): Muted becomes #D9DCE3, Surface1/Surface2 lighten 4%/10% toward white, onSurface/onBackground go white, outline/outlineVariant brighter. Because Muted/Surface* are read from state everywhere, the whole app follows. Toggle under Text size, a settings search entry, "high contrast" in the General summary. Screenshots: contrast-downloads, contrast-detail.

## Pass 102: high contrast everywhere (0.21.73)
- Fixed light-grey text colours (#DDE0E6, #D0D3DA, #C4C8D0, #C9CDD6) over images use Color.orWhiteInContrast (8 places: HomeHero, CinemaLoader, desktop Widgets/BoardPage/DetailPage); faded Muted hints use MutedFaint (full Muted in high contrast).

## Pass 103: one-line search hints (0.21.74)
- narrow-home showed the pinned search field two lines tall (placeholder wrapped). All placeholders get maxLines = 1 + ellipsis; the Home one switches to "Search" via onTextLayout.hasVisualOverflow when the tab's hint doesn't fit.

## Pass 104: skip barely-shared copies (0.21.75)
- StreamPicker.pick (quality preference): the first quality in order whose best torrent has < 5 seeds is held as a fallback, and the next quality whose best is direct or has >= 20 seeds wins. Covers play-best, download-best and smart downloads. Screens checked: narrow-search (phone, largest text) and contrast-desktop-detail, no fixes needed.

## Pass 105: split torrent downloads (0.21.76)
- downloadSplit was direct-links only; torrents read the server stream sequentially, so server.js prioritised pieces around a single position. Now torrents go through probeRanges/downloadSplit too (4 ranges + work stealing), with the stats poller (peers, PeerRefresh, FasterCopy) started before either path. In-progress single-stream .part files keep the single path. Not yet tried against a live swarm; the split path's SplitRefused fallback covers a server that won't serve ranges.

## Pass 106: slow torrents aren't failures (0.21.77)
- With four parallel reads, one part of a thin swarm can exceed the 120 s read timeout. For torrent items a SocketTimeoutException now requeues after 5 s with REFRESH_NOTE and doesn't count towards the 8-failure limit; dead swarms are still handled by FasterCopy / PeerRefresh in the stats poller.

## Pass 107: optional Patreon support (0.21.78)
- Support.PATREON_URL (https://www.patreon.com/furqanazhar) gates a "Support Kinostash" section in Settings -> About and a dismissButton in the What's new dialog; settings search keywords patreon / support / donate. No other placements, no prompts.

## Pass 108: logo (0.21.79)
- Master docs/logo/kinostash.svg (+1024 png). Android: adaptive icon with gradient foreground/background vectors and a monochrome layer. Desktop: icons/kinostash.ico (16-256) as nativeDistributions.windows.iconFile; resources/icon.png as the Window icon (main and fullscreen player). AppIconTest checks both load.

## Pass 109: warm the best copy before Play (0.21.80)
- Core.warmBest(streams): when every addon has answered (StreamsScreen, desktop DetailPage), the StreamPicker pick is prewarmed with speculative = true (unmetered only, no active downloads). NodeStreamingServer remembers played hashes (non-speculative prewarm from the player); a speculative one not played or downloading after 2 min gets /remove.

## Pass 110: page motion + settings scroll fix (0.21.81)
- Motion.kt: forward/back (horizontal slide 1/5 + fade, emphasized-decelerate in, quick out), through (fade + 0.96 scale-in after a 70 ms beat), swap (fade + small rise), color tween. Phone Root and DesktopRoot wrap pages in AnimatedContent keyed by NavKey (tab/section, depth, page); direction from depth, tab/section change fades through; PartyInvites moved outside the animated content. Sidebar and settings-list highlights use animateColorAsState.
- Settings: one verticalScroll was shared by every sub-page. Now AnimatedContent per page with its own rememberScrollState (menu keeps a hoisted one) on phone; desktop content pane per page likewise.
- Hero dots interpolate width/colour from pager position + offset fraction (follows the finger).

## Pass 111: tab bar motion and poster press (0.21.82)
- Root bottomBar wrapped in AnimatedVisibility (Motion.barIn/barOut: slide + expand/shrink so the page makes room smoothly). Poster: MutableInteractionSource + collectIsPressedAsState -> spring scale 0.95 on the artwork (graphicsLayer), ripple off.


## 0.21.83 — Desktop hover motion
- DesktopPoster: spring lift (1.05, dips to 1.0 on press), animated shadow elevation, border colour fades via animateColorAsState, play overlay uses AnimatedVisibility (fade + scale). Default ripple replaced by the press dip.
- PosterRow arrows wrapped in AnimatedVisibility fades.


## 0.21.84 — Lists that move instead of jump
- Stream lists keyed via new `UniqueKeys.of` (repeat/blank stream keys get #2, #3…) and rows use `Modifier.animateItem()` for fade + placement; desktop rows wrapped in Box(animateItem) around the ContextMenuArea; hover background via animateColorAsState.
- Download groups (phone GroupCard + DownloadRow, desktop group Column) use animateItem.
- UniqueKeysTest added (139 tests).


## 0.21.85 — Gliding download bars
- New shared `GlidingBar`: animateFloatAsState with an 800 ms linear tween (matches the ~1 s progress tick, so motion looks continuous) plus animateColorAsState for status colour. Used by the phone ProgressBar and the desktop episode download rows.


## 0.21.86 — Season switch crossfade
- Episode rows (already keyed by video id) wrapped with `Modifier.animateItem()` on phone DetailScreen and desktop DetailPage, so a season/filter/sort change fades out old rows and fades in new ones; reorders slide.
- Desktop EpisodeRow hover/selected background via animateColorAsState.


## 0.21.87 — Downloads, Mihon-style
- Header: title + one-line status + ⋮ menu (Wi‑Fi only checkbox, Downloads at once radios; desktop also Open/Change folder). Removed Pause all text button, WifiOnlyCard, aggregate bar.
- StorageCard(compact = true): one line "X used · Y free" (+ Clear watched) and a 4 dp bar.
- ExtendedFloatingActionButton Pause/Resume, AnimatedVisibility scale+fade; phone collapses when firstVisibleItemIndex > 0 and scopes to the open group; list gets 96 dp bottom padding.
- OfflineDownloads.maxActive (prefs "max_active", 1–5, default 2) replaces const MAX_ACTIVE; engine reads it per schedule; setMaxActive kicks the queue. Settings section + search index entry.


## 0.21.88 — Subtitle crash fix, honest loading steps
- Root cause of "Out of range: -128": Media3 1.5.1 ParsableByteArray.peekCharacterAndSize narrows a UTF-8 byte with i2b then Chars.checkedCast → throws on any byte ≥ 0x80 while reading subtitle lines. Fixed upstream in 1.6.1; upgraded to 1.9.3 (newest whose minCompileSdk is 35; 1.10+ needs SDK 36).
- SubtitleCrash.isSubtitleCrash: non-IO throwable with frames in media3 text packages → reuse the existing retry-without-subtitles path. SubtitleCrashTest.
- LoadStage.of: "N connected · speed" → Buffering; "sharing/people/waiting for data/reconnecting" → Finding peers. LoadStageTest extended.


## 0.21.89 — Skip intro / credits
- shared player/SkipIntro.kt: EpisodeRef (tt:S:E / kitsu:id:E), SkipTimes (ARM id map → MAL; split seasons resolved with Kitsu episodeCount; AniSkip v2 op/ed with episodeLength; raw answer persisted per videoId and filtered ±20 s against the real length; prefetch on download enqueue), SkipLearner (prefs per metaId), JumpDetector (merges double-tap bursts, ignores jumps before 3 s of real playback and app seeks), SkipSession, SkipPill (auto-skip + Undo, hidden for credits while Up next shows).
- Android PlayerActivity/PlayerUi and desktop DesktopPlayer/PlayerWindow wired (party seeks marked as app seeks; S shortcut). Settings toggle + search entry.
- Found via live check: ConcurrentHashMap can't cache "not on AniSkip" (null) → synchronized HashMap. SkipIntroTest (6) + opt-in SkipTimesLiveCheck.


## 0.21.90 — Plain-language errors + problem reports (1.0 items 1 & 2)
- shared data/ProblemLog.kt: ProblemLog (problems.log in filesDir, 60 entries, redact URLs→host, magnets, 40-hex hashes; report = version + Platform.deviceInfo + newest first) and PlaybackProblem.explain(code, httpStatus, torrent, local) → title/detail/fixes/code.
- ui/ProblemView (shared) on Android PlayerUi + desktop PlayerWindow; PlayerActivity.showProblem/retry (HTTP status from InvalidResponseCodeException), DesktopPlayer.showProblem/retry (VLC error, generic + Retry).
- Recorded: player errors, stream server start failures, downloads failing after 8 attempts, uncaught exceptions (Android CrashReporter + desktop Main handler).
- Settings → About → Problem reports (View and send dialog: mailto DEV_EMAIL, share/copy, clear) + search entry. Platform.deviceInfo (Android: release, API, maker, model).
- ProblemLogTest (3) + "problem" screenshot.


## 0.21.91 — Backup and restore (1.0 item 4)
- shared data/Backup.kt: FILES (library, categories, history, search, addons, last_streams) + PREFS stores with typed values {t,v}; summary(); restore() swaps files atomically and replaces each restored store. Excludes stremio_account, groups, desktop paths, updater.
- Prefs.all() (Android typed, desktop text); Android SharedPrefs now read forgivingly (text → int/long/bool/set) so Windows backups can't ClassCastException.
- Platform.exportFile/importFile/restartApp: Android FilePickActivity (SAF CreateDocument/OpenDocument) + RestartActivity in ":restart" process (App.onCreate skips init there); desktop AWT FileDialog + relaunch of the installed exe.
- Settings → "Library & backup" page section; search entry. BackupTest (3), PrefsRestoreTest (Robolectric). 155 tests.


## 0.21.92 — Update path (1.0 item 5)
- VersionCodes (shared) + app/desktop build formulas: Android code major·1e6+minor·1e3+patch (old ·1e4/·1e2 collided at patch 100); MSI (major+1).minor.patch (1.0.0 → 2.0.0 > 1.21.x). VersionCodesTest (monotonic path through 0.21.100 → 1.0.0 → 2.0.0, build files mirror the rule) + app VersionCodeBuildTest (BuildConfig matches).
- apksigner audit: v0.3.0, v0.10.0, v0.19.9, v0.21.91 share cert e4287749…3126. Recorded in RELEASING.md with keystore backup note.


## 0.21.93 — First run (1.0 item 6)
- ui/Welcome.kt: FirstRun.shouldWelcome (prefs "welcome"; fresh = empty library + history, else marked done so updaters never see it), suggestedLanguage(Locale) from LANGUAGES (now internal). Full-screen Dialog (preview mode for screenshots): anime → installs anime-kitsu addon; subtitle chips; Wi‑Fi switch; Start watching; Restore a backup (Backup.summary → confirm → restore → restartApp).
- Shown from UpdatePrompt before WhatsNew (both apps). FirstRunTest (2) + "welcome" screenshot.


## 0.21.94 — Title-tinted pages
- ui/TitleTint.kt: pick(ARGB pixels) buckets vivid pixels (s ≥ 0.25, v ≥ 0.2) into 12 hues weighted s·v; needs ≥ 6% weight, returns the bucket mean at s 0.45–0.8, v 0.93. remember(url) decodes a 96×144 copy via Coil, draws it into a 24×36 ImageBitmap off the main thread, caches per URL.
- Platform.readableImage hook (Android: allowHardware(false)). Appearance.titleTint (prefs "title_tint", default on) + toggle.
- Phone DetailScreen and desktop DetailPage: animated accent (600 ms) for Play/Resume buttons + bottom glow. TitleTintTest (4).


## 0.21.95 — Split-download resilience, steadier speed
- DownloadEngine.downloadSplit: each worker retries its own range from range.next on IOException (PART_RETRIES = 3, 1 s·attempt backoff), skipping SplitRefused, cancelled calls and paused items.
- DownloadEngine.smoothSpeed (0.6 previous + 0.4 current; zero passes straight through), used by single and split paths. SmoothSpeedTest (3).


## 0.21.96 — Loading skeletons
- ui/Skeleton.kt: Modifier.shimmer() (1.4 s linear sweep, 7% white), Bone, DetailSkeleton(wide) for phone and Windows layouts.
- Used for DetailScreen/DetailPage loading and PosterPlaceholder/DesktopPosterPlaceholder. skeleton-phone/skeleton-desktop screenshots.


## 0.21.97 — More themes
- BackgroundStyle MOCHA, PLUM, FOREST (muted text tuned per shade); AccentColor LIME, SAND. Backups carry them by name. settings-general-mocha screenshot.


## 0.21.98 — Theme changes fade
- Theme.kt: Live colour states (accent, bg, surface1/2, muted) driven by animateColorAsState (450 ms) in KinostashTheme via SideEffect; getters fall back to targets before first composition. Material colour scheme built from the animated values; AccentDim derived from Surface2/Accent.


## 0.21.99 — Proportional line spacing
- Theme.kt ProportionalType: Material typography with lineHeight as em (style ratio, max 1.45), so Texts that set only fontSize no longer inherit bodyLarge's 24 sp line height.


## 0.21.100 — Title tint picks more posters
- TitleTint.pick scores each hue bucket with its two neighbours (circular) and averages the colour over all three; threshold 4% of counted pixels. Breaking Bad and Shawshank posters now tint (checked in screenshots).


## 0.21.101 — Palette covers every colour slot
- KinostashTheme: primary/secondaryContainer, tertiary, surfaceTint, surfaceDim/Bright, surfaceContainerLowest/Low/Highest, outline/outlineVariant derived from the animated palette (high contrast still overrides outlines). Fixes purple FilledTonalIconButtons in the stream list.


## 0.21.102 — Whole page takes the artwork colour
- Theme.kt: LocalPageAccent (compositionLocalOf); Accent/AccentDim are now @Composable getters reading it; AppAccent for non-composable use (player seek bar canvas). PageAccent(color) provides the local + a copied Material scheme (primary, containers, tertiary), same structure with or without a colour so the page keeps its scroll state.
- DetailScreen and DetailPage wrap their content in PageAccent.


## 0.21.103 — Storage guard for downloads
- downloads/StorageGuard.kt: shortfall(item, free, onDisk) with a 300 MB reserve (preallocated split files not counted twice), mustStop for running items (< 150 MB free), note text, ENOSPC/"not enough space" detection.
- DownloadEngine.schedule: waits with the note instead of starting; stops running ones at the reserve; one toast per 10 min. download(): disk-full errors wait instead of counting a failure.
- DownloadStatusText: "Needs space" tag and detail. StorageGuardTest (6).


## 0.21.104 — Downloads clarity
- DownloadItem.onDisk (bytesTotal when complete, else bytesDone); group sizes on both apps use it (desktop "N on disk", skipped at 0).
- Resume uses the Download icon with "Resume download" (phone card button and row, Windows row).


## 0.21.105 — Title details prefetch
- MetaCache.load/prefetch: one in-flight load per title (lazy async started after insertion into the map; removed when done, so failures aren't kept). DetailScreen/DetailPage await it.
- Poster(onPress) fires when pressed; wired for Home rows, search, catalogs, continue watching, library. DesktopPoster prefetches after 250 ms of hover.


## 0.21.106 — Episode summaries, simpler dates
- Video.overview (Cinemeta overview/description). EntryRow (phone) and the desktop episode row show it in 2 lines, MutedFaint, hidden once watched.
- episodeDate(): "d MMM yyyy" when older than a week, formatRelease otherwise. EpisodeDateTest (2).


## 0.21.107 — Animated grids
- animateItem on Library grid posters and history rows (phone), Library grid (Windows), catalog grids (phone Home catalog, Windows Discover).


## 0.21.108 — Episode tip retires after use
- AppSettings.episodeHintSeen (prefs "ep_hint_seen"), set by the phone long-press menu / selection and the Windows episode context menu; the tip is hidden from the next page open.


## 0.21.109 — Download first
- OfflineDownloads.canMoveToFront / moveToFront (addedAt = first active − 1, kick). Phone row TextButton, Windows row IconButton (VerticalAlignTop). MoveToFrontTest (3).


## 0.21.110 — Up next shows the summary
- UpNextCard: video.overview (2 lines); countdown bar animated with a 1 s linear tween. UpNext loads meta via MetaCache.load (shares in-flight loads).


## 0.21.111 — Chip choices in Downloads settings
- SettingsPages.ChoiceChips (FlowRow of FilterChips, AccentDim when selected) replaces ChoiceRow lists for concurrent downloads (1–5), smart downloads and speed cap.


## 0.21.112 — More chip choices
- ChoiceChips for start page, preferred quality and auto-delete delay (short labels + a lead-in line). Player choice keeps radio rows (long labels).


## 0.21.113 — Background preview tiles
- AppearanceSection: FlowRow of 92×64 tiles (bg, surface1 card, muted line, accent + surface2 pills; accent border + check when selected) replaces the radio list; selected description below.


## 0.21.114 — Download only while charging
- Platform.hasBattery/isCharging (Android: BatteryManager.isCharging). AppSettings.downloadWhileCharging ("dl_charging_only"); toggle shown only on devices with a battery.
- DownloadEngine.schedule: holds items with CHARGING_NOTE while unplugged (no torrent warm-up either). Status tag "Plug in"; notification lines for charging/space waits. ChargingNoteTest.


## 0.21.115 — Only while charging on Windows laptops
- DesktopPlatform: Win32_Battery.BatteryStatus via PowerShell on a daemon thread, at most every 30 s, started at launch; hasBattery = a battery reported; isCharging = status ≠ 1 (unknown counts as plugged in). Setting text made device-neutral.


## 0.21.116 — Plain search section titles
- Search type labels plural ("Movies"); SearchDedupe names any addon+type's only section "Type · Addon" (not just absorbed ones). Tests updated (+1), LaunchTest looks for "Movies · Cinemeta".


## 0.21.117 — "Done by" time for long queues
- DownloadStatusText.overall(now) adds doneBy (≥1 h: HH:mm rounded up to 5 min, "tomorrow HH:mm", else "EEE HH:mm"); line appends "done by …". eta drops "0 min". Phone header, desktop Downloads page and Android notification all use the line. Test +1.


## 0.21.118 — Reduce motion
- Appearance.reduceMotion ("reduce_motion"); Motion.forward/back/through/swap → 150 ms cross-fade, barIn/barOut → fade + expand/shrink; phone press dip and DesktopPoster hover lift off. Toggle in AppearanceSection, SettingsIndex entry. ReduceMotionTest.


## 0.21.119 — Reduce motion for pop-ups
- Motion.popIn/popOut (scale, optional tween ms), riseIn/riseOut, sideIn/sideOut: 150/100 ms fades when calm. Used by Undo, UpNext, SkipPill, phone + desktop back-to-top, Downloads FABs (phone + desktop), DesktopPoster play overlay. ReduceMotionTest +1.


## 0.21.120 — Artwork-coloured hero
- HomeHero (phone, current pager page) and desktop BoardPage Hero: TitleTint.remember(poster) → animateColorAsState 600 ms → PageAccent around the banner. Off with Appearance.titleTint.


## 0.21.121 — Home scroll-up fix, readable release names
- Cause: rows that load empty/failed weren't cached (HomeTabs.loadRow / cachedLoad skip empty), so each re-entry while scrolling up showed a full-height placeholder, refetched, then collapsed to 0 → lost scroll. HomeRows.markEmpty/markFilled/shown(rows, tab) (SnapshotStateMap, per tab, 10-min retry, cleared on refresh); HomeScreen + desktop BoardPage list only shown rows. EmptyRowsTest.
- data/ReleaseName.readable: first description line; dotted/underscored names → spaces (keeps "5.1", "H.264"), drops video extension. Phone StreamsScreen + desktop DetailPage streams (now 2 lines). ReleaseNameTest.


## 0.21.122 — Theme presets
- ThemePreset enum (accent + background, selected/apply) in Theme.kt; pill chips drawn in each preset's own background with an accent dot, above the accent picker in AppearanceSection. SettingsIndex entry. ThemePresetTest.


## 0.21.123 — Update-path check in the release pipeline (1.0 item 5)
- scripts/check-update-path.sh: apksigner verify for every APK; compares the universal APK's SHA-256 signing cert and aapt2 versionCode against the latest release's universal APK (gh api REST asset download). release.yml android job runs it before uploading. Tested locally against v0.21.121/122 (same/lower code → error).


## 0.21.124 — Retry all failed downloads
- OfflineDownloads.retryFailed(); shared FailedBar (≥2 failed, Motion.riseIn/out) under the phone header and at the top of the desktop Downloads list.


## 0.21.125 — Reduce motion for lists and the hero
- motionItem() for LazyItemScope/LazyGridItemScope (animateItem with null specs when calm) replaces every Modifier.animateItem() (phone + desktop). Phone HomeHero skips auto-advance with reduce motion.


## 0.21.126 — Pick a look on first run
- ThemePresetPicker extracted from AppearanceSection (public); Welcome adds a "Pick a look" Choice above anime/subtitles. Copy "Three quick choices" → "A few quick choices".


## 0.21.127 — Clearer poster badges
- Phone Badge 20→22 dp, desktop Chip 22→24 dp: accent fill, dark icon (accent·0.15), 1.5 dp dark ring; were dark circles with an accent icon that vanished on dark art.


## 0.21.128 — Full titles on hover (Windows)
- PosterText: onTextLayout hasVisualOverflow → TooltipArea (350 ms) with the full name; the line stays one line so rows keep equal heights.


## 0.21.129 — Continue watching removal glides
- motionItem() around phone and desktop Continue watching posters.


## 0.21.130 — Bolder text
- Appearance.boldText ("bold_text"); BolderType raises styles below Medium (Android) / SemiBold (desktop: Segoe UI has no 500) in KinostashTheme. Toggle + SettingsIndex entry; "bold-detail" screenshot.


## 0.21.131 — Download hours
- downloads/DownloadWindow (allows/clock/label/open; same hour = any time, wraps midnight). AppSettings dl_window/dl_from/dl_until. Engine gate after charging: WINDOW_NOTE → tag "Scheduled", detail with hours, Android notification "Scheduled for 01:00 (n)"; next-torrent warm-up skipped outside hours. Settings toggle + hour steppers, index entry. Overall.waiting → "n waiting". DownloadWindowTest (3).


## 0.21.132 — Export upcoming episodes to a calendar
- data/CalendarExport: RFC 5545 VCALENDAR (stable UID videoId@kinostash, all-day for midnight-UTC dates else 1 h, escaped text, 75-byte folding, CRLF); upcoming() = from a day ago on. exportCalendar() in LibraryScreen (phone Upcoming tab button; desktop CalendarPage pill). DesktopPlatform.exportFile: extension/title from the file name, .ics opened after saving. CalendarExportTest (2).


## 0.21.133 — Import a list (IMDb / Trakt / CSV)
- data/ListImport: RFC-4180-ish CSV reader (quotes, doubled quotes, CRLF, BOM); id from Const/imdb_id column or any tt\d{7,9}; Title Type → series/movie, episodes/games skipped; de-duplicated, list order kept via addedAt; Metahub posters. ListImportSection (Library settings, both apps) → confirm dialog → Library.merge + upcoming refresh. importFile("*/*") (phones label CSV as Excel); desktop dialog: CSV/TXT filter in Downloads for lists. ListImportTest (3).


## 0.21.134 — Start now for held-back downloads
- OfflineDownloads.startNowIds/startNow (move to front, clear note, kick); engine skips the charging and hours gates for those ids (pruned to active ones each tick). DownloadItem.isHeldBack; StartNowButton in phone + desktop rows; group "Start now" on phone GroupCard and desktop group actions. HeldBackTest.


## 0.21.135 — Download size limit
- StreamItem.sizeBytes (💾 label or any "n.n GB/MB" in the description, comma decimals). StreamPicker.pick(maxBytes) for downloads: keep fitting/unknown sizes, else the smallest known. AppSettings dl_max_gb/downloadMaxBytes; TitleActions download picks (3) pass it. SizeLimitSection chips + index entry. StreamPickerTest +2.


## 0.21.136 — Export the library as a list
- ListImport.export: IMDb list CSV (Position, Const, Title, Title Type, URL; quoted names; tt ids only). Button next to Import; desktop save dialog says "list". ListImportTest round trip.

## 0.21.137 — Library multi-select
- LibraryBulk (remove with one Undo, addToCategory, setWatched via MetaCache). SelectMark overlay and a two-row SelectionBar (count, All/None, ✕; Watched, Category, Remove). Phone: Select chip, tap/long-press toggles, back exits. Windows: Select pill, click toggles.

## 0.21.138 — Your own ratings
- data/Ratings (ratings.json, 1..10, in backups; merge keeps existing). RatingStars on phone and desktop detail (full → half → clear via RatingTap). Library sort "Your rating" and ★ label in poster subtitles. ListImport reads "Your Rating" and exports it as a column; import dialog counts new ratings. RatingsTest.

## 0.21.139 — Find in your library
- data/LibraryFind (word-start match, accent/punctuation folding, inside-word from 3 letters). Phone: Find chip opens a focused field (✕ or back closes). Windows: FindField (shared with settings search; Esc clears) in the Library filter row. Empty states name the query. LibraryFindTest.

## 1.0.0 — Reliability release
- player/SourceFallback: auto-switch copies on error / no start (45 s torrent with little data, 30 s link) / mid-film stall after a suggestion; reconnect same copy once per 2 min on network errors; wired into PlayerActivity and DesktopPlayer; setting autoSwitchSource.
- downloads/DownloadCheck (container sniffing, error-page and tiny-file rejection, permanent HTTP errors); FasterCopy.replaceFailed swaps a given-up download for another copy keeping its place; offline doesn't count; LIMIT/OFFLINE/REPLACING notes; Android onTimeout queues instead of pausing; BootReceiver notification; MainActivity.onResume kicks downloads.
- data/StremioSync: persistent outbox for library and watch pushes, datastoreMeta incremental pulls, sync on start/resume/focus/10 min, status in Account card; full Sync now.
- Desktop shows SettingsPage.LIBRARY; new-episode alerts card hidden on Windows.

## 1.1.0 — Offline mode
- data/Connectivity: polls Platform.isOnline (10 s online / 3 s offline, two misses before offline); on return refreshes HomeRows, Upcoming, StremioSync, downloads. OfflineBanner (shared) on phone Root and desktop DesktopRoot with a Downloads shortcut; opening offline with downloads starts on Downloads. DesktopPlatform.isOnline adds a cached 15 s TCP probe.

## 1.1.1 — Hidden Windows update install
- DesktopUpdates.install runs install.cmd via ProcessBuilder("cmd.exe","/d","/c") with stdin/out/err on NUL (the JDK adds CREATE_NO_WINDOW for a GUI parent); wscript (window style 0) only as a fallback; the visible "start /min" fallback is gone.

## 1.1.2 — 1440p and scrolling player menus
- StreamLabels.ORDER/QUALITY/normalize (2160p, 1440p, 1080p, 720p, 480p; 2K/QHD → 1440p) used by Models, StreamPicker (QualityPref.Q1440), StreamAggregator, StreamsScreen, DetailPage, both players, FasterCopy, DownloadStatusText. Phone Sleep/Speed/Subtitle dialogs scroll. QualityTest.

## 1.2.0 — Hash-matched subtitles
- data/VideoHash (OpenSubtitles hash from first/last 64 KB via file or HTTP ranges; extraFor with 6 s timeout; request extra videoHash/videoSize/filename). AddonClient.subtitles takes the extra path and sorts "m":"h" matches first; AddonRepository falls back to a plain request per addon. Used by PlayerActivity, DesktopPlayer and OfflineSubtitles (refetch with replace = true when a download finishes). VideoHashTest.

## 1.3.1 — Fixes to 1.3.0's addon loading (review of Duet's PR #2)
- AddonHttp.DefaultFreshness no longer caches empty streams/metas/subtitles replies (isEmptyAnswer on a 4 KB peek).
- AddonHealth trips only on no answer or 408/429/502–504/520–530 (AddonHttp.addonDown); a plain 500 or a broken reply records the addon as up. Tests: oneBrokenCatalogDoesntSkipTheAddon, emptyAnswersArentKept; AddonLoadingTest's down-addon cases use 503.

## 1.4.0 — Android TV app
- New module tv/ (applicationId app.kinostash.tv, namespace app.kinostash.android): compiles shared/ plus the phone's Android code (platform, StremioServer, PlayerActivity engine, AppUpdater) with its own Compose screens: TvActivity/TvRoot (expanding side rail, title-page stack with focus return), TvHome (immersive header + rows, PinnedScroll/RowScroll bring-into-view specs), TvDetail (resume target, seasons, episodes, SourcesPanel), TvPages (Search, My List), TvSettings, TvPlayer (TvPlayerActivity extends PlayerActivity; remote key handling, tracks/copies panels, skip/up-next).
- Release builds are R8-shrunk (no obfuscation) with shrinkResources and per-ABI APKs only; WorkManager's startup provider removed. 23 MB per APK; code 4.3 MB.
- PlayerActivity is open with a content() hook and PlayerActivity.screen; it uses Core.server instead of App.instance. AndroidPlatform open. AppUpdater matches exact asset names (BuildConfig.APK_PREFIX, IS_TV; TV ABIs arm64/arm32 so older phones' contains(abi) never matches TV files).
- Compose 1.7 focusRestorer crashes in lazy rows ("Release should only be called once"); replaced with FocusMemory.
- Release/Build workflows build, test and publish kinostash-tv-<v>-arm64.apk / -arm32.apk. Tests: TvLaunchTest (remote-only walk through every page, Robolectric 4.16 native graphics, non-touch mode), TvPlayerTest.

## 1.5.0 — Debrid account in Settings
- data/Debrid: DebridService (Torrentio option key, key page), check() against each service's account API (RD /rest/1.0/user, AD /v4/user, PM /api/account/info, TorBox /v1/api/user/me) with parse() for tests; torrentioUrl() rewrites Torrentio's |-separated options (other options kept, other debrid keys removed, debridoptions=nodownloadlinks); connect()/disconnect(). TorrentsDB ignores debrid options (checked), so Torrentio carries the debrid links.
- ui/DebridCard on Settings › Addons (phone and Windows) and a Debrid row + panel in TV Settings; settings search entry. DebridTest.

## 1.6.0 — Profiles
- data/Profiles: profile list and current one in the device prefs "profiles"; Platform.profileDir (device filesDir for the first profile "main", filesDir/profiles/<id> otherwise) for watch history, library, categories, ratings, searches, last streams and the series schedule; personal prefs stores (stremio_account, stremio_sync, watch_sync, track_memory, library_view) are named p_<id>_<name> for other profiles. Core.device is the raw platform; Core.platform the profile's view. Switching sets the profile and restarts the app (restartApp), skipping the picker once (just_switched).
- AutoClean keeps downloads another profile has in progress (Profiles.inProgressElsewhere). Backup reads and writes personal files in the profile's folder, addons in the device's.
- UI: shared ProfileGate/WhoIsWatchingGate and WhoIsWatching (phone and Windows roots), ProfilesCard on Settings › Profiles & Stremio account; TV TvWhoIsWatching, a profile badge at the top of the side menu, Settings rows and panels. ProfilesTest; TvLaunchTest picks a profile with the remote.

## 1.7.0 — Sign in TV with phone, Play on TV, remote
- data/TvLink: RelayRoom (generic end-to-end encrypted room on the groups relay: AES-256-GCM, auth token, put/del/msg, reconnect). Pairing: 8-character code (no look-alikes) -> room id = SHA-256, key and token = PBKDF2(code); TV puts "tv", phone puts "phone" (Stremio authKey+email or addon URLs, debrid service+key), TV applies (StremioAccount.useSignIn + AccountSync.afterSignIn, or installs addons; Debrid.connect) and answers "done" with a random DeviceLink room. Links in device prefs "tv_links"; rooms kept open from Core.init.
- Play on TV: msg "play" (PlayRequest + resume) acked only when the TV app is in the foreground (TvReceiver; resume written to the TV's history); "cmd" toggle/seek/seekTo/next/stop to TvPlayerActivity.current; the TV reports "now" every 2 s and "stopped".
- UI: TvLinksCard and TvRemoteHost (remote dialog, TV chooser) on phone and Windows; PlayOnTvButton on the stream lists; cast buttons in the phone and Windows players; TV Settings: Sign in with your phone (PairPanel), linked devices. Tests: TvLinkTest (real relay: pairing, wrong code, play+resume, now playing, remote, unanswered TV), TvPairTest; TvLaunchTest updated.

## 1.7.1 — Desktop Resume plays directly
- Desktop DetailPage: the series Resume/Watch button plays (playIfDownloaded, else TitleActions.playBest) and opens the streams panel alongside, like phone and TV. TitleActions.playBest prefers the last-played stream (LastStreams) when there's a resume point for the video.

## 1.7.2 — No skip offer before the video loads
- SkipSession.offer returns nothing until the duration is known (before loading, the position reads 0:00 even when resuming mid-episode, so a learned intro, offered from 8 s before its start, showed and could auto-skip). SkipIntroTest.noOfferBeforeTheVideoLoads.

## 1.7.3 — Library header layout
- Desktop LibraryPage: row 1 tabs left / actions right (FlowRow end-aligned), row 2 filters left / "Sort: …" right; Pill gains an icon and, with Dropdown and FindField, a shared TOOLBAR_HEIGHT (38 dp). Phone LibraryScreen: Find, Surprise me and Select as icon buttons in the title row (published with SideEffect); the chip row is sort + filters. ScreenshotTest adds desktop-library-wide.

## 1.7.4 — Subtitle delay that works
- Phone/TV player: addon subtitles are attached unshifted and also parsed (SubtitleParser); while one is chosen (selectedSubLabel from onTracksChanged), its cues are drawn by us every 100 ms at position − delay and ExoPlayer's cues are ignored. changeSubtitleDelay no longer reloads; it toasts the new offset, or explains that a file's own subtitle can't be re-timed. SubtitleShift's timestamp pattern accepts VTT times without hours. TV TracksPanel: Earlier / Later / Reset. SubtitleShiftTest.

## 1.7.5 — QA: atomic saves, big-library speed
- platform/Files: File.writeAtomic (unique temp file, fsync, atomic replace) used by Library, categories, WatchHistory, Ratings, SearchHistory, LastStreams, AddonRepository, Upcoming, Groups, AnimeIds, SubtitleShift and DownloadStore. LibraryWatch: series-with-watched-episodes as one prefix set instead of a scan per series. StressTest: 5000-title library, 30k-cue subtitles, damaged files for every store, concurrent writers, atomic saves under 8 threads.

## 1.7.6 — QA: review fixes
- TvLink: expiry and cleanup only touch their own pairing room; stopTvPairing waits out Applying; pairing room id from PBKDF2 (60k rounds, 640 bits); the phone deletes its payload when the TV never took it. player/ResumePoint: a handed-over position first, then the profile's history, then the device's download record (phone and desktop; TvReceiver hands over instead of writing history). AccountSync merges addons when there are several profiles and Debrid.reapply() restores the debrid Torrentio. LibraryWatch counts every colon prefix. PlayerActivity keeps only subtitles it could parse (UTF-16 BOM read). LibraryScreen clears its header actions on dispose. Tests: NetworkStressTest (400 concurrent requests, hanging addon, impatient callers), TvLinkTest.survivesTheRelayRestarting, ReviewFixesTest.

## 1.7.7 — QA: download engine review
- DownloadEngine: probeRanges throws on no answer (keeps split progress); a part answered with 200 is SplitRefused, other errors PartRefused retried, and refusals counted once per attempt, falling back after two; the split ticker clears failures only on progress; download() owns its job/call/stats entries (jobs.remove(id, me)) and ignores outcomes once superseded; retry-backoff items take no slot; ensureRunning @Synchronized, idle exit re-checks under the lock; boost/restore of server caps synchronized; stopAndWait + DownloadEngine.current used by OfflineDownloads.delete. Segments.save snapshots under locks and writes atomically. startNow clears the waiting note before moving to the front. DownloadStore.load per entry, keeping an unreadable file aside. DesktopPlayer flushes the store on close. SplitDownloadTest.briefBusyHostKeepsTheSplitDownload.

## 1.7.8 — QA: Stremio sync review
- StremioAccount.libraryItem and pushLibrary propagate fetch errors (no overwrite on a blip); API overridable for tests; onAccountChanged (login, useSignIn, logout) resets StremioSync and WatchSync. WatchSync: push takes the type from the account's item when nothing is left here and fails (stays queued) when episodes can't be loaded; pullDetailed returns failed ids, keeps previously synced or locally known titles (so remote unmarks arrive), and sends local-only movie marks on first sync. StremioSync: flush per item (first error reported, rest continue), runs under the sync mutex from libraryChanged, failed titles keep their old mtime. PlayerActivity's delay note uses parsedSubs. StremioSyncLiveTest against a stand-in API.

QA cycle 8: groups, Play on TV handover and desktop player lifecycle reviewed; fixes on phone, desktop and TV.

QA cycles 9-10: backup/upcoming/calendar/profiles/CSV and addon client/health/repository/stream aggregation reviewed; fixes shared by phone, desktop and TV.

QA cycle 11: TV title/player pages, watch-party ready check and watch history reviewed; fixes on phone, desktop and TV.

QA cycle 12: Up next, sleep timer, auto-delete, smart downloads and offline subtitles reviewed; fixes on phone, desktop and TV.

QA cycle 13 (1.7.13): streamed subtitles, saved files, search, title pages, lists of copies and the TV app's focus reviewed, with tests that drive the real screens against fake addons on phone and TV; Play no longer waits for an addon that hangs. Fixes on phone, desktop and TV.

1.8.0: new episodes of a show download by themselves (per show from its download menu, or with Smart downloads), also with the phone app closed; downloads carry on in background jobs when the foreground service may not run. SmartDownloads and FollowedShows (what to fetch and when), PhoneDownloader (one engine, kept alive by DownloadService or DownloadWorker). Tests run the jobs with work-testing.

1.9.0: a link or message opens its title: shared to the phone (SEND, PROCESS_TEXT, stremio:), pasted into search on all three, Ctrl+V on Windows. TitleLinks reads the text without the network, TitleFinder looks it up (id, page, name and year), LinkSearch and Incoming show it. Search recognises names without apostrophes, with "and" for "&", or with a year. TitleFinderLiveCheck (KS_LIVE=1) tries real links.

1.9.1: 1.9.0's links reviewed: crashes on odd addresses, patterns that took too long on long texts, sure and unsure results kept apart, anime ids without an anime addon, typed links on phone and TV. Addon links ask first (AddonLinkDialog). First launch without a connection: installFirst resumes, NoAddons says what's missing on all three. DownloadService hands over with stopSelfResult.

1.10.0: the player in everyday life. Phone and TV: SoundFocus (calls, other apps, headphones out), MediaButtons (headset, watch, car, remote), the request written down for when Android closes the app, wantsPlay apart from what the engine does, stayAwake. The main page is singleTop and keeps its task (singleTask closed the film when the icon was tapped); links and shared text come in through LinkActivity; every notification has its own PendingIntent (MainActivity.pending). All: PlaybackRecovery waits while nothing on the internet answers (Connectivity.reachable) and reconnects with switching off; MakeWay (downloads step aside while a film plays, not while it's left open). Windows: volume, resume point and paused state kept through reconnects, early ends told apart from the film's end, MediaKeys. Watch parties hold for the host's own loading. DownloadService is sticky: Android restarts it after stopping the app, and since Android 12 it hands over to DownloadWorker at once. The streaming server's launcher links libc++_shared.so itself (LD_LIBRARY_PATH isn't passed on to translated ARM programs). A film on your own network waits for that network, not for the internet (Platform.hasNetwork). SavedFile.withoutCopying: a removed profile stays removed. Top result: of a film and a series of one name, one whose details came wins over one whose didn't. Tests: PlayerEverydayTest on PlayerRig, DesktopPlayerLiveTest with real VLC, the Settled rule for Compose tests; workflows that use the apps on a real Windows and a real Android.

1.10.1: the Windows window that closed as a film opened. Found by the check on a real Windows machine (1 of 8 openings of 1.10.0). State kept in objects was sometimes made by a background thread while the window was being drawn, which then read state newer than itself and threw. All such state is made through appState (a test looks for any that isn't), UpNext is made with its session, and CrashGuard replaces Compose's bare "Error" box: it closes the film (its place is saved), writes the problem down and offers to start again. UpdatePrompt, WhatsNew and Welcome wait while a film is on. The Windows check opens the film eight times and uses a longer one.

1.10.2: copies in pieces and live channels. The phone and TV apps lacked media3's HLS and DASH modules, and asking for one threw: added, with StreamKind telling by the first kilobyte what an address leads to when its name doesn't (or lies). LiveMark on all three; Windows asks StreamKind.isLive because VLC treats a channel as a film a few seconds long. NodeStreamingServer reads the address the server prints (it takes the next free port of 11470 to 11474) instead of assuming 11470, where Stremio's own server may sit, awake or frozen; found by the TV part of the Android check, where the phone app's sleeping server held it. TV home: rowLead keeps the RowTitle above the cards in sight, rememberRowsAhead fetches six rows ahead and lets slow ones step aside. HomeRows.markEmpty remembers what an own row was made from; HomeRows.load throws when it was called off instead of answering with nothing. The Android check plays the film as a file, a torrent, in pieces and as a channel, on the phone and the TV; the Windows check the last two.

1.11.0: magnet links and links to videos on all three (OwnLinks keeps them and counts as one more addon, TitleFinder finds the title from the file's name through FileTitle, an unknown one becomes a page of its own). Windows: OneCopy hands what a second start was asked to open to the running one, WindowsLinks registers the magnet links and gives them back on uninstall, the updater's script gets its paths through the environment instead of a batch file in UTF-8, and the downloaded installer lies outside the folder it empties. New check on a real Windows: links, uninstall, update.

Quality choice in the player (1.12.0): asked for by the user with a picture of Windows' "Change source". The panel is "Quality and source" now: one chip for each quality (the best shared copy, yours from a link first, the playing one highlighted) above the list of all copies, all of it scrolling since a phone held sideways has little room. The toolbar button says the quality where there's room (Windows, phones from 720 dp), the TV's button "Quality · 1080p" opens the same with the remote. The quality picked is kept for the show while the app runs (next episode, replacements, "Play best"); a changed copy is now the one "Continue watching" carries on with.

1.13.0: an addon that didn't answer is asked again by itself (after 4, 15, 30 and 60 s) while a list of streams is open, only that one (AddonRepository.askMissing), and what it has joins the kept answers, so Play and the player see it too. Play and Download give it a second chance when nobody else has anything, unless it's been failing for a while. The link tests that failed now and then on GitHub: the test tool goes on in a background thread and lost what changed during the first drawing (appScreens keeps it on the main thread, like the app).

1.14.0: changing to another copy while the film plays (CopyChange, all three players): the other torrent's start, its index (FilmIndex reads an MKV's cues or an MP4's tables) and the part the film is at come in through the streaming server first, 12 s ahead of the film; then the player changes over. Too slow (90 s) or no answer: it stays. A stuck film changes after 3 s. A copy left by hand after playing well is the first to go back to (SourceFallback.noteGood). VLC gets a small read-ahead for torrents: with its 16 MB it finished reading a piece nobody needs before every jump inside the file (found with InPieces, a model of the streaming server; 6.7 -> 5.3 s for a resume there, and 4 -> 0.6 s of standstill when changing over).

1.15.0: the next episode comes from the release the show is watched in (Release: the torrent, and the addon's "bingeGroup"), remembered per show (TrackMemory.release) and followed by StreamPicker.pick for Play, Up next, the lists' star, the warm-up and downloads (TitleActions.pickToDownload), when it's in the quality wanted and shared well enough; a copy picked by hand counts whatever its quality, until the quality setting is changed. File sizes from behaviorHints.videoSize.

1.16.0: behaviorHints.proxyHeaders.request (StreamItem.headers): players read such a link through LinkRelay, a small server on the device that adds the headers, also for HLS playlists and DASH manifests (Stremio's own /proxy answers http addresses with an error); downloads add them themselves. A stream's own subtitles (StreamItem.subtitles) go first in the players and are saved with downloads. iso3() gives a language one code however it's written: "fre", "ger", "dut", "per", "chi" and the like weren't recognised as fr, de, nl, fa, zh.

1.17.0: SubtitleFit reads what a copy and a subtitle were made for (source, service, group, cut, CD1/CD2, SDH) from their names, sorts by it, and lets a few of the best-named ones (3 in your language, 5 in others) vote on whose lines start at the same moments. Measured on the OpenSubtitles lists of 14 titles in 13 languages (213 cases): first in the list 90 right, by name 162, with the vote 185, with one in any language known by its fingerprint 200. SubtitleChoices holds the list for both players; the fingerprint is read in the background and asked with when it's there (cutting that request off made a resumed torrent start a piece later, because the player needs the last piece too). Saved subtitles keep about.json next to them; folders without it are looked up again. AddonRepository.subtitles limits each addon by itself. TV track rows were keyed by label + index: two unnamed tracks in one language crashed the panel; genres listed twice by an addon would have done the same to the genre rows.

1.18.0: SoundLanguages reads the languages of a copy's sound from its names (words, codes in a row, Cyrillic, MVO/DVO, "Cap.305", the site; subtitles set apart), then from up to three flags (a longer row is about subtitles). SoundWish: the language asked for, or what the title was made in; that comes from the countries and from how many copies name the language (68 films: 14% or more for foreign ones, one 7%; at most 9% for English films from France, Germany, Korea...). StreamPicker takes only copies that fit, then goes by quality and peers as before; one without other languages wins when it's nearly as well shared. 72 titles: a foreign dub in 2 / 0 / 1 / 1 of them before (most peers, 4K, 1080p, 720p), other languages first in 9 / 18 / 8 / 17; no foreign dub now. Players choose the track by language (Sound.tracks). MonkeyTest (KS_MONKEY=<seed>): random presses, taps and clicks on TV, phone and Windows against OddAddon; 25,000 of them, no crash.

Notifications that lead somewhere, on the phone and on Windows (1.19.0).

- Phone: "Ready to watch: <show>" with Watch; the unseen episodes of a show share one notification. "New episode" with Watch (the one you're up to: the first that's out after the last watched) and Download (a job of Android's: tries again after 10, 20, 40… minutes while there's no copy).
- The permission is asked for once for each reason (a download, a series in the library), no longer at every start. Settings → Library and → Updates say when notifications are blocked; Allow asks again, or opens Android's page when it doesn't ask any more.
- Windows: an icon by the clock appears with the first notification and goes when you're back; only while no window of Kinostash is in use. New episodes are looked for two minutes after the start and every six hours.
- An episode that's downloaded already isn't news. Starting a title in the app takes its notification away.
- Checks on real machines: "notices" on Android and Windows.

Watching on mobile data (1.20.0).

- DataUse: as on Wi-Fi, 1 GB, 500 MB or 300 MB for an hour of film; MobileData.room() gives what a copy of this title may take (its running time, else 110 minutes for a film, 45 for an episode, 24 for animation). StreamPicker.within: what fits and is shared by five or more; with none, the smallest that is. Copies under 80 MB an hour are other films' files.
- Measured on 104 titles: "most peers" takes 1 GB an hour in the middle and up to 4.6; 4K 3 to 39. With 1 GB an hour 80 of 104 play in 1080p; with 500 MB mostly 720p, both well shared.
- The question comes once, at the first Play that would take more than 500 MB an hour, with this film's copy for each choice.
- AheadOnly (Windows only: on Android the server keeps no cache, and is about 15 MB ahead by itself): the streaming server selects all of the file as soon as it's opened, whatever range is asked for. Its own throttle (growler pulse, -1 = ask for nothing) rests it once five minutes are there, and wakes it at two and a half; a new request from the player wakes it too. Tried with the real server, eight sharers and rests of three and a half minutes.
- Without uploads when it's started on a metered connection.
- Metered: Android's own word, except for a VPN over free Wi-Fi; Windows' INetworkCostManager.

When a copy doesn't get going (1.21.0).

- PlaybackRecovery: after 8 seconds without a picture and with less than 96 KB/s, the next best copy is tried next to it (CopyChange.alongside: 20 seconds at most, then the next one's turn). As soon as its first 64 KB are there it plays, unless the first one has started, or has begun to come in (then that one has 6 seconds more).
- A link: the player doesn't say how much of it comes in (VLC nothing at all until the file is open, and it reads an anime's fonts first), so the link is asked itself, for as long as the other copy takes and 3 seconds more. Does it answer, it's kept for its whole wait, as before. "No internet" is only said early for torrents: a link that fills a slow connection makes that question late as well.
- Only for copies Kinostash chose: one you picked from the list, or a link you added, has the whole wait. A next copy that's downloaded already is taken at once (on Windows its file isn't an address that can be asked, so it counted as dead).
- A torrent that sent nothing counts as dead with all its files. The copy that loses is removed from the streaming server.
- Real server, a dead torrent and one with eight sharers: plays after 12.7 seconds (before, only the wait was 45). Android emulator: 14 seconds. Real VLC with 5 MB of fonts at 450 KB/s: stays with its link, plays after 12.7 seconds; without asking the link itself it went to the other copy.
- CopyChange asked for the same part over and over where a file's index lists several moments in one part of it (every line of its subtitles, say), until the film had passed the last of them.
- The build takes VLC from a mirror when VideoLAN's own server can't be reached (1.20.0's first try failed on that).

Where downloads are saved (1.22.0).

- Each download remembers its folder (DownloadItem.folder). Up to 1.21.0 it was worked out from the current one: after "Change folder" on Windows, deleting an older download left its file (tried with 1.21.0: gone from the list, still on the disk), half-finished ones started over, saved subtitles weren't found.
- Place, Platform.downloadPlaces: the phone and its cards (getExternalFilesDirs), or any folder on Windows. FAT32 is recognised by what's mounted (/proc/self/mounts; the file store's type on Windows): files over 4 GB go to the phone, or are turned down with a reason.
- On a card, files are written from start to end: reserving a file of 2 GB there writes all of it first. Links over four connections, in pieces of about a second; torrents over one, because the streaming server looks ahead by itself. Measured with the real server in its Android mode, eight sharers with 50 KB/s each: one connection 364 KB/s, four pieces in order 137, four parts of the file 353. With 1 MB/s each: 6.3, 7.2 and 7.4 MB/s.
- What's certain to be on the card is noted every 32 MB (download.sure): one that was pulled out goes on from there.
- DownloadMover: copies, writes through to the card, compares sizes, changes the list, and only then deletes the old one. One that's being watched waits. One transfer at a time per download, also while it winds down: random moves, pauses and pulled-out cards (more than 60 sequences by now) had found a film with a gap.
- Leftovers: what can't be deleted yet (open in a player on Windows, its card is out, the app was closed) goes later.
- Tried on a real Android 15 with a FAT32 card (moved, played from the card, taken out halfway, byte for byte the same) and on a real Windows with a FAT32 stick.
- Watch party: a host whose own film was stuck for longer than the others wait announced their old position once it was over (WatchParty: only refreshed when in step now). A test's player that didn't behave like a real one had hidden it: with a realistic one it failed nine times out of ten, and after the fix not once in ten.

Downloads: the disk and the room on it (1.22.1).

- Windows: the file a download is written to has holes now (StandardOpenOption.SPARSE). Reserving all of it made NTFS fill everything before each of the four parts with nothing first. The app's own downloader on a real Windows with a film of 1,500 MB: the first 100 MB after 1.0 s (it was 7.7), all of it after 7.1 s (17.3), 1,506 MB written to the disk (2,621).
- Room: checked as soon as a film's size is known, before anything is fetched; given out in the order of the line, less what the ones that are running still need. One that waits for room, for its card or to be moved doesn't use a slot.
- The segments file is written before the first byte, and says that the file has holes: only what's downloaded counts as taken then. A download that was cut off in its first seconds could be taken for a finished one before (a file of the right length with nothing in it); that's noticed now, too.
- Publishing a release tries once more by itself (GitHub answered 1.22.0's first try with an error page).

Watch parties that hold together (1.23.0).

- PartySimulationTest: a whole evening on a clock of its own (PartySession only needs a PartyLine and a clock now): two to four people play, pause, jump, leave, vanish and come back; films stall, load slowly, land beside where they're sent or can't jump at all; connections lag, get stuck, break off or die without a word. 14,000 evenings in ten seconds. With the code of 1.22.1 and players that load for a moment after a jump, 12 of 24 evenings ended wrong; now it's none of 14,000 (KS_PARTIES=8 for eight times as many, KS_SEED to look into one).
- PartyStressTest does the same in real time over the real relay, each person behind a line that gets stuck, is cut or dies (FlakyLine).
- Every change of the party counts (rev), says whether a person did it or a player by itself (auto), and carries the last thing a person did (act). What a player says without knowing of that is old news: it isn't followed, and it's put right by whoever did it, else by the host, else by the others. The host's routine "here's where we are" every 20 seconds is gone: it could only undo things.
- A jump is told by the player (PartySession.jumped), not guessed from where the film is: a copy that can't jump starts again at 0:00 when it's sent somewhere, which looked like someone's jump and took everyone along.
- A player that was sent somewhere twice and is still off makes up for the rest with speed (up to 10 seconds, 10% faster or slower) instead of jumping again and again.
- Waiting: only for people who are already watching, and for troubles of more than 1.5 seconds. 30 seconds at most each time, 45 for one person, which come back slowly. Pressing Play goes on without them for three minutes.
- The host is gone without a word for 45 seconds: the first of the others is the host. A party that the last one ended while someone was coming in goes on with them.
- Groups.Conn: what the relay stores stays in an outbox until the relay has sent it back; sent again after 4 seconds, or on a new connection when nothing has been heard since. 20 messages a second at most (the relay drops everything over 30 without a word). A play or pause is sent for 10 seconds, everything else until it's there. In a party the relay is pinged after 6 quiet seconds, and a connection that doesn't answer within 4 is replaced.
- RelayClock: one message that takes seconds to arrive shifted where everyone thought the film was. Now the quickest of the last five minutes counts, on the device's steady clock.
- GroupLive.partyOn: only parties whose host was heard of within 6 minutes; a host's own app ends one it's not in any more after a minute (unless others still are).
- DownloadItem.source: a download as a copy to stream, in one place (with the headers its link needs, which got lost when you watched one that was still downloading).
- The next episode: Party.after. WatchParties.goOnWith/carryOn hand the party over to the player that opens it; the others' sessions see a party "after" theirs and make room (onNext). A guest's player stays open for up to 40 seconds after the end.
- What people in a party say to each other names the party it belongs to: on the phone the player of one episode closes after that of the next one has opened, and its "Ben left" isn't about the new party.
- Tried with the code of 1.22.1 as the host and as a guest: never more than 1.7 seconds apart through jumps, pauses and stalls on both sides. Checked with it as well: of 95 episodes shared at once 30 arrive (now all), and a party for a download has no stream for its guests.

Going on from outside the app (1.24.0).

- GoingOn makes one list for all three (what you left off in, and the next episodes, the latest first), two seconds after what matters about the history has changed; Platform.goingOn puts it where people see it. The next episodes are kept in going_on.json: without internet a show's page can't be loaded, and its line would vanish.
- What a line starts isn't "this video" but "go on with this title" (TitleActions.goOn): the list can be days old, and you may have watched on somewhere else.
- Phone: dynamic shortcuts (PhoneShortcuts), three titles and the downloads. The poster is drawn whole in the middle of the icon, on itself made darker: a launcher cuts off the outer third.
- TV: rows in WatchNextPrograms (WatchNext), one for a title. A row taken off by hand is only hidden (browsable = 0) and would come back with the next update; what was taken off is remembered with its time.
- Windows: a jump list (JumpList) through ICustomDestinationList. JNA has no wrapper for it, so the functions are called by their place in the object's table. Lines you took off by hand must be left out of the next list, else Windows refuses all of it. With "Show recently opened items" off in Windows' settings it says "access denied": that's respected.
- Found by the check on a real phone: a film watched for less than a minute wasn't on the icon. A title counts from its first 30 seconds on, but the list was only made again when the minute changed. (WatchEntry.begun)
- Checks on real devices: "icon_menu" (hold the icon, tap the film, it goes on where it was), "tv_home" (a TV with a home screen of its own) and "taskbar" (right click, click on the film).
- Windows, found by a test run that stood still: at the end of a film vlcj has VLC stopped on a thread of its own (ResetMediaEventHandler), which waits until all listeners have heard of the end. Ours asked VLC there where it was: each waited for the other, and then everyone who asked VLC anything, the window's thread too. One of 24 films on a busy computer. The listener now only uses what's known already, and what comes after the end waits for that stop (onceStopped), which could also have hit the copy or episode that plays next. DesktopPlayerLiveTest.theEndNeverLocksUp gives the stop half a second's head start.

Your devices agree with each other (1.25.0).

- What's done here is noted until the account has it (WatchSync: marks with their time, moved, taken off, put back), and goes on top of what the account says by then. Before, a device sent its whole state of a title, and whoever sent last won: marks from the other side were gone. The first time a device and the account meet, both sides' marks add up.
- The later place wins, by the right time: Stremio's answers say what time it is (Date), and everything sent or read is converted. A place from the future counts as before what's been done here.
- Two devices that write in the same second don't know of each other. What was sent is looked at again 7 to 11 seconds later, and what's been lost goes once more (5 times at most, else two could go on for ever).
- At an episode's end the account gets the next one with timeOffset 1, as Stremio's newer apps do, with season and episode (its desktop app starts from the beginning when those don't fit). Here that's an entry "up next", which isn't in the history and isn't under "Continue watching".
- "Next" is the first unwatched one after the one watched last (nextIn), not after the furthest one ever watched. What's marked by hand doesn't say where you are, unless there's nothing else to go by.
- An entry has "seen": it was watched, and is being watched once more. Opening something for less than half a minute changes nothing.
- DevicesSimulationTest: weeks on two or three devices and, in every third one, Stremio's own app; offline, killed, clocks off by hours, addons missing, episodes that come out meanwhile. A referee knows who did what when, and says what everybody has to show in the end. 79 of the first 300 went wrong; now it's about 1 in 18,000 (nobody can know where you are after everything was marked and unmarked by hand). `KS_DEVICES=60` runs 18,000, `KS_SEED=n` one of them with every request.
- Somebody else signs in in the middle of a sync: what was begun with the account before doesn't count any more (era). It could have taken this device's marks for ones that were taken back in the new account.
- WatchHistory: every ten seconds of a film the whole list went to the disk, on the main thread; 6,000 episodes took 48 ms on a fast computer, so a second on a TV. Now the place alone goes to watching.json, and the list is written by a thread of its own when something else changes. What the app didn't get to write is put together at the next start.
- Title ids "file:" and "url:" (opened on Windows) aren't sent any more, and those in the account are emptied: its API can't delete.
- Forms.kt: nextField, lastField and submit for every form, on all three.
- Checks: "update" on Windows now has the release before update itself to the newest one. (Until now a version was put over itself, which Windows refuses from a file with another name; and $msi and $Msi are the same name in PowerShell, so the second round hung.)

Opening faster, and coming to rest (1.26.0).

- StartTimes says how long each step of the start takes, to whoever asks (Android: `setprop log.tag.KinostashStart DEBUG`, Windows: KINOSTASH_TIMES=<file>); the checks do ("opening").
- Windows: Java finds, reads and checks 8,000 classes at every start, half of the time until there's something to see. ClassArchive has Java itself prepare them (class data sharing), from a list in the package (resources/common/classes.lst, recorded by the check on a real Windows: three runs put together). It's only good for the very files it was made from, so it's made on each computer for each version: by the script that installs an update (`--prepare`), else 30 seconds after a start that had to do without. 2.04 -> 1.15 s on a real Windows, about 70 MB on the disk. The uninstaller takes it along (RemoveFile in finish-msi.ps1). jpackage swallows a backslash in a Java option: the path has "/".
- Also there: the window system wakes up on a thread of its own while the data loads.
- Phone: R8 is on at last (it was off since a 0.1.0 that crashed, from before there were checks on a real Android; the TV app has had it all along). 69 -> 25 MB. Cold start in the emulator 1.37 -> 1.23 s until the window is there, 0.6 s of which is the emulator's own graphics (three runs of each at the same time; a first comparison on two machines had said 1.99 -> 1.33). Memory on Home 183-511 -> about 90 MB, most of that by the next but two.
- WatchHistory is read by its writer's thread while the rest starts; whoever needs it first waits for what's left of that. WatchHistory.View works out once for each state of the history what every row of Home asks for (the TV: 230 ms of the start with 6,000 episodes, on a fast computer).
- Found by a recording of who asks for memory (the check's part "heap", with heapprofd), after the emulator had died at every first swipe: AnimeIds went through its 11 MB list with Regex.findAll. That makes a new Matcher for each hit, and on Android each of those copies the whole text twice: 22 MB per hit, gigabytes a second, 0.4 to 1.4 GB in use. The published 1.25.0 took 145 s for it in the emulator on a fast computer, and began anew with each start until it was once done (since 0.16.2). Now it's 3 s. The list is read piece by piece now (idsIn). LongTexts.kt has findAll and replace for long texts with a single matcher; DASH manifests and shared pages use them.
- The check's new parts "quiet" and "quiet_tv": left alone, the app comes to rest (under a third of a core) and holds less than 330 MB, on Home, on a title's page, with a paused film and in the background. The same on Windows.
- Checks: they make sure the emulator is on Wi-Fi, can run side by side (a list of lists in "only"), and keep Android's log as it goes along.
- Windows, minimized: 15% of a core, because the banner on Home went on and nothing held back the drawing without a window; it waits now.

Downloads: DownloadStatusText.brief/here/together; one answer for "what is there of this video, of this copy" (OfflineDownloads.of), used by the title pages, the lists of copies, the groups and the sidebar. Asking again resumes a paused one, retries a failed one with a copy that hasn't been tried, and fetches one whose file is gone.
Windows: identical pictures aren't copied and drawn again, VLC's drawing thread rests while paused (StillPicture), nothing is drawn while minimized. Lists are put together in the pauses between frames (InThePauses): Compose has no such thing on the desktop.
Home: the next three rows are fetched ahead, and a whole row's posters are prepared, not only two (RowsAhead).
Checks: scroll, scroll_tv, download_cost (Android), cost (Windows).

How each torrent is kept (Keeping, Window): a download gets a window of its own, 8 MB ahead of each reader in 45 MB, as four readers with the server's 15 MB don't fit into its 45 (real torrents, storage taking 10 MB/s: 2-3 MB/s before, 10 now, same memory). One made for something else is started afresh.
Windows (FilmsOnDisk): on the disk only if 10 GB stay free, else from memory (165 MB ahead in 256); looked after while it plays; cleared away three minutes after closing and when the program ends.
A streaming server that doesn't answer any more (Pulse: two unanswered questions of 7 s) is started afresh, downloads go on from what's there, a player reconnects without that counting against the copy, also when it hasn't noticed (VLC on Windows doesn't). It's in the report.
The server is asked for its heartbeat instead of its settings (on Windows it starts cmd and wmic to answer those: 85 ms, now 2), and doesn't start df/wmic before it clears up (WEBOS_ENV, only for the version that was checked): on an emulator, where Android translates programs, 1 in 20 downloads got stuck there for good.
Backup: the place in what's playing goes into the list first (missing since 1.26.0).
Checks: torrent, torrent_limited, torrents, frozen (Android); room, frozen, asking (Windows); swarm and hang (real torrents, server only), with a look inside a stuck server (stuck.py).

A player reads an unfinished download from an address on the device (Unfinished): what's there comes from its file, for what isn't the connections of the download go where the player is (Front): links over several, in small consecutive blocks near it, torrents over one (as fast as four with one reader: measured). Hosts without parts, small files, memory cards and other player apps: from the source, as before.
Downloads come in from start to end, in blocks of 32 to 256 MB for each connection: 91% of what's there can be watched from the beginning in the test, at the same speed.
Segments: parts can be cut and joined anywhere, read by others at any time (it never looks more complete than it is); all four connections are used again when a download is resumed near its end; the last 8 MB are fetched first, as many files say there what's where.
Others make way only until all of what's watched is here. A paused download notes how much is there.
PlayerServer: the small web server for players, shared with LinkRelay.
Checks: unfinished (Android, Windows); UnfinishedTest also on a real Windows.

Donghua, own decoders, films on any TV at home, pictures on the seek bar (1.30.0). Collected on claude/next-release, one release.

DeviceFormats: what the device can show, from the copies' names and from what failed; Decoders asks Android. The app's own decoders (decoders/: FFmpeg 8.1.4, only what's needed, LGPL): OwnPicture draws through OpenGL, in time with the sound (Pace: whole pictures are left out when it can't keep up, and an easier copy is looked for within seconds), OwnSound. The chip goes first unless it lacks the kind of format. On TV only the sound (0.5 MB).
OtherNumbers: IMDb's number and Kitsu's for the same episode, for copies and subtitles. ChineseNames: which titles are Chinese, by how they're spelled.
Anime subtitles: libass on phone and TV (StyledSubtitles, FilmReader for packed and shifted ones, a layer over the film that's frame-exact: checked sign by sign).
Glances: one key picture at a time, read and decoded by itself (FilmIndex.Video for MKV and MP4), near the finger: this device's files go along at once, links too, torrents only where you stay. Windows has decoders.dll for that, the TV uses Android's software decoders (SystemGlance) if there's memory to spare.
TV: ◀ ▶ move a cursor and jump once (SeekSteps); Back goes to the activity before Compose can take it as "out of this button" (BackKey); random presses with real key events (MonkeyTest).
cast/: TVs in the home network (UPnP AV / DLNA): Renderers finds them (SSDP), Renderer talks to them (SOAP), CastServer hands out the film at the home network's address (one secret address for each film), Casting leads one (their habits: PretendTv), HomeTvs/AppWorld connect it with the app. CastService on the phone: media session, volume keys. Tried with gmediarender and rygel.
Checks: donghua, formats, sound_tv, styled_phone, styled_moving, styled_tv, glances, glances_tv, any_tv (Android), glances, tv (Windows).
Waiting for the next message with a time limit: within() (select), as receive() in withTimeoutOrNull loses what comes in at the moment the time is up (173 of 4,000 in a test made for it): presses for the TV, answers for a title's page.

Shows without an IMDb number (1.31.0). A user's "No streams found" for a new Chinese show from a TMDB catalog.

OtherNumbers.all: every name a video has elsewhere. Other sites' numbers (tmdb:, tvdb:, tvmaze:) by name and first day at Kitsu, MyAnimeList's, AniList's and AniDB's exactly. A pause of three weeks begins a new season, too (sites that count a show through). Where the site itself counts through, later seasons are also asked for under the first one's number ("kitsu:43523:100"); files that say another season are left out (Name.fits). Of 42 episodes of 12 such shows 14 have copies now, before none; the 25 shows known before have the same parts.
StreamItem.page: entries that open elsewhere (externalUrl, ytId), last in the list, played by nothing. On TV the app's own address (androidTvUrl), with only what any web page may open.
An empty list: why (AddonRepository.isUnlisted), a look on YouTube, a link of your own for this episode (TitleFinder.add).
FileTitle: names all in brackets (220 of 534 real names of nine shows weren't understood, now one).
Checks: nowhere (Android). Tests: ElsewhereTest; their folders are gone when the run is over.

Subtitles you can read, and the right episode (1.32.0). What Play takes for 23 shows, looked at with the lists of real addons: two donghua as Russian releases, one of another season; for 10 of 18 donghua the usual subtitle addon has nothing at all.

CopySubtitles: what a copy's subtitles are in, by its names; measured with 4,400 release titles whose site says whom they're for (of those in English 2% are taken for others', of the others' 90% are recognised). SoundWish.reads: the language you need when you hear the original. group UNREAD, sureness (StreamPicker.top), labels, headings and notes on all three.
OtherEpisodes: copies of another season with the same number are marked (StreamItem.other) when others are just what was asked for. Not where seasons are only counted differently ("Demon Slayer": IMDb's third is the second for many), or counted through. Last in the list, and nothing takes them by itself, also not to go on with.
NothingToRead: neither the film nor an addon has subtitles in your language: another copy is offered (a line on phone and Windows, a hint and an entry in the copies on TV). The film's own that don't say what they're in come on when there's nothing else, unless the copy was made for others.
WaitingList, News, TellMe: looked for in the background, told once there are copies, said in the app when the system doesn't let it.
Checks: readable, nowhere (Android). Tests: CopySubtitlesTest, NothingToReadTest, WaitingListTest. In a test the player has no picture: after eight seconds it looks for another decoder.

Downloads that come out right, a ring that goes, skipping that's instant (1.33.0). From two screenshots: a finished download "is damaged", and the loading ring over a film that plays.

The cause, reproduced with two versions of the streaming server: it cuts pieces of a torrent into parts of 512 KB and hands them on before the piece has been compared with its checksum, and never turns away who sends something else. One of those who share it is enough.
Mending: each piece of a download is compared and fetched again if need be; several versions of it are put together when none is right as a whole. DownloadRepairs: finished ones, too, once a player comes across a damaged place, and an older one once while it's watched. Repairing follows the setting for Wi-Fi.
LocalPeer: the checksums come from the streaming server itself, asked the way those who share a torrent ask each other. Newer versions of it no longer write them to a file on phones.
OverDamage, FilmReader (phone, TV): what can't be read is left out. breaksOff: where nothing more can be read long before the end, the film isn't over; it's repaired first, or another copy's turn. Windows: a file that gives nothing for 15 seconds, too.
Reserve: a film that streams is read from an address in the app, three minutes ahead at first and up to ten (less on mobile data), what was played is kept while it's watched. FilmBuffer: a film still starts with its first 1.5 seconds.
WaitRing: the ring needs a film that really waits, and comes after a moment. A late answer of the server isn't shown any more.
Not possible: links have no checksums, damage in them can only be left out. A stream of a torrent can still have a short glitch.
Checks: skips, damaged (Android), damaged (Windows). Tests: MendingTest, TorrentRightTest, LocalPeerTest, ReserveTest, PlayerDamageTest, PlayerRingTest, FilmReaderTest.

How long a repair takes, and checking a download by hand (1.34.0). Asked for right after 1.33.0: "need eta for repair. allow me to select a downloaded ep to be manually check it".

Mending: compare() and putRight() by themselves; now() says how far it is, how many parts are left and how many seconds, by the pace of the last 12 seconds (Pace) and by how much has to come twice, cautious at first. With a real torrent on a slow line and somebody in it who sends wrong data, what it said was 0.58 to 1.37 times what it was, median 0.90 (before it was made cautious).
DownloadItem.mending: how it's going (not kept); checkedAt, mended: what came of it, shown for a week.
Pieces shared with the file next to it are "unsure", not damaged. isAlone: nobody there and nothing else wrong: that will do, also at the end of a new download.
DownloadRepairs: comparing needs nobody when the checksums are here; what's known to be right is kept while it waits; why() says what for. cancel() hangs up on the connections, which didn't notice by themselves for up to two minutes.
RepairLine: under the title in the player, the time left while the film plays on; tellWatcher says it once. What compareOnce finds becomes a repair like any other.
OfflineDownloads.choices: the menu beside a finished download, the same for ⋮, a long press and a right click. Links can't be compared, and say so.
Platform.report: what came of it, in the app or as a notification.
Checks: damaged (Android), by hand as well. Watched while it's repaired as well. Tests: CheckByHandTest, TorrentRightTest, MendingTest, NoticesTest.

## 1.35.0
Browse: kinds, lists, options and Pager for DiscoverPage (Windows) and CatalogScreen (phone). A Pager belongs to its list and option, so nothing watches an old grid; `fetched` starts the next page when one had nothing that fits.
AnimeCatalogs: Kitsu's API says which titles (season, or category), its addon their IMDb numbers. Only where an addon can open them.
DetailPage: the open season is kept by the page, not by the panel. PageScroll/AnimePrompt: installing keeps the page in place.
DownloadEngine: connections wait until all of it is there (opened in the last moments, the first one was gone).
Tests: BrowseTest, UnfinishedTest.openedInTheLastMoments.

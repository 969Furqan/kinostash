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

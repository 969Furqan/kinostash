# Third-party components

| Component | How it is used | License |
|---|---|---|
| [nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile) `libnode.so` v18.20.4 | Downloaded at build time (SHA-256 pinned) and bundled in the APK | MIT (Node.js license) |
| Android NDK `libc++_shared.so` | Bundled C++ runtime needed by `libnode.so` | Apache-2.0 with LLVM exception |
| [libass](https://github.com/libass/libass) 0.17.5, as packaged by [libass-android](https://github.com/peerless2012/libass-android) (MIT) | Draws styled subtitles on phone and TV; `libass.so` is taken out of the package at build time (SHA-256 pinned) and bundled in the APK. In it: [FreeType](https://freetype.org), [FriBidi](https://github.com/fribidi/fribidi), [HarfBuzz](https://github.com/harfbuzz/harfbuzz), [Fontconfig](https://www.freedesktop.org/wiki/Software/fontconfig/), [libunibreak](https://github.com/adah1972/libunibreak) | ISC (libass), FreeType License, LGPL-2.1-or-later (FriBidi), MIT (HarfBuzz, Fontconfig), zlib (libunibreak) |
| [FFmpeg](https://ffmpeg.org) 8.1.4 (`libavcodec`, `libavutil`) | Decodes sound (Dolby Digital Plus, DTS, TrueHD…) and, on phones, pictures (HEVC and H.264 with ten bits…) the device has no decoder for; and the small pictures over the seek bar, on Windows too. Only those decoders are built, unchanged, by `decoders/build.sh` from the release at ffmpeg.org (SHA-256 pinned), into `libdecoders.so` (`decoders.dll` on Windows), which you can rebuild and replace with it | LGPL-2.1-or-later (nothing that needs the GPL is included) |
| [AndroidX Media3](https://github.com/androidx/media) (ExoPlayer) | Video player | Apache-2.0 |
| Jetpack Compose, AndroidX, Kotlin coroutines | UI and app framework | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp) | HTTP client | Apache-2.0 |
| [Coil](https://github.com/coil-kt/coil) | Image loading | Apache-2.0 |
| [Timber](https://github.com/JakeWharton/timber) | Logging | Apache-2.0 |

**Not included in this repository or the APK:** Stremio's streaming server (`server.js`). Kinostash
downloads it at runtime from Stremio's own download server (`dl.strem.io`) and runs it on the device,
the same way Stremio's desktop apps obtain it. It remains subject to Stremio's terms.

Kinostash is not affiliated with or endorsed by Stremio. Addons are third-party services chosen by the user.

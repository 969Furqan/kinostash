package app.kinostash.android.ui

import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * Posters and backgrounds (same on Android and desktop): a short fade-in instead of popping in,
 * memory capped to a share of the app's memory (long Home pages hold hundreds of posters), and a
 * disk cache so posters seen before show at once after a restart instead of downloading again.
 */
object Images {
    fun install(cacheDir: File) {
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .crossfade(150)
                .memoryCache { MemoryCache.Builder().maxSizePercent(ctx, 0.15).build() }
                .diskCache { DiskCache.Builder().directory(File(cacheDir, "images").toOkioPath()).maxSizeBytes(256L * 1024 * 1024).build() }
                .build()
        }
    }

    /** Bytes the cached pictures and subtitles take on disk. */
    fun cachedBytes(cacheDir: File): Long = listOf("images", "subs").sumOf { d ->
        File(cacheDir, d).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Clear cached pictures (disk and memory) and downloaded subtitle files; they come back as needed. */
    fun clearCache(ctx: coil3.PlatformContext, cacheDir: File) {
        val loader = SingletonImageLoader.get(ctx)
        loader.memoryCache?.clear()
        loader.diskCache?.clear()
        File(cacheDir, "subs").deleteRecursively()
    }

    /**
     * Fetch [url] into the caches now, so it shows instantly when it's needed (e.g. the next banner), to fill [width] × [height]
     * pixels. (Without a size it would be unpacked as it is: some addons have backgrounds in 4K, which take 33 MB each.)
     */
    @androidx.compose.runtime.Composable
    fun Preload(url: String?, width: Int, height: Int) {
        val ctx = coil3.compose.LocalPlatformContext.current
        androidx.compose.runtime.LaunchedEffect(url, width, height) {
            if (url != null && width > 0 && height > 0) SingletonImageLoader.get(ctx).enqueue(coil3.request.ImageRequest.Builder(ctx).data(url).size(width, height).scale(coil3.size.Scale.FILL).build())
        }
    }
}

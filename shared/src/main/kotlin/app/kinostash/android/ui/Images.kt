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
}

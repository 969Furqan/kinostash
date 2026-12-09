package app.kinostash.android.downloads

import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return String.format(Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
}

/** Space this download takes now: the whole file once complete, else what's downloaded so far. */
val DownloadItem.onDisk: Long get() = if (status == DownloadStatus.COMPLETED) bytesTotal else bytesDone.coerceAtLeast(0)

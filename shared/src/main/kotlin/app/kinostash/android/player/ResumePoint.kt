package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.downloads.OfflineDownloads

/** Where a video starts, for the phone, TV and desktop players alike. */
object ResumePoint {
    @Volatile private var next: Pair<String, Long>? = null

    /** The next time [videoId] starts, start at [ms] (Play on TV: where the phone was). */
    fun startNextAt(videoId: String, ms: Long) { next = videoId to ms }

    /**
     * Where [videoId] should start: a position handed over for it, else (with resume on) where the
     * person watching left it. A download's own saved position is only used when they have no
     * history for it: it's shared by everyone on the device, the history is theirs (profiles).
     */
    fun of(videoId: String, downloadId: String?, autoResume: Boolean): Long {
        next?.let { (id, ms) -> if (id == videoId) { next = null; return ms } }
        if (!autoResume) return 0L
        if (Core.history.entries.value.any { it.videoId == videoId }) return Core.history.positionFor(videoId)
        return downloadId?.let { id -> runCatching { OfflineDownloads.store.get(id)?.positionMs }.getOrNull() }?.takeIf { it > 0 } ?: 0L
    }
}

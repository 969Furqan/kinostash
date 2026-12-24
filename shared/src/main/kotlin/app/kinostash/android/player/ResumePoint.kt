package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.downloads.OfflineDownloads

/** Where a video starts, for the phone, TV and desktop players alike. */
object ResumePoint {
    /** (video, position, when handed over). */
    @Volatile private var next: Triple<String, Long, Long>? = null

    /** The next time [videoId] starts (within a couple of minutes), start at [ms] (Play on TV: where the phone was). */
    fun startNextAt(videoId: String, ms: Long) { next = Triple(videoId, ms, System.currentTimeMillis()) }

    /** How far into the film it would go on, as a share of it (about: for what's there of a download that isn't finished). */
    fun share(d: app.kinostash.android.downloads.DownloadItem): Float {
        val e = Core.history.entries.value.firstOrNull { it.videoId == (d.videoId ?: d.id) } ?: return 0f
        val at = if (Core.settings.autoResume) Core.history.positionFor(e.videoId) else 0L
        return if (at > 1 && e.durationMs > 1) (at.toFloat() / e.durationMs).coerceIn(0f, 1f) else 0f
    }

    /**
     * Where [videoId] should start: a position handed over for it, else (with resume on) where the
     * person watching left it. A download's own saved position is only used when they have no
     * history for it: it's shared by everyone on the device, the history is theirs (profiles).
     */
    fun of(videoId: String, downloadId: String?, autoResume: Boolean): Long {
        next?.let { (id, ms, at) ->
            next = null // used once, or dropped: a stale handover mustn't apply to some later play
            if (id == videoId && System.currentTimeMillis() - at < 2 * 60_000L) return ms
        }
        if (!autoResume) return 0L
        if (Core.history.entries.value.any { it.videoId == videoId && !it.upNext }) return Core.history.positionFor(videoId)
        return downloadId?.let { id -> runCatching { OfflineDownloads.store.get(id)?.positionMs }.getOrNull() }?.takeIf { it > 0 } ?: 0L
    }
}

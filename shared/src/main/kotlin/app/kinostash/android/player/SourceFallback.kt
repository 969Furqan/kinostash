package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker

/**
 * Keeps a video playing when its copy lets you down: a copy that errors or doesn't start in time
 * is swapped for the next best one (up to [MAX_SWITCHES] per video, never one already tried), and
 * a dropped connection mid-film is first simply reconnected. Settings → Player can turn it off.
 */
class SourceFallback(private val now: () -> Long = System::currentTimeMillis) {
    private val tried = HashSet<String>()
    var switches = 0
        private set
    private var lastSameRetry = 0L

    /** Remember [s] so it isn't picked again (also for copies you switch away from yourself). */
    fun noteTried(s: StreamItem?) { s?.let { tried += key(it) } }

    /** A dropped connection after it started: reconnect the same copy, at most once every 2 minutes. */
    fun retrySame(): Boolean {
        val t = now()
        if (lastSameRetry != 0L && t - lastSameRetry < SAME_RETRY_GAP_MS) return false
        lastSameRetry = t
        return true
    }

    /** The next copy to try among [streams], or null when none are left (or enough were tried). */
    fun choose(streams: List<StreamItem>, current: StreamItem?, pref: QualityPref): StreamItem? {
        noteTried(current)
        if (switches >= MAX_SWITCHES) return null
        val left = streams.filter { it.isPlayable && key(it) !in tried }
        if (left.isEmpty()) return null
        // Same quality as what you were getting first, then whatever the picker likes best.
        val same = current?.quality?.let { q -> left.filter { it.quality == q } }.orEmpty()
        return (StreamPicker.pick(same, pref) ?: StreamPicker.pick(left, pref) ?: left.first()).also { switches++ }
    }

    suspend fun next(type: String, videoId: String, current: StreamItem?, pref: QualityPref): StreamItem? {
        val streams = runCatching { Core.addons.streams(type, videoId) }.getOrDefault(emptyList())
        return choose(streams, current, pref)
    }

    companion object {
        const val MAX_SWITCHES = 3
        const val SAME_RETRY_GAP_MS = 120_000L
        /** No picture yet after this long: try another copy (torrents only when hardly any data comes). */
        const val START_TIMEOUT_TORRENT_MS = 45_000L
        const val START_TIMEOUT_LINK_MS = 30_000L
        /** A torrent fetching faster than this is just a slow start, not a dead copy. */
        const val STARTING_SPEED = 96L * 1024
        /** Mid-film: once a better copy is offered, switch to it if still stuck after this long. */
        const val STALL_SWITCH_MS = 30_000L

        fun key(s: StreamItem): String = s.infoHash?.let { it.lowercase() + ":" + (s.fileIdx ?: -1) } ?: s.url.orEmpty()

        /** Whether a copy that hasn't shown a picture after [elapsedMs] should be given up on. */
        fun startTimedOut(elapsedMs: Long, torrent: Boolean, speed: Long): Boolean =
            if (torrent) elapsedMs >= START_TIMEOUT_TORRENT_MS && speed < STARTING_SPEED else elapsedMs >= START_TIMEOUT_LINK_MS

        /** "Switched to another copy (1080p · 214 seeders)". */
        fun switchedNote(s: StreamItem): String =
            "Switched to another copy" + listOfNotNull(app.kinostash.android.data.VideoQuality.label(s.quality), s.seeders?.let { "$it seeders" }).joinToString(" · ").let { if (it.isEmpty()) "" else " ($it)" }
    }
}

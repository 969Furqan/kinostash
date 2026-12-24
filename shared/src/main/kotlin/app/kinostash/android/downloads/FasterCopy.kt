package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/**
 * A torrent download with almost no one sharing it can crawl for hours. When one is stuck, the
 * Downloads screen offers to swap it for a better-seeded copy of the same episode or movie
 * (same quality when there is one), found through the same addons.
 */
object FasterCopy {
    /** After this long, a torrent download is judged on its average speed. */
    const val GRACE_MS = 3 * 60_000L
    /** Below this average (bytes/s) with few peers, it's stuck. */
    const val SLOW_SPEED = 40L * 1024
    /** A replacement needs at least this many seeds. */
    const val MIN_SEEDS = 20

    private val _stuck = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of torrent downloads that are barely moving. */
    val stuck: StateFlow<Set<String>> = _stuck

    /** Whether a download that has run [elapsedMs] and fetched [gotBytes] since, with [peers], is stuck. */
    fun isStuck(elapsedMs: Long, gotBytes: Long, peers: Int): Boolean =
        elapsedMs >= GRACE_MS && gotBytes * 1000 / elapsedMs < SLOW_SPEED && peers < 5

    /** A torrent that has found nobody to download from after this long is swapped automatically. */
    const val DEAD_MS = 90_000L

    /** Whether a download has run [elapsedMs] without a byte and the torrent server sees no [peers] at all. */
    fun isDead(elapsedMs: Long, bytesDone: Long, peers: Int): Boolean =
        elapsedMs >= DEAD_MS && bytesDone == 0L && peers == 0

    /** Episodes and movies already swapped on their own this run, so a bad batch of copies can't loop. */
    private val autoSwitched = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /**
     * Swaps a torrent nobody is sharing for a well-seeded copy without waiting to be asked, once per
     * episode or movie. Runs outside the download's own job, which the swap cancels.
     */
    internal fun autoSwitch(item: DownloadItem) {
        val key = item.videoId ?: return
        if (!autoSwitched.add(key)) return
        scope.launch {
            val msg = switch(item)
            if (msg.startsWith("Switched")) Core.platform.toast("\"${item.title}\" had no one sharing it. $msg.")
        }
    }

    internal fun mark(id: String, stuck: Boolean) {
        _stuck.value = if (stuck) _stuck.value + id else _stuck.value - id
    }

    /** "1080p", "2160p"… from the download's subtitle ("1080P · 1.4 GB · Torrentio"). */
    private fun qualityOf(item: DownloadItem): String? = app.kinostash.android.data.VideoQuality.parse(item.subtitle)?.key

    /** The best-seeded other torrent of the same quality (any quality when the download's isn't known or none match). */
    fun pick(streams: List<StreamItem>, item: DownloadItem): StreamItem? {
        val candidates = streams.filter { it.isTorrent && it.infoHash != item.infoHash && (it.seeders ?: 0) >= MIN_SEEDS }
            .let { app.kinostash.android.data.StreamPicker.sounding(it, sound(item, streams)) }
        val q = qualityOf(item)
        val same = if (q != null) candidates.filter { it.quality == q } else candidates
        return (same.ifEmpty { candidates }).maxByOrNull { it.seeders ?: 0 }
    }

    /** (Not a dub in place of the original.) */
    private fun sound(item: DownloadItem, copies: List<StreamItem>) = app.kinostash.android.player.Sound.wish(item.metaType, item.metaId, copies)

    /** Replace [item] with a better copy; the message says what happened. */
    suspend fun switch(item: DownloadItem): String {
        val videoId = item.videoId ?: return "Can't look for another copy of this download"
        val streams = runCatching { Core.addons.streams(item.metaType ?: "movie", videoId) }.getOrDefault(emptyList())
        val better = pick(streams, item) ?: return "No better-seeded copy found. Try again later."
        val meta = DownloadMeta(
            title = item.title, poster = item.poster, metaType = item.metaType ?: "movie", metaId = item.metaId ?: videoId,
            videoId = videoId, showName = item.showName ?: item.title.substringBefore(" · "),
            season = item.season, episode = item.episode, episodeTitle = item.episodeTitle,
        )
        OfflineDownloads.enqueue(better, meta) ?: return "That copy can't be downloaded"
        OfflineDownloads.delete(item.id)
        mark(item.id, false)
        return "Switched to a copy with ${better.seeders} seeds" + (better.quality?.let { " (${app.kinostash.android.data.VideoQuality.label(it)})" } ?: "")
    }

    // --- Failed downloads ------------------------------------------------------------------

    /** Copies already tried per episode or movie this run (their source urls), so failures can't loop. */
    private val tried = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    /** How often each has been replaced since you asked for it. */
    private val replaced = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** At most this many replacements for one episode or movie, until you ask for it again. */
    const val MAX_REPLACEMENTS = 2

    /** The copies (their source urls) of [videoId] that have been tried and didn't work out, since Kinostash was opened. */
    fun tried(videoId: String): Set<String> = tried[videoId]?.let { synchronized(it) { it.toSet() } }.orEmpty()

    /** You asked for [videoId] again: should it fail, it may be replaced again, too. */
    internal fun askedAgain(videoId: String) { replaced.remove(videoId) }

    /** Another copy for a download that failed: never one already tried, within your quality and size limit. */
    fun pickReplacement(
        streams: List<StreamItem>, tried: Set<String>, pref: app.kinostash.android.data.QualityPref, maxBytes: Long?,
        sound: app.kinostash.android.data.SoundWish = app.kinostash.android.data.SoundWish.ANY,
    ): StreamItem? {
        val left = streams.filter { s -> s.isPlayable && OfflineDownloads.sourceUrlOf(s)?.let { it !in tried } == true }
        return app.kinostash.android.data.StreamPicker.pick(left, pref, forDownload = true, maxBytes = maxBytes, sound = sound)
    }

    /**
     * A download that kept failing (or whose link is dead) is replaced by another copy of the same
     * episode or movie, keeping its place. Returns false (and does nothing) when it can't look for one;
     * otherwise [onNone] runs if no other copy turns up.
     */
    internal fun replaceFailed(item: DownloadItem, reason: String, onNone: () -> Unit): Boolean {
        val videoId = item.videoId ?: return false
        val seen = tried.getOrPut(videoId) { java.util.Collections.synchronizedSet(mutableSetOf()) }
        seen += item.sourceUrl
        if (replaced.merge(videoId, 1, Int::plus)!! > MAX_REPLACEMENTS) return false
        scope.launch {
            val streams = runCatching { Core.addons.streams(item.metaType ?: "movie", videoId) }.getOrDefault(emptyList())
            val next = pickReplacement(streams, tried(videoId), Core.settings.quality, Core.settings.downloadMaxBytes, sound(item, streams))
            if (next == null) { onNone(); return@launch }
            OfflineDownloads.sourceUrlOf(next)?.let { seen += it }
            val meta = DownloadMeta(
                title = item.title, poster = item.poster, metaType = item.metaType ?: "movie", metaId = item.metaId ?: videoId,
                videoId = videoId, showName = item.showName ?: item.title.substringBefore(" · "),
                season = item.season, episode = item.episode, episodeTitle = item.episodeTitle,
            )
            val added = OfflineDownloads.enqueue(next, meta)
            if (added == null) { onNone(); return@launch }
            OfflineDownloads.store.update(added.id) { it.copy(addedAt = item.addedAt) } // keeps its place in line
            OfflineDownloads.delete(item.id)
            Core.platform.toast(
                "\"${item.title}\" couldn't be downloaded ($reason). Downloading another copy" +
                    (next.quality?.let { " (${app.kinostash.android.data.VideoQuality.label(it)})" } ?: "") + ".",
                long = true,
            )
        }
        return true
    }
}

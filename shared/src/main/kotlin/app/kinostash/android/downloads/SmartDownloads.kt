package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Smart downloads: finish a downloaded episode and the next ones download by themselves, so there's
 * always something ready offline. One that isn't out yet downloads once it is. Off by default; set
 * in Settings → Downloads. Or for one show, on its page: every new episode downloads when it's out
 * ([follow]). [FollowedShows] has the shows this looks after.
 */
object SmartDownloads {
    private val prefs get() = Core.platform.prefs("downloads")

    /** How many upcoming episodes to keep downloaded (0 = off). */
    var ahead: Int
        get() = prefs.getInt("smart_ahead", 0).coerceIn(0, 3)
        set(v) {
            val on = ahead == 0 && v > 0
            prefs.edit().putInt("smart_ahead", v.coerceIn(0, 3)).apply()
            if (on) followRecent()
            followed.checkAllNow()
            Core.appScope.launch { runCatching { check() } }
        }

    private var shows: Pair<File, FollowedShows>? = null
    /** The shows being looked after, for the profile in use. */
    val followed: FollowedShows
        @Synchronized get() {
            val dir = Core.platform.profileDir
            return shows?.takeIf { it.first == dir }?.second ?: FollowedShows(dir).also { shows = dir to it }
        }

    /** Whether new episodes of a show download by themselves. */
    fun looksAfter(s: FollowedShows.Show?): Boolean = s != null && !s.off && (s.since > 0 || ahead > 0)

    /** From a show's page: its new episodes download by themselves from now on, or not any more. */
    fun follow(meta: MetaDetail, on: Boolean, now: Long = System.currentTimeMillis()) {
        if (on) {
            // From the furthest one you've watched; none of it, and only what comes out from now on.
            val all = episodes(meta)
            val last = all.lastOrNull { Core.history.isWatched(it.id) } ?: all.lastOrNull { v -> v.releasedAt?.let { it <= now } == true }
            followed.follow(meta.id, meta.type, meta.name, last?.id.orEmpty(), now)
        } else followed.update(meta.id) { it.copy(off = true, since = 0) }
        Core.platform.toast(
            if (on) "New episodes of ${meta.name} download by themselves now" + (if (Core.platform.runsWhenClosed) "" else ", while Kinostash is open")
            else "New episodes of ${meta.name} don't download by themselves any more",
            long = true,
        )
        Core.appScope.launch { runCatching { check() } }
    }

    /** The switch for a show in Settings. */
    fun turn(metaId: String, on: Boolean, now: Long = System.currentTimeMillis()) {
        followed.update(metaId) { if (on) it.copy(off = false, since = if (it.since == 0L && ahead == 0) now else it.since, checkAt = 0) else it.copy(off = true) }
        Core.appScope.launch { runCatching { check() } }
    }

    /** Where a show stands, in words. */
    fun status(s: FollowedShows.Show, now: Long = System.currentTimeMillis()): String = when {
        !looksAfter(s) -> "Off"
        s.next == null -> "The next ones download once they're out"
        s.nextAt > now -> "${s.next} downloads once it's out · ${app.kinostash.android.ui.dayLabel(s.nextAt)}"
        else -> "${s.next} is out; downloads once there's a good copy"
    }

    /** A show's episodes in order (specials left out). */
    private fun episodes(meta: MetaDetail) = meta.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))

    /** The [count] aired episodes after [videoId], in order (specials left out). */
    fun nextEpisodes(meta: MetaDetail, videoId: String, count: Int, now: Long = System.currentTimeMillis()): List<Video> {
        if (count <= 0) return emptyList()
        val ordered = episodes(meta)
        val i = ordered.indexOfFirst { it.id == videoId }
        if (i < 0) return emptyList()
        // Only episodes known to be out: one with no date yet is announced, not aired.
        return ordered.drop(i + 1).filter { v -> v.releasedAt?.let { it <= now } == true }.take(count)
    }

    /** What to do for a show now: the episodes to download, when to look again (null: it's over, with nothing left), and the one that's out next. */
    data class Plan(val get: List<Video>, val checkAt: Long?, val next: Video? = null)

    /**
     * Keeps [ahead] episodes ready after the last one you finished, skipping ones you've [watched],
     * and for a show you asked for, all that have come out since. Those you [have], and any that
     * downloaded by themselves before (you may have deleted one), count.
     */
    fun plan(meta: MetaDetail, show: FollowedShows.Show, ahead: Int, watched: (String) -> Boolean, have: Set<String>, now: Long): Plan {
        val ordered = episodes(meta)
        val i = ordered.indexOfFirst { it.id == show.lastVideoId }
        if (i < 0 && show.lastVideoId.isNotEmpty()) return Plan(emptyList(), now + DAY_MS) // not in this addon's list (any more?): look again tomorrow
        val left = ordered.drop(i + 1).filter { !watched(it.id) }
        if (left.isEmpty() && meta.status.equals("Ended", true)) return Plan(emptyList(), null)
        // Asked for on its page: every new one as it comes out as well, though not a whole season at once.
        val next = left.filter { it.releasedAt != null }
            .filterIndexed { n, v -> n < ahead || show.since in 1 until v.releasedAt!! }.take(maxOf(ahead, MOST))
        val get = next.filter { it.releasedAt!! <= now && it.id !in have && it.id !in show.got }
        // Soon after the next one is out; and dates move and you watch on other devices, so now and then in any case.
        val airs = next.firstOrNull { it.releasedAt!! > now }
        val every = if (show.since == 0L && now - show.finishedAt > LEFT_MS) 7 * DAY_MS else DAY_MS
        return Plan(get, minOf(now + every, airs?.let { it.releasedAt!! + SOON_MS } ?: Long.MAX_VALUE), airs)
    }

    /** Called when an episode is watched to the end. */
    fun onFinished(e: WatchEntry) {
        if (e.type == "movie") return
        // Besides shows asked for: only ones watched from downloads, as people who download are the ones who want more.
        if (followed[e.metaId] == null) {
            if (ahead == 0 || OfflineDownloads.store.items.value.none { it.videoId == e.videoId && it.status == DownloadStatus.COMPLETED }) return
        }
        followed.finished(e.metaId, e.type, e.name, e.videoId, System.currentTimeMillis())
        Core.appScope.launch { runCatching { check() } }
    }

    private val checking = Mutex()

    /** Looks for the next episodes of the shows that are due and starts downloading them. Returns how many it started. */
    suspend fun check(now: Long = System.currentTimeMillis()): Int = checking.withLock {
        try { look(now) } finally { runCatching { Core.platform.lookForEpisodesAt(nextCheckAt()) } }
    }

    /** When there's something to look for next; null while there's nothing to look after. */
    fun nextCheckAt(): Long? = followed.shows.value.filter(::looksAfter).minOfOrNull { it.checkAt }

    private suspend fun look(now: Long): Int {
        if (ahead > 0 && followed.isNew) followRecent(now) // it was on in a version that didn't look after shows yet
        // Nothing of it watched for half a year, and not asked for: let it go.
        followed.shows.value.filter { it.since == 0L && now - it.finishedAt > FORGET_MS }.forEach { followed.remove(it.metaId) }
        var started = 0
        for (s in followed.shows.value.filter { looksAfter(it) && it.checkAt <= now }) {
            val meta = MetaCache.load(s.type, s.metaId)
            if (meta == null) { followed.update(s.metaId) { it.copy(checkAt = now + RETRY_MS) }; continue }
            val have = OfflineDownloads.store.items.value.mapNotNull { it.videoId }.toSet()
            val plan = plan(meta, s, maxOf(1, ahead), Core.history::isWatched, have, now)
            if (plan.checkAt == null) { followed.remove(s.metaId); continue }
            val got = ArrayList<Video>()
            var missing: Video? = null
            for (v in plan.get) if (download(meta, v, now)) got += v else { missing = missing ?: v }
            started += got.size
            followed.update(s.metaId) { f ->
                // (You may have finished another episode meanwhile: that one's search comes next, unchanged.)
                if (f.lastVideoId != s.lastVideoId) f.copy(got = f.got + got.map { it.id }) else f.copy(
                    got = f.got + got.map { it.id },
                    misses = if (missing != null) f.misses + 1 else 0,
                    checkAt = if (missing != null) now + BACKOFF_H[f.misses.coerceAtMost(BACKOFF_H.lastIndex)] * HOUR_MS else plan.checkAt,
                    next = (missing ?: plan.next)?.let(::code), nextAt = (missing ?: plan.next)?.releasedAt ?: 0,
                )
            }
            if (got.isNotEmpty() && Core.platform.inFront()) Core.platform.toast(
                if (got.size == 1) "Smart downloads: downloading ${meta.name} ${TitleActions.label(got[0])}"
                else "Smart downloads: downloading the next ${got.size} episodes of ${meta.name}",
            )
        }
        return started
    }

    private fun code(v: Video) = if (v.season != null && v.episode != null) "S${v.season}E${v.episode}" else v.title

    /** Starts downloading an episode; false when there's no copy of it yet, or not a good one so soon after it came out. */
    private suspend fun download(meta: MetaDetail, v: Video, now: Long): Boolean {
        val s = Core.settings
        val copies = try { Core.addons.streamsFlow(meta.type, v.id, fresh = true).last().items } catch (e: CancellationException) { throw e } catch (_: Exception) { return false }
        val best = StreamPicker.pick(copies, s.quality, forDownload = true, maxBytes = s.downloadMaxBytes) ?: return false
        // The first copies of a new episode are often poor ones: yours usually follows within hours.
        if (!StreamPicker.isRight(best, s.quality) && now - (v.releasedAt ?: 0) < SETTLE_MS) return false
        return TitleActions.autoDownload(meta, v).let { it.startsWith("Downloading") || it.startsWith("Already") }
    }

    /** Turned on: carry on with the shows you've been watching from downloads lately. */
    private fun followRecent(now: Long = System.currentTimeMillis()) {
        val f = followed
        val downloaded = OfflineDownloads.store.items.value.mapNotNull { it.metaId }.toSet()
        Core.history.entries.value
            .filter { it.type != "movie" && it.finished && it.metaId in downloaded && f[it.metaId] == null && now - it.updatedAt < 60 * DAY_MS }
            .groupBy { it.metaId }.values.map { l -> l.maxBy { it.updatedAt } }
            .forEach { f.finished(it.metaId, it.type, it.name, it.videoId, it.updatedAt) }
    }

    /** While the app is open: looks at the start, when a show is due, once back online, and every hour. */
    fun start() {
        Core.appScope.launch {
            delay(20_000) // the app itself comes first
            while (true) {
                if (Connectivity.online.value) runCatching { check() }
                withTimeoutOrNull(((nextCheckAt() ?: Long.MAX_VALUE) - System.currentTimeMillis()).coerceIn(60_000, HOUR_MS)) {
                    Connectivity.online.first { !it }; Connectivity.online.first { it }
                }
            }
        }
    }

    private const val HOUR_MS = 3600_000L
    private const val DAY_MS = 24 * HOUR_MS
    /** The show's details couldn't be loaded: try again after this. */
    private const val RETRY_MS = 30 * 60_000L
    /** Copies of an episode don't turn up the minute it's out. */
    private const val SOON_MS = 30 * 60_000L
    /** Nothing of a show watched for this long: you've probably left it, so it's looked at less often. */
    private const val LEFT_MS = 45 * DAY_MS
    private const val FORGET_MS = 180 * DAY_MS
    /** Unwatched episodes kept ready at most of a show whose every new episode was asked for (a season can come out in one go). */
    private const val MOST = 5
    /** Until this long after an episode came out, a copy that isn't in your quality isn't taken. */
    private const val SETTLE_MS = 12 * HOUR_MS
    /** Hours until looking again for an episode that's out but has no (good) copy yet, longer each time. */
    private val BACKOFF_H = listOf(1, 1, 2, 4, 8, 12)
}

package app.kinostash.android.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kinostash.android.Core
import app.kinostash.android.data.DataUse
import app.kinostash.android.data.Room
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.appState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Watching on a connection that's paid for by the gigabyte. By your choice ([DataUse]) Play, the next episode
 * and replacements take copies that fit, and a torrent is fetched only a few minutes ahead ([AheadOnly]).
 */
object MobileData {
    /** You're on one now. */
    val on: Boolean get() = runCatching { Core.platform.isMetered() }.getOrDefault(false)
    /** It's to be used sparingly now. */
    val saving: Boolean get() = Core.settings.mobileData?.mbPerHour != null && on

    /** The room there is for a copy of this film or an episode of this show; null: as big as it likes. */
    fun room(type: String, metaId: String): Room? = Core.settings.mobileData?.takeIf { it.mbPerHour != null && on }?.room(hours(type, metaId))

    /** How long it is, as far as that's known. */
    fun hours(type: String, metaId: String): Double {
        val meta = MetaCache.get(type, metaId)
        val minutes = Room.minutes(meta?.runtime) ?: if (type == "movie") 110 else if (meta?.genres.orEmpty().any { it.equals("Animation", true) || it.equals("Anime", true) }) 24 else 45
        return minutes / 60.0
    }

    /** "On mobile data: 720p, 850 MB", when that's not what you'd get on Wi-Fi. */
    fun note(taken: StreamItem, onWifi: StreamItem?): String? {
        if (onWifi == null || onWifi.key == taken.key || onWifi.videoQuality == taken.videoQuality) return null
        return "On ${Core.platform.meteredName}: " + about(taken)
    }

    /** "720p, 850 MB" */
    fun about(s: StreamItem): String = listOfNotNull(VideoQuality.label(s.quality), s.sizeBytes?.let { formatBytes(it) }).joinToString(", ").ifEmpty { "a smaller copy" }

    // --- Asked once, the first time something is played on such a connection ------------------

    /** What [use] would mean for the film you're about to watch. */
    class Offer(val use: DataUse, val copy: StreamItem?)
    class Question(val offers: List<Offer>) { internal val answer = CompletableDeferred<DataUse?>() }

    var question by appState { mutableStateOf<Question?>(null) }
        private set
    private val asking = Mutex()
    /** Screens that can show it. */
    internal val hosts = AtomicInteger()

    /** It hasn't been chosen yet, and it makes a difference for [copy]. */
    fun mustAsk(copy: StreamItem, type: String, metaId: String): Boolean =
        Core.settings.mobileData == null && hosts.get() > 0 && on && DataUse.MB_500.room(hours(type, metaId))?.has(copy) == false

    /** Asks, with the copy each choice would play ([copyFor]). Null: not now, so nothing plays. */
    suspend fun ask(copyFor: (DataUse) -> StreamItem?): DataUse? = asking.withLock {
        Core.settings.mobileData ?: Question(DataUse.entries.map { Offer(it, copyFor(it)) }).let { q ->
            question = q
            try { q.answer.await() } finally { question = null }
        }
    }

    fun answer(use: DataUse?) {
        if (use != null) Core.settings.mobileData = use
        question?.answer?.complete(use)
    }

    // --- Leaving Wi-Fi with a film on ---------------------------------------------------------

    /** The film that's on. */
    interface Film {
        val request: PlayRequest
        /** It streams (it isn't a download). */
        val streams: Boolean
        /** How much of it is left, in ms. */
        val leftMs: Long
        fun change(to: StreamItem)
    }

    /** Runs as long as the player: when you leave Wi-Fi, a copy that takes more than you allow gives way to one that doesn't. */
    suspend fun whileOn(film: Film, everyMs: Long = 3_000) {
        var free = false // (you were on Wi-Fi: what you pick by hand on mobile data stays)
        while (true) {
            if (!on) { if (runCatching { Core.platform.hasNetwork() }.getOrDefault(false)) free = true }
            else if (free) {
                delay(everyMs)
                if (on) { free = false; runCatching { left(film) } }
            }
            delay(everyMs)
        }
    }

    private suspend fun left(film: Film) {
        val req = film.request
        val now = req.stream ?: return
        val room = room(req.metaType, req.metaId) ?: return
        if (!film.streams || req.party != null || film.leftMs < WORTH_IT_MS || room.has(now)) return
        val copies = Core.addons.streams(req.metaType, req.videoId)
        val next = StreamPicker.pick(copies, TrackMemory.quality(req.metaId), sound = Sound.wish(req.metaType, req.metaId, copies), room = room) ?: return
        // (Hardly smaller: not worth the change.)
        if (next.key == now.key || room.takes(next) > room.takes(now) * 0.7 || film.request.stream?.key != now.key) return
        Core.platform.toast("On ${Core.platform.meteredName} now: changing to ${about(next)}", long = true)
        film.change(next)
    }

    private const val WORTH_IT_MS = 10 * 60_000L
}

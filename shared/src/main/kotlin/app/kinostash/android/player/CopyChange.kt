package app.kinostash.android.player

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import app.kinostash.android.data.FilmIndex
import app.kinostash.android.data.RangeFile
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Changes to another copy of the film while this one plays on. What a player needs first comes in
 * meanwhile, through the streaming server, which keeps it for the player: the start of the file, its
 * index, and the part the film is at. Then the player changes over, which takes a moment instead of as
 * long as it takes to find a torrent's others and get going with them. One that doesn't come in fast
 * enough to play without stopping isn't changed to: the film stays with the copy it has.
 */
class CopyChange(
    private val scope: CoroutineScope,
    private val film: Film,
    /** The player reads the file's fonts, chapters and tags before it starts, wherever they are (VLC does). */
    private val readsExtras: Boolean = false,
    private val mostMs: Long = MOST_MS,
    private val stuckMs: Long = STUCK_MS,
) {
    /** The film that's on. */
    interface Film {
        /** (These two are asked from any thread.) */
        val positionMs: Long
        val durationMs: Long
        /** It's meant to play (not paused by you). */
        val playing: Boolean
        /** There's a picture, and no trouble with its copy. */
        val shows: Boolean
        /** It's waiting for more of its copy to come in. */
        val waiting: Boolean
        /** Where [stream] can be read from; null when it can't. */
        suspend fun address(stream: StreamItem): String?
        /** Change over to [stream], at this moment. [byHand]: you asked for it now, so it plays, too. */
        fun change(stream: StreamItem, byHand: Boolean)
        /** [stream] won't do, so nothing changes. */
        fun stay(stream: StreamItem, why: Why)
    }

    enum class Why { NOBODY_ANSWERS, TOO_SLOW }

    private val _next = mutableStateOf<StreamItem?>(null)
    /** The copy that's getting ready, if any. */
    val next: State<StreamItem?> = _next
    private var job: Job? = null

    /** Change to [stream]: once it's ready when the film can play on until then, else right away. Asked for the same one again: right away, too. */
    fun to(stream: StreamItem) {
        if (_next.value?.key == stream.key) return now()
        cancel()
        // (A link starts at once, and so does a download. Nothing plays: there's nothing to go on with.)
        if (!stream.isTorrent || OfflineDownloads.completedFileFor(stream) != null || !film.shows || !film.playing) return film.change(stream, byHand = true)
        synchronized(this) {
            _next.value = stream
            job = scope.launch {
                val why = prepare(stream)
                if (taken(stream)) if (why == null) film.change(stream, byHand = false) else { film.stay(stream, why); drop(stream) }
            }
        }
    }

    /** Don't wait for it to be ready. */
    fun now() {
        val stream = _next.value ?: return
        val getting = job
        if (taken(stream)) { getting?.cancel(); film.change(stream, byHand = true) }
    }

    /** Stay with the copy that's on. */
    fun cancel() {
        val dropped = synchronized(this) { _next.value.also { job?.cancel(); job = null; _next.value = null } } ?: return
        drop(dropped)
    }

    /** Nothing more of [stream] is needed: on mobile data the streaming server is told so (by itself it goes on for a while). */
    private fun drop(stream: StreamItem) {
        val hash = stream.infoHash ?: return
        if (runCatching { MobileData.saving }.getOrDefault(false)) scope.launch { AheadOnly.Streaming.fetch(hash, false) }
    }

    /** [stream] isn't waited for any more. False: something else happened to it first. */
    private fun taken(stream: StreamItem): Boolean = synchronized(this) { (_next.value === stream).also { if (it) { _next.value = null; job = null } } }

    /** Null once [stream] is ready, or the film got stuck, and it's no loss to change over right away. */
    private suspend fun prepare(stream: StreamItem): Why? = coroutineScope {
        val getting = async(Dispatchers.Default) { get(stream) }
        val stuck = async {
            // (Stuck already when you picked the other one: likely that's why.)
            var most = if (film.waiting) minOf(stuckMs, STUCK_BEFORE_MS) else stuckMs
            var since = System.nanoTime()
            while (System.nanoTime() - since < most * 1_000_000) {
                delay(100)
                if (film.shows && !film.waiting) { since = System.nanoTime(); most = stuckMs }
            }
        }
        select<Why?> { getting.onAwait { it }; stuck.onAwait { null } }.also { coroutineContext.cancelChildren() }
    }

    private suspend fun get(stream: StreamItem): Why? {
        var some = false
        val ready = withTimeoutOrNull(mostMs) {
            var tries = 0
            while (true) {
                try { return@withTimeoutOrNull enough(RangeFile(film.address(stream) ?: return@withTimeoutOrNull false)) { some = true } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (e !is IOException || ++tries >= 3) return@withTimeoutOrNull false; delay(1_000) }
            }
            @Suppress("UNREACHABLE_CODE") false
        }
        return if (ready == true) null else if (some) Why.TOO_SLOW else Why.NOBODY_ANSWERS
    }

    /** Lets in what a player starts with. True once that's there; [some]: something came in. */
    private suspend fun enough(file: RangeFile, some: () -> Unit): Boolean {
        val size = file.size() ?: return false
        some()
        val index = FilmIndex.of(size, file) ?: FilmIndex.even(size, film.durationMs)
        if (readsExtras) for (part in index.extras) if (part.last - part.first < MOST_EXTRA) file.skim(part.first) { it <= part.last }
        while (true) {
            // From the key picture the film is at, until enough is there ahead of where it is by then.
            val from = index.offsetAt(film.positionMs)
            val start = index.timeAt(from)
            var moved = false
            file.skim(from) { upTo ->
                val at = film.positionMs; val there = index.timeAt(upTo)
                // You went somewhere else in the film, or it gets away from us.
                moved = at < start - 1_000 || (at > there && index.offsetAt(at) > upTo + FAR)
                !moved && there < at + AHEAD_MS
            }
            if (!moved) return true
        }
    }

    companion object {
        /** This much has to be there ahead of the film. */
        const val AHEAD_MS = 12_000L
        /** The film's own copy got stuck for this long: the other one can't do worse. */
        const val STUCK_MS = 3_000L
        private const val STUCK_BEFORE_MS = 700L
        /** Not ready by then: it won't play without stopping. */
        const val MOST_MS = 90_000L
        /** The part the film is at now begins this much further on than what has come in: better to go on from there. */
        private const val FAR = 4L * 1024 * 1024
        private const val MOST_EXTRA = 64L * 1024 * 1024

        /** What to say when the film stays with [now] because [next] won't do. */
        fun staying(next: StreamItem, now: StreamItem?, why: Why): String {
            val other = VideoQuality.label(next.quality); val this_ = VideoQuality.label(now?.quality)
            val still = if (this_ != null && this_ != other) "Still playing $this_." else "Still playing the one you had."
            return when (why) {
                Why.NOBODY_ANSWERS -> "Nobody who has the ${other?.let { "$it " }.orEmpty()}copy answered. $still"
                Why.TOO_SLOW -> "${other ?: "That copy"} comes in too slowly to play without stopping. $still"
            }
        }
    }
}

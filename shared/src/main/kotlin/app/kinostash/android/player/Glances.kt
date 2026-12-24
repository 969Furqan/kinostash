package app.kinostash.android.player

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import app.kinostash.android.data.FilmIndex
import app.kinostash.android.data.RangeFile
import app.kinostash.android.player.own.Native
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import kotlin.math.abs

/** A small picture of the film at [ms]. */
class Glance(val ms: Long, val picture: ImageBitmap)

/**
 * Small pictures of the film, for finding a place in it: you see where you're going before you're there. Each is one of the film's
 * key pictures, read and decoded by itself, and only while somebody's looking. The film that's on goes on as if nothing were.
 *
 * [mayFetch]: there's room for reading elsewhere in a film that comes over the network, so the one that's on doesn't have to wait for it.
 * [image]: makes something to draw out of points.
 */
class Glances(private val scope: CoroutineScope, private val mayFetch: () -> Boolean = { true }, private val decoder: Decoder = Decoder.Own, private val image: (IntArray, Int, Int) -> ImageBitmap?) {
    /** Makes a small picture out of [data], one of the film's (as [Native.glance] says). */
    interface Decoder {
        fun knows(kind: Int): Boolean
        fun picture(of: FilmIndex.Video, data: ByteArray, most: Int, size: IntArray): IntArray?

        /** The app's own, where it has them. */
        object Own : Decoder {
            override fun knows(kind: Int) = Native.knows(kind)
            override fun picture(of: FilmIndex.Video, data: ByteArray, most: Int, size: IntArray) = Native.glance(of.kind, of.extra, data, most, size)
        }
    }

    /** Where a film can be read. [near]: on this device, where it takes no time and nobody waits for it. */
    class Source(val name: String, val near: Boolean, val size: suspend () -> Long?, val reader: FilmIndex.Reader) {
        companion object {
            fun file(f: File) = Source(f.path, true, { f.length() }) { from, count ->
                RandomAccessFile(f, "r").use { r -> r.seek(from); ByteArray(minOf(count.toLong(), f.length() - from).coerceAtLeast(0).toInt()).also(r::readFully) }
            }
            /** From the streaming server, or wherever a link leads. */
            fun link(url: String) = RangeFile(url).let { r -> Source(url, false, r::size, r) }
        }
    }

    private val _now = mutableStateOf<Glance?>(null)
    /** The one for the place that's being looked at, as soon as it's there. */
    val now: State<Glance?> get() = _now
    private val _looking = mutableStateOf(false)
    /** Somebody's looking for a place: what would be in the way of the picture steps aside. */
    val looking: State<Boolean> get() = _looking
    private val _shape = mutableStateOf<Float?>(null)
    /** How wide this film's are for their height, once there's been one: the room for the next one can be kept. */
    val shape: State<Float?> get() = _shape

    @Volatile private var source: Source? = null
    @Volatile private var work: Job? = null
    private val wanted = MutableStateFlow<Long?>(null)
    @Volatile private var video: FilmIndex.Video? = null
    private val kept = object : LinkedHashMap<Int, Glance>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Glance>?) = size > KEPT
    }
    /** Two in a row that never came: it isn't asked again for a while. */
    private var missed = 0
    private var quietUntil = 0L

    /** The film that's on now. (Another copy of it has other pictures.) Null: one that can't be looked into. */
    fun of(film: Source?) {
        if (film?.name == source?.name) return
        done(); work?.cancel(); work = null
        source = film; video = null; missed = 0; quietUntil = 0; _shape.value = null
        synchronized(kept) { kept.clear() }
    }

    /** Somebody's looking for a place, and is at [ms]. */
    fun look(ms: Long) {
        _looking.value = true
        val film = source ?: return
        if (!decoder.knows(Native.H264)) return
        wanted.value = ms
        val v = video
        if (v != null) {
            // What's there already, at once. One from somewhere else would tell a lie, unless the right one is about to come.
            val i = v.at(ms)
            val has = synchronized(kept) { kept[i] ?: if (film.near) null else kept.values.minByOrNull { abs(it.ms - ms) }?.takeIf { abs(it.ms - ms) < CLOSE_MS } }
            if (has != null) _now.value = has else if (!film.near) _now.value = null
        }
        if (work == null) work = scope.launch(slowly) { run(film) }
    }

    /** The place is found, or nobody's looking any more. */
    fun done() { wanted.value = null; _now.value = null; _looking.value = false }

    private suspend fun run(film: Source) {
        val v = try {
            val size = withTimeoutOrNull(READ_MS) { film.size() } ?: throw java.io.IOException("No answer")
            withTimeoutOrNull(READ_MS) { FilmIndex.of(size, film.reader) ?: NONE } ?: throw java.io.IOException("No answer")
        } catch (e: CancellationException) { throw e } catch (e: java.io.IOException) {
            delay(AGAIN_MS); if (source === film) work = null; return // (the next one who looks tries again)
        }
        video = v.video?.takeIf { decoder.knows(it.kind) } ?: return // it hasn't any that can be shown, and won't
        // On this device each is there in a moment: one after the other, always the one that's wanted by then. From elsewhere it takes
        // longer, and may cost something: only where somebody stays for a moment, and no longer than that.
        if (film.near) wanted.collect { ms -> if (ms != null) show(film, ms) }
        else wanted.collectLatest { ms -> if (ms != null) { delay(REST_MS); show(film, ms) } }
    }

    private suspend fun show(film: Source, ms: Long) {
        val v = video ?: return; val i = v.at(ms)
        val g = synchronized(kept) { kept[i] } ?: make(film, v, i) ?: return
        val at = wanted.value ?: return
        if (source === film && (film.near || v.at(at) == i)) _now.value = g
    }

    private suspend fun make(film: Source, v: FilmIndex.Video, i: Int): Glance? {
        if (!film.near && (System.currentTimeMillis() < quietUntil || !mayFetch())) return null
        val data = try {
            if (film.near) v.picture(i, film.reader) else {
                val got = withTimeoutOrNull(READ_MS) { v.picture(i, film.reader) ?: ByteArray(0) }
                if (got != null) missed = 0 else if (++missed >= 2) { missed = 0; quietUntil = System.currentTimeMillis() + QUIET_MS }
                got
            }
        } catch (e: java.io.IOException) { null }
        if (data == null || data.isEmpty()) return null
        val size = IntArray(2)
        val points = decoder.picture(v, data, MOST, size) ?: return null
        val g = Glance(v.times[i], image(points, size[0], size[1]) ?: return null)
        synchronized(kept) { kept[i] = g }
        if (_shape.value == null) _shape.value = size[0].toFloat() / size[1]
        return g
    }

    companion object {
        /** Enough for the card above the bar, on a big screen too. */
        const val MOST = 320
        private const val KEPT = 60
        private const val CLOSE_MS = 15_000L
        private const val REST_MS = 150L
        private const val READ_MS = 8_000L
        private const val AGAIN_MS = 10_000L
        private const val QUIET_MS = 60_000L
        private val NONE = FilmIndex.even(1, 1)
        /** All of it on one thread, behind everything else the device has to do. */
        private val slowly by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "Glances").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }.asCoroutineDispatcher() }
    }
}

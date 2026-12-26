package app.kinostash.android.downloads

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Somebody watches a download while it comes in: where in the file they are. A player reads it over one connection or more (it looks up
 * things at its end, jumps, reads ahead); what one of them waits for is needed first, else what comes after where it last read.
 */
class Front {
    /** One connection of the player. */
    inner class Reader(at: Long) : AutoCloseable {
        @Volatile var at = at
            private set
        /** It has nothing to read: what's at [at] isn't there. */
        @Volatile var waits = false
            private set
        @Volatile internal var turn = order.incrementAndGet()

        fun moved(to: Long) { at = to; waits = false; turn = order.incrementAndGet(); last = to }
        fun waits() { if (!waits) { waits = true; turn = order.incrementAndGet() } }
        override fun close() { readers -= this }
    }

    private val order = AtomicLong()
    private val readers = CopyOnWriteArrayList<Reader>()
    @Volatile private var last = 0L

    fun reader(at: Long) = Reader(at).also { readers += it }

    /** What's needed next begins here, or after what's there from here on. */
    val at: Long get() = readers.filter { it.waits }.maxByOrNull { it.turn }?.at ?: readers.maxByOrNull { it.turn }?.at ?: last

    /** Somebody has nothing to read right now. */
    val waited: Boolean get() = readers.any { it.waits }

    /** So much of it may come in ahead of that (on mobile data only the next minutes). */
    @Volatile var most = Long.MAX_VALUE
    private var rests = false
    /** So much is there that it's left at that for now (until a good part of it is used up). */
    fun enough(ahead: Long): Boolean { rests = most != Long.MAX_VALUE && ahead >= (if (rests) most / 10 * 7 else most); return rests }
    /** The host doesn't want several connections. */
    @Volatile var alone = false
    /** Not much is there of what comes next: the speed limit for downloads is for others. */
    @Volatile var hurry = true

    /**
     * What connection [n] of a download does for somebody who watches: null when there's nothing for it at the moment. A torrent has one
     * (that gets all people who share it have to give, and more of them would only take from what's needed first), a link several, as
     * many hosts limit each one: in small pieces close to where you are, so that those are there soon, and bigger ones further on.
     */
    fun next(seg: Segments, n: Int, torrent: Boolean): Segments.Range? {
        if (order.get() == 0L) return null // (it hasn't said yet where it begins)
        val from = at; val ahead = seg.there(from)
        if (enough(ahead) || most != Long.MAX_VALUE && from + ahead >= seg.total) return null
        if (n > 0 && (torrent || alone || ahead < BEGUN)) return null
        return seg.nextFrom(from, if (torrent) (most - ahead).coerceAtLeast(LEAST) else minOf(ahead, most - ahead).div(4).coerceIn(LEAST, MOST))
    }

    companion object {
        /** The first connection has got going: the others join it. */
        const val BEGUN = 768L * 1024
        const val LEAST = 1L * 1024 * 1024
        const val MOST = 8L * 1024 * 1024
        /** With less than this ahead, it's in a hurry. */
        const val PLENTY = 64L * 1024 * 1024
    }
}

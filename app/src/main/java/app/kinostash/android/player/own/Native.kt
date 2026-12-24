package app.kinostash.android.player.own

import java.nio.ByteBuffer

/** The way into FFmpeg's decoders (decoders/ in the project). Each one belongs to whoever opened it, and to one thread at a time. */
internal object Native {
    /** Something wasn't right in what it was given; what comes next may be. */
    const val BAD = -1
    /** There wasn't room enough for what came out. */
    const val SMALL = -2

    /** They're in the app, and this kind of processor can run them. (Tests on a computer bring their own.) */
    val there: Boolean by lazy { runCatching { System.getProperty("kinostash.decoders")?.let { System.load(it) } ?: System.loadLibrary("decoders") }.isSuccess }

    private val known = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    /** There's a decoder for that [kind]. (On the TV only for sound.) */
    fun knows(kind: Int): Boolean = kind != 0 && there && known.getOrPut(kind) { has(kind) }

    /** 0: there's none for that [kind]. */
    fun begin(kind: Int, extra: ByteArray?, channels: Int = 0, rate: Int = 0, threads: Int = 1): Long = if (there) open(kind, extra, channels, rate, threads) else 0L

    private external fun has(kind: Int): Boolean
    private external fun open(kind: Int, extra: ByteArray?, channels: Int, rate: Int, threads: Int): Long
    external fun close(at: Long)
    external fun flush(at: Long)

    external fun sound(at: Long, data: ByteBuffer, size: Int, out: ByteBuffer): Int
    external fun channels(at: Long): Int
    external fun rate(at: Long): Int

    external fun send(at: Long, data: ByteBuffer?, size: Int, time: Long): Int
    external fun receive(at: Long, info: LongArray): Int
    external fun picture(at: Long, out: ByteBuffer): Int
    external fun hurry(at: Long, how: Int)
}

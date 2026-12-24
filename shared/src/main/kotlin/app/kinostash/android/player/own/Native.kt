package app.kinostash.android.player.own

import java.nio.ByteBuffer

/** The way into FFmpeg's decoders (decoders/ in the project). Each one belongs to whoever opened it, and to one thread at a time. */
internal object Native {
    // What something's packed in, as decoders.c numbers it.
    const val AC3 = 1; const val EAC3 = 2; const val DTS = 3; const val TRUEHD = 4; const val MP2 = 5; const val ALAC = 6
    const val H264 = 20; const val HEVC = 21; const val MPEG4 = 22; const val MPEG2 = 23; const val VC1 = 24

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

    /**
     * The key picture in [data], by itself and no wider than [most]: its points (as 0xFFRRGGBB), and in [size] how wide and how high it is.
     * Null when it can't be decoded. Only where [knows] says so.
     */
    external fun glance(kind: Int, extra: ByteArray?, data: ByteArray, most: Int, size: IntArray): IntArray?
}

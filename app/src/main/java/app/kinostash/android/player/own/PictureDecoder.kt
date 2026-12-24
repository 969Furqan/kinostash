package app.kinostash.android.player.own

import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.DecoderOutputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A decoded picture: brightness, then two of colour with a quarter of the points each, eight bits all. */
@UnstableApi
class Picture(owner: Owner<VideoDecoderOutputBuffer>) : VideoDecoderOutputBuffer(owner) {
    /** How many points there are; [width] is how wide it's to be shown. */
    var points = 0
    /** The matrix (1: BT.601, 2: BT.709, 3: BT.2020), and whether they use the whole range ([FULL]) or go beyond white ([PQ], [HLG]). */
    var colours = 0

    companion object {
        const val FULL = 16
        const val PQ = 32
        const val HLG = 64
    }
}

/**
 * Decodes on a thread of its own, some pictures ahead. FFmpeg works on several at once and hands them over later, in the order
 * they're shown: so what goes in and what comes out are two things here (Media3's own ready-made one has them go in step).
 */
@UnstableApi
class PictureDecoder(private val format: Format) : Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException> {
    private val at = begin(format)
    private val lock = Object()
    private val emptied = ArrayDeque<DecoderInputBuffer>()
    private val filled = ArrayDeque<DecoderInputBuffer>()
    /** Being filled right now. (After a jump it doesn't come back by itself.) */
    private var given: DecoderInputBuffer? = null
    private val free = ArrayDeque<Picture>()
    private val ready = ArrayDeque<VideoDecoderOutputBuffer>()
    private var error: DecoderException? = null
    /** Counts the jumps: what was begun before the last one is of no use any more. */
    private var round = 0
    private var released = false
    private var startUs = C.TIME_UNSET
    private var skipped = 0
    private val info = LongArray(7)
    private val thread: Thread

    init {
        if (at == 0L) throw DecoderException("No decoder for ${format.sampleMimeType}")
        repeat(INPUTS) { emptied += DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT) }
        repeat(if (format.width * format.height > 2_500_000) FEWER else PICTURES) { free += Picture(::back) }
        thread = Thread(::work, "OwnPicture").apply { start() }
    }

    override fun getName() = "ffmpeg"
    override fun setOutputStartTimeUs(outputStartTimeUs: Long) { synchronized(lock) { startUs = outputStartTimeUs } }

    override fun dequeueInputBuffer(): DecoderInputBuffer? = synchronized(lock) { error?.let { throw it }; emptied.removeFirstOrNull().also { given = it } }
    override fun queueInputBuffer(input: DecoderInputBuffer) = synchronized(lock) { error?.let { throw it }; given = null; filled += input; lock.notifyAll() }
    override fun dequeueOutputBuffer(): VideoDecoderOutputBuffer? = synchronized(lock) { error?.let { throw it }; ready.removeFirstOrNull() }

    /** A picture was shown (or wasn't needed). */
    private fun back(p: VideoDecoderOutputBuffer) = synchronized(lock) { p.clear(); (p as? Picture)?.let { free += it }; lock.notifyAll() }

    override fun flush() = synchronized(lock) {
        round++; skipped = 0
        given?.let { emptied += it.apply { clear() } }; given = null
        while (filled.isNotEmpty()) emptied += filled.removeFirst().apply { clear() }
        while (ready.isNotEmpty()) ready.removeFirst().release()
        lock.notifyAll()
    }

    override fun release() {
        synchronized(lock) { released = true; lock.notifyAll() }
        try { thread.join() } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    fun hurry(how: Int) { synchronized(lock) { hurry = how } }
    private var hurry = 0

    private fun work() {
        var now = 0; var pace = 0
        try {
            while (true) {
                val (input, turn, want) = synchronized(lock) {
                    while (!released && filled.isEmpty()) lock.wait()
                    if (released) return
                    Triple(filled.removeFirst(), round, hurry)
                }
                if (turn != now) { Native.flush(at); now = turn }
                if (want != pace) { Native.hurry(at, want); pace = want }
                val ok = if (input.isEndOfStream) { Native.send(at, null, 0, 0); hand(turn) && end(turn) } else {
                    val data = input.data!!
                    var r: Int
                    while (true) {
                        r = Native.send(at, data, data.limit(), input.timeUs)
                        if (r != 1) break
                        if (!hand(turn)) break
                    }
                    if (r < Native.SMALL) throw DecoderException("The picture can't be decoded")
                    if (r == Native.BAD) synchronized(lock) { skipped++ }
                    hand(turn)
                }
                synchronized(lock) { input.clear(); emptied += input }
                if (!ok && synchronized(lock) { released }) return
            }
        } catch (e: Throwable) {
            synchronized(lock) { error = e as? DecoderException ?: DecoderException("Unexpected decode error", e) }
        } finally { Native.close(at) }
    }

    /** Whatever is decoded by now, to those that want to show it. False: there's been a jump meanwhile, or it's over. */
    private fun hand(turn: Int): Boolean {
        while (true) {
            when (val r = Native.receive(at, info)) {
                0, 2 -> return true
                1 -> Unit
                Native.BAD -> { synchronized(lock) { skipped++ }; continue }
                else -> throw DecoderException("The picture can't be decoded ($r)")
            }
            val p = synchronized(lock) {
                while (free.isEmpty() && round == turn && !released) lock.wait()
                if (round != turn || released) return false
                free.removeFirst()
            }
            val (time, w, h, row, half) = info
            val size = row * h + 2 * half * ((h + 1) / 2)
            // (Before the place that was jumped to: only needed for those that come after.)
            val early = synchronized(lock) { startUs != C.TIME_UNSET && time < startUs }
            p.init(time, C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null)
            if ((p.data?.capacity() ?: 0) < size) p.data = ByteBuffer.allocateDirect(size.toInt()).order(ByteOrder.nativeOrder())
            p.data!!.clear()
            val got = if (early) Native.picture(at, NOWHERE) else Native.picture(at, p.data!!)
            p.points = w.toInt(); p.height = h.toInt(); p.width = (w * info[6] / 1_000_000).toInt().coerceAtLeast(1); p.yStride = row.toInt(); p.uvStride = half.toInt(); p.colours = info[5].toInt(); p.format = format
            synchronized(lock) {
                if (early || got < 0) { skipped++; p.clear(); free += p }
                else if (round != turn) { p.clear(); free += p; return false }
                else { p.skippedOutputBufferCount = skipped; skipped = 0; ready += p }
            }
        }
    }

    /** That was all. */
    private fun end(turn: Int): Boolean = synchronized(lock) {
        while (free.isEmpty() && round == turn && !released) lock.wait()
        if (round != turn || released) return false
        ready += free.removeFirst().apply { init(0, C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null); addFlag(C.BUFFER_FLAG_END_OF_STREAM) }
        true
    }

    companion object {
        private const val INPUTS = 8
        /** This many wait to be shown: when a few are hard, there's something in hand. */
        private const val PICTURES = 6
        /** (In 4K each takes 12 MB.) */
        private const val FEWER = 3
        private val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        private val NOWHERE: ByteBuffer = ByteBuffer.allocateDirect(1)

        fun kind(mime: String?): Int = when (mime) {
            MimeTypes.VIDEO_H264 -> Native.H264
            MimeTypes.VIDEO_H265 -> Native.HEVC
            MimeTypes.VIDEO_MP4V -> Native.MPEG4
            MimeTypes.VIDEO_MPEG2 -> Native.MPEG2
            MimeTypes.VIDEO_VC1 -> Native.VC1
            else -> 0
        }

        /** (Its threads are as important as the one that begins them: not as much as the player's, or nothing else gets a turn.) */
        private fun begin(f: Format): Long {
            val mine = Process.getThreadPriority(Process.myTid())
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            return try { Native.begin(kind(f.sampleMimeType), extra(f), threads = THREADS) } finally { Process.setThreadPriority(mine) }
        }

        private fun extra(f: Format): ByteArray? = f.initializationData.takeIf { it.isNotEmpty() }?.let { l -> l.fold(ByteArray(0)) { a, b -> a + b } }
    }
}

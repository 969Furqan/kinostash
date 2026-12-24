package app.kinostash.android.player.own

import android.app.ActivityManager
import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import app.kinostash.android.data.FilmIndex
import app.kinostash.android.player.Glances
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Single pictures of a film by the decoders that come with Android itself, the ones that run on the processor: the chip is left to
 * the film that's on. For the TV, whose app hasn't any for pictures. (Ten bits a colour only newer versions know.)
 */
class SystemGlance(private val context: Context) : Glances.Decoder {
    /** A decoder can ask for a dozen whole pictures' room, and that's a lot on a TV: only with twice as much to spare. */
    private fun room(v: FilmIndex.Video): Boolean {
        val m = ActivityManager.MemoryInfo(); context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(m) ?: return false
        val one = (if (v.wide > 0 && v.high > 0) v.wide.toLong() * v.high else 3840L * 2160) * 3 / 2
        return !m.lowMemory && m.availMem - m.threshold > one * 12 * 2
    }

    override fun knows(kind: Int): Boolean = name(kind).isNotEmpty()

    override fun picture(of: FilmIndex.Video, data: ByteArray, most: Int, size: IntArray): IntArray? {
        val mime = mime(of.kind) ?: return null
        if (!room(of)) return null
        var codec: MediaCodec? = null
        return try {
            val c = MediaCodec.createByCodecName(name(of.kind)).also { codec = it }
            val (head, length) = heads(of.kind, of.extra); val whole = head + starts(data, length)
            // (How big it really is it finds out by itself.)
            val f = MediaFormat.createVideoFormat(mime, of.wide.takeIf { it > 0 } ?: 1920, of.high.takeIf { it > 0 } ?: 1080)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, whole.size); f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            c.configure(f, null, null, 0); c.start()
            val i = c.dequeueInputBuffer(WAIT_US); if (i < 0) return null
            c.getInputBuffer(i)!!.let { it.clear(); if (it.remaining() < whole.size) return null; it.put(whole) }
            c.queueInputBuffer(i, 0, whole.size, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val info = MediaCodec.BufferInfo(); val until = System.nanoTime() + 3_000_000_000L
            while (System.nanoTime() < until) {
                val o = c.dequeueOutputBuffer(info, WAIT_US)
                if (o < 0) continue
                if (info.size > 0) c.getOutputImage(o)?.use { return small(Planes.of(it, c.outputFormat), most, size) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return null
                c.releaseOutputBuffer(o, false)
            }
            null
        } catch (e: Exception) { null } finally { runCatching { codec?.release() } }
    }

    /** A decoded picture as it lies in memory: brightness and the two colours, each with how far apart its rows and its points are. [wide]: more than eight bits. */
    internal class Planes(
        val b: List<ByteBuffer>, val row: List<Int>, val step: List<Int>, val left: Int, val top: Int, val width: Int, val height: Int,
        val wide: Boolean, val standard: Int, val full: Boolean, val transfer: Int,
    ) {
        companion object {
            fun of(p: Image, f: MediaFormat): Planes {
                fun int(k: String) = if (f.containsKey(k)) f.getInteger(k) else -1
                val r = p.cropRect
                return Planes(
                    p.planes.map { it.buffer }, p.planes.map { it.rowStride }, p.planes.map { it.pixelStride }, r.left, r.top, r.width(), r.height(),
                    p.format == P010, int(MediaFormat.KEY_COLOR_STANDARD), int(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL, int(MediaFormat.KEY_COLOR_TRANSFER),
                )
            }
        }

        /** The mean of a few points of a plane: at [x], [y] of the picture, and [dx], [dy] further. */
        fun at(n: Int, x: Int, y: Int, dx: Int, dy: Int): Float {
            val by = if (n == 0) 1 else 2; val buffer = b[n]; var sum = 0; var got = 0
            for (j in 0..1) for (i in 0..1) {
                // (Of ten bits the upper eight are enough for a small one.)
                val o = ((top + y + j * dy) / by).coerceAtMost((top + height - 1) / by) * row[n] + ((left + x + i * dx) / by).coerceAtMost((left + width - 1) / by) * step[n] + if (wide) 1 else 0
                if (o < buffer.limit()) { sum += buffer.get(o).toInt() and 0xFF; got++ }
            }
            return if (got == 0) 0f else sum.toFloat() / got
        }
    }

    /** From what a bright screen would show to what every screen can (as decoders.c and Screen.kt do it), from tables. */
    private class Calm(pq: Boolean) {
        private val hlg = !pq
        private val light = FloatArray(1024) { i ->
            val e = i / 1023f
            if (pq) { val p = e.pow(1 / 78.84375f); ((p - 0.8359375f).coerceAtLeast(0f) / (18.8515625f - 18.6875f * p)).pow(1 / 0.1593017578125f) * 10000 / 203 }
            else if (e <= 0.5f) e * e / 3 else (exp((e - 0.55991073f) / 0.17883277f) + 0.28466892f) / 12
        }
        /** (By the root of how bright it is: there are more steps in the dark that way.) */
        private val back = IntArray(1025) { (255 * (it / 1024f).pow(2 / 2.2f) + 0.5f).toInt() }
        private fun back(v: Float) = back[(sqrt(v.coerceIn(0f, 1f)) * 1024).toInt()]

        fun of(red: Float, green: Float, blue: Float): Int {
            fun light(v: Float) = light[(v / 255 * 1023 + 0.5f).toInt().coerceIn(0, 1023)]
            var r = light(red); var g = light(green); var b = light(blue)
            if (hlg) { val k = (0.2627f * r + 0.678f * g + 0.0593f * b).coerceAtLeast(0.0001f).pow(0.2f) * 1000 / 203; r *= k; g *= k; b *= k }
            val top = maxOf(r, g, b, 0.0001f); val k = (1 + top / 25) / (1 + top) * 1.6f
            r *= k; g *= k; b *= k
            return -0x1000000 or (back(1.6605f * r - 0.5876f * g - 0.0728f * b) shl 16) or (back(-0.1246f * r + 1.1329f * g - 0.0083f * b) shl 8) or back(-0.0182f * r - 0.1006f * g + 1.1187f * b)
        }
    }

    companion object {
        private val names = ConcurrentHashMap<Int, String>()
        private const val WAIT_US = 50_000L
        private const val P010 = 54 // ImageFormat.YCBCR_P010, from Android 12 on
        private val START = byteArrayOf(0, 0, 0, 1)

        private fun mime(kind: Int): String? = when (kind) { Native.H264 -> MediaFormat.MIMETYPE_VIDEO_AVC; Native.HEVC -> MediaFormat.MIMETYPE_VIDEO_HEVC; else -> null }

        /** What Android's own for [kind] is called, or "". */
        private fun name(kind: Int): String = names.getOrPut(kind) {
            val mime = mime(kind) ?: return@getOrPut ""
            fun soft(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isSoftwareOnly else i.name.startsWith("OMX.google.") || i.name.startsWith("c2.android.")
            runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { !it.isEncoder && soft(it) && it.supportedTypes.any { t -> t.equals(mime, true) } }?.name }.getOrNull().orEmpty()
        }

        /** What a file says about the whole track, as decoders here want it: each part with a start code. And how long the lengths in the pictures are (0: they have start codes themselves). */
        internal fun heads(kind: Int, extra: ByteArray?): Pair<ByteArray, Int> {
            if (extra == null || extra.size < 7 || extra[0].toInt() != 1) return (extra ?: ByteArray(0)) to 0
            val out = ByteArrayOutputStream(); val b = ByteBuffer.wrap(extra)
            fun part() { val n = b.short.toInt() and 0xFFFF; val p = ByteArray(n); b.get(p); out.write(START); out.write(p) }
            return try {
                if (kind == Native.H264) {
                    b.position(5); repeat(b.get().toInt() and 0x1F) { part() }; repeat(b.get().toInt() and 0xFF) { part() }
                    out.toByteArray() to (extra[4].toInt() and 3) + 1
                } else {
                    b.position(22); repeat(b.get().toInt() and 0xFF) { b.get(); repeat(b.short.toInt() and 0xFFFF) { part() } }
                    out.toByteArray() to (extra[21].toInt() and 3) + 1
                }
            } catch (e: RuntimeException) { out.toByteArray() to 4 } // (shorter than it says)
        }

        /** [data] with start codes where it has lengths. */
        internal fun starts(data: ByteArray, length: Int): ByteArray {
            if (length == 0) return data
            val out = ByteArrayOutputStream(data.size + 64); var i = 0
            while (i + length <= data.size) {
                var n = 0; repeat(length) { n = (n shl 8) or (data[i++].toInt() and 0xFF) }
                if (n < 0 || n > data.size - i) break
                out.write(START); out.write(data, i, n); i += n
            }
            return out.toByteArray()
        }

        /** The same picture, small. */
        internal fun small(p: Planes, most: Int, size: IntArray): IntArray {
            val w = minOf(most, p.width); val h = (w * p.height / p.width).coerceAtLeast(2)
            val (kr, kb) = when {
                p.standard == MediaFormat.COLOR_STANDARD_BT2020 -> 0.2627f to 0.0593f
                p.standard == MediaFormat.COLOR_STANDARD_BT601_NTSC || p.standard == MediaFormat.COLOR_STANDARD_BT601_PAL || p.standard <= 0 && p.height < 700 -> 0.299f to 0.114f
                else -> 0.2126f to 0.0722f
            }
            val kg = 1 - kr - kb; val black = if (p.full) 0f else 16f; val l = if (p.full) 1f else 255f / 219; val s = if (p.full) 1f else 255f / 224
            val calm = when (p.transfer) { MediaFormat.COLOR_TRANSFER_ST2084 -> Calm(pq = true); MediaFormat.COLOR_TRANSFER_HLG -> Calm(pq = false); else -> null }
            val dx = p.width / w / 2; val dy = p.height / h / 2; val out = IntArray(w * h)
            fun byte(c: Float) = (c + 0.5f).toInt().coerceIn(0, 255)
            for (j in 0 until h) for (i in 0 until w) {
                val x = i * p.width / w; val y = j * p.height / h
                val a = (p.at(0, x, y, dx, dy) - black) * l; val cb = (p.at(1, x, y, dx, dy) - 128) * s; val cr = (p.at(2, x, y, dx, dy) - 128) * s
                val r = a + 2 * (1 - kr) * cr; val g = a - 2 * (1 - kb) * kb / kg * cb - 2 * (1 - kr) * kr / kg * cr; val b = a + 2 * (1 - kb) * cb
                out[j * w + i] = calm?.of(r, g, b) ?: (-0x1000000 or (byte(r) shl 16) or (byte(g) shl 8) or byte(b))
            }
            size[0] = w; size[1] = h
            return out
        }
    }
}

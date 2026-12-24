package app.kinostash.android.player.own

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

/**
 * Single pictures of a film by the decoders that come with Android itself, the ones that run on the processor: the chip is left to
 * the film that's on. For the TV, whose app hasn't any for pictures. (Ten bits a colour only newer versions know.)
 */
class SystemGlance(private val context: Context) : Glances.Decoder {
    /** A decoder can ask for a dozen whole pictures' room, and that's a lot on a TV: only with twice as much to spare. */
    private fun room(v: FilmIndex.Video): Boolean {
        val m = android.app.ActivityManager.MemoryInfo(); context.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(m) ?: return false
        val one = (if (v.wide > 0 && v.high > 0) v.wide.toLong() * v.high else 3840L * 2160) * 3 / 2
        return !m.lowMemory && m.availMem - m.threshold > one * 12 * 2
    }

    private fun mime(kind: Int): String? = when (kind) { Native.H264 -> MediaFormat.MIMETYPE_VIDEO_AVC; Native.HEVC -> MediaFormat.MIMETYPE_VIDEO_HEVC; else -> null }

    /** The one for [kind], or "". */
    private fun name(kind: Int): String = names.getOrPut(kind) {
        val mime = mime(kind) ?: return@getOrPut ""
        fun soft(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isSoftwareOnly else i.name.startsWith("OMX.google.") || i.name.startsWith("c2.android.")
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { !it.isEncoder && soft(it) && it.supportedTypes.any { t -> t.equals(mime, true) } }?.name }.getOrNull().orEmpty()
    }

    override fun knows(kind: Int): Boolean = name(kind).isNotEmpty()

    override fun picture(of: FilmIndex.Video, data: ByteArray, most: Int, size: IntArray): IntArray? {
        val kind = of.kind
        if (!room(of)) return null
        var codec: MediaCodec? = null
        return try {
            val c = MediaCodec.createByCodecName(name(kind)).also { codec = it }
            val (head, length) = heads(kind, of.extra)
            // (How big it really is it finds out by itself.)
            val f = MediaFormat.createVideoFormat(mime(kind)!!, of.wide.takeIf { it > 0 } ?: 1920, of.high.takeIf { it > 0 } ?: 1080).apply { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, head.size + data.size + 1024); setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) }
            c.configure(f, null, null, 0); c.start()
            val i = c.dequeueInputBuffer(WAIT_US); if (i < 0) return null
            val whole = head + starts(data, length)
            c.getInputBuffer(i)!!.let { it.clear(); if (it.remaining() < whole.size) return null; it.put(whole) }
            c.queueInputBuffer(i, 0, whole.size, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val info = MediaCodec.BufferInfo(); val until = System.nanoTime() + 3_000_000_000L
            while (System.nanoTime() < until) {
                val o = c.dequeueOutputBuffer(info, WAIT_US)
                if (o < 0) continue
                c.getOutputImage(o)?.use { if (info.size > 0 || it.planes[0].buffer.remaining() > 0) return small(it, c.outputFormat, most, size) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return null
                c.releaseOutputBuffer(o, false)
            }
            null
        } catch (e: Exception) { null } finally { runCatching { codec?.release() } }
    }

    private fun small(p: Image, f: MediaFormat, most: Int, size: IntArray): IntArray {
        val r = p.cropRect; val w = minOf(most, r.width()); val h = (w * r.height() / r.width()).coerceAtLeast(2)
        fun int(k: String) = if (f.containsKey(k)) f.getInteger(k) else -1
        val standard = int(MediaFormat.KEY_COLOR_STANDARD); val full = int(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        val (kr, kb) = when { standard == MediaFormat.COLOR_STANDARD_BT2020 -> 0.2627f to 0.0593f; standard == MediaFormat.COLOR_STANDARD_BT601_NTSC || standard == MediaFormat.COLOR_STANDARD_BT601_PAL || (standard < 0 && r.height() < 700) -> 0.299f to 0.114f; else -> 0.2126f to 0.0722f }
        val kg = 1 - kr - kb; val black = if (full) 0f else 16f; val l = if (full) 1f else 255f / 219; val s = if (full) 1f else 255f / 224
        /** The mean of a few points of a plane, around where it's asked for. */
        class Plane(n: Int, val by: Int) {
            val b: ByteBuffer = p.planes[n].buffer; val row = p.planes[n].rowStride; val step = p.planes[n].pixelStride
            // (More than eight bits: the upper ones are enough.)
            val wide = p.format == 54
            fun at(x: Int, y: Int, dx: Int, dy: Int): Float {
                var sum = 0; var n = 0
                for (j in 0..1) for (i in 0..1) {
                    val o = ((y + j * dy) / by).coerceAtMost((r.bottom - 1) / by) * row + ((x + i * dx) / by).coerceAtMost((r.right - 1) / by) * step + if (wide) 1 else 0
                    if (o < b.limit()) { sum += b.get(o).toInt() and 0xFF; n++ }
                }
                return if (n == 0) 0f else sum.toFloat() / n
            }
        }
        val y = Plane(0, 1); val u = Plane(1, 2); val v = Plane(2, 2)
        val dx = r.width() / w / 2; val dy = r.height() / h / 2; val out = IntArray(w * h)
        fun byte(c: Float) = c.toInt().coerceIn(0, 255)
        for (j in 0 until h) { val sy = r.top + j * r.height() / h
            for (i in 0 until w) { val sx = r.left + i * r.width() / w
                val a = (y.at(sx, sy, dx, dy) - black) * l; val cb = (u.at(sx, sy, dx, dy) - 128) * s; val cr = (v.at(sx, sy, dx, dy) - 128) * s
                out[j * w + i] = -0x1000000 or (byte(a + 2 * (1 - kr) * cr) shl 16) or (byte(a - 2 * (1 - kb) * kb / kg * cb - 2 * (1 - kr) * kr / kg * cr) shl 8) or byte(a + 2 * (1 - kb) * cb)
            }
        }
        size[0] = w; size[1] = h
        return out
    }

    companion object {
        private val names = java.util.concurrent.ConcurrentHashMap<Int, String>()
        private const val WAIT_US = 50_000L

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
        private val START = byteArrayOf(0, 0, 0, 1)
    }
}

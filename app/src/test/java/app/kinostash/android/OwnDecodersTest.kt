package app.kinostash.android

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.DeviceFormats
import app.kinostash.android.data.Look
import app.kinostash.android.player.own.Native
import app.kinostash.android.player.own.OwnPicture
import app.kinostash.android.player.own.Picture
import app.kinostash.android.player.own.PictureDecoder
import app.kinostash.android.player.own.SoundDecoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * What the app decodes itself, with films made on the spot: the pictures and the sound are what FFmpeg's own program makes of them.
 * (Where KS_DECODERS says where the library is, built for this computer: HOST=1 decoders/build.sh <folder>.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwnDecodersTest {
    private val lib = System.getenv("KS_DECODERS")
    private val dir = File(System.getProperty("java.io.tmpdir"), "ks-own").apply { mkdirs() }

    @Before fun setUp() { assumeTrue(lib != null); System.setProperty("kinostash.decoders", lib!!) }
    @After fun tearDown() { DeviceFormats.decoders = null; DeviceFormats.own = null; DeviceFormats.forget() }

    private fun ffmpeg(vararg a: String): ByteArray {
        val p = ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y") + a).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        return p.inputStream.readBytes().also { check(p.waitFor() == 0) }
    }
    private fun film(name: String, vararg how: String): File = File(dir, name).also { f ->
        if (!f.exists()) ffmpeg("-f", "lavfi", "-i", "testsrc2=size=322x182:rate=24", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "4", *how, f.path)
    }

    private class Track(val format: Format, val samples: List<Pair<Long, ByteArray>>)
    /** The film's samples as the player gets them. */
    private fun track(f: File, type: Int): Track {
        val x = MediaExtractorCompat(ApplicationProvider.getApplicationContext()).apply { setDataSource(f.path) }
        val n = (0 until x.trackCount).first { MimeTypes.getTrackType(x.getTrackFormat(it).getString("mime")) == type }
        val m = x.getTrackFormat(n); x.selectTrack(n)
        val csd = (0..2).mapNotNull { m.getByteBuffer("csd-$it") }.map { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } }
        fun int(k: String) = if (m.containsKey(k)) m.getInteger(k) else Format.NO_VALUE
        val format = Format.Builder().setSampleMimeType(m.getString("mime")).setInitializationData(csd).setWidth(int("width")).setHeight(int("height")).setChannelCount(int("channel-count")).setSampleRate(int("sample-rate")).build()
        val out = ArrayList<Pair<Long, ByteArray>>(); val b = ByteBuffer.allocate(4 shl 20)
        while (true) { b.clear(); val s = x.readSampleData(b, 0); if (s < 0) break; out += x.sampleTime to b.array().copyOf(s); x.advance() }
        x.release()
        return Track(format, out)
    }

    /** Everything [t] shows from sample [from] on, each as [each] sees it; those before [startUs] aren't wanted. */
    private fun PictureDecoder.run(t: Track, from: Int = 0, startUs: Long? = null, end: Boolean = true, slowMs: Long = 0, each: (Picture) -> Unit): Int {
        startUs?.let(::setOutputStartTimeUs)
        var i = from; var shown = 0; var skipped = 0; val until = System.currentTimeMillis() + 30_000
        while (true) {
            assertTrue("never ends ($shown shown)", System.currentTimeMillis() < until)
            var idle = true
            if (i <= t.samples.size) dequeueInputBuffer()?.let { b ->
                idle = false
                if (i < t.samples.size) { val (time, data) = t.samples[i]; b.ensureSpaceForWrite(data.size); b.data!!.put(data); b.flip(); b.timeUs = time; if (i == from) b.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE) }
                else if (end) b.addFlag(C.BUFFER_FLAG_END_OF_STREAM) else return shown
                queueInputBuffer(b); i++
            }
            dequeueOutputBuffer()?.let { p: VideoDecoderOutputBuffer ->
                idle = false; skipped += p.skippedOutputBufferCount
                if (p.isEndOfStream) { p.release(); return shown }
                each(p as Picture); shown++; if (slowMs > 0) Thread.sleep(slowMs); p.release()
            }
            if (idle) Thread.sleep(1)
        }
    }

    /** How far, on average, the points of [p] are from those in [right] (ten bits, or eight). */
    private fun far(p: Picture, right: ByteArray, at: Int, wide: Boolean): Double {
        val w = p.points; val h = p.height; val cw = (w + 1) / 2; val ch = (h + 1) / 2; val bytes = if (wide) 2 else 1
        var sum = 0.0; var n = 0; var from = at
        for ((start, stride, pw, ph) in listOf(listOf(0, p.yStride, w, h), listOf(p.yStride * h, p.uvStride, cw, ch), listOf(p.yStride * h + p.uvStride * ch, p.uvStride, cw, ch))) {
            for (y in 0 until ph) for (x in 0 until pw) {
                val o = from + (y * pw + x) * bytes
                val r = if (wide) ((right[o].toInt() and 255) or (right[o + 1].toInt() and 255 shl 8)) / 4.0 else (right[o].toInt() and 255).toDouble()
                sum += abs(r - (p.data!!.get(start + y * stride + x).toInt() and 255)); n++
            }
            from += pw * ph * bytes
        }
        return sum / n
    }

    @Test fun theSamePictures() {
        for ((name, how, wide) in listOf(
            Triple("hevc10.mkv", arrayOf("-c:v", "libx265", "-x265-params", "log-level=error:keyint=48", "-pix_fmt", "yuv420p10le", "-an"), true),
            Triple("hevc8.mkv", arrayOf("-c:v", "libx265", "-x265-params", "log-level=error", "-pix_fmt", "yuv420p", "-an"), false),
            Triple("hi10.mkv", arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p10le", "-bf", "3", "-an"), true),
            Triple("hevc10.mp4", arrayOf("-c:v", "libx265", "-x265-params", "log-level=error", "-pix_fmt", "yuv420p10le", "-tag:v", "hvc1", "-an"), true),
            Triple("mpeg4.mkv", arrayOf("-c:v", "mpeg4", "-q:v", "3", "-bf", "2", "-an"), false),
            Triple("mpeg2.mkv", arrayOf("-c:v", "mpeg2video", "-q:v", "3", "-an"), false),
        )) {
            val f = film(name, *how); val t = track(f, C.TRACK_TYPE_VIDEO)
            val right = ffmpeg("-i", f.path, "-f", "rawvideo", "-pix_fmt", if (wide) "yuv420p10le" else "yuv420p", "-")
            val size = (322 * 182 + 2 * 161 * 91) * (if (wide) 2 else 1)
            assertEquals(name, 96, right.size / size)
            val times = ArrayList<Long>(); var worst = 0.0
            val d = PictureDecoder(t.format)
            val n = d.run(t) { p -> worst = maxOf(worst, far(p, right, times.size * size, wide)); times += p.timeUs; assertEquals(322, p.width); assertEquals(182, p.height) }
            d.release()
            assertEquals("$name: every one of them", 96, n); assertEquals("$name: in order", times.sorted(), times)
            // (What's cut off from ten bits is spread: half a step on average.)
            assertTrue("$name: $worst off", worst < if (wide) 0.55 else 0.01)
            println("RESULT $name $worst")
        }
    }

    @Test fun jumpsAndTheEnd() {
        val f = film("hevc10.mkv", "-c:v", "libx265", "-x265-params", "log-level=error:keyint=48", "-pix_fmt", "yuv420p10le", "-an"); val t = track(f, C.TRACK_TYPE_VIDEO)
        val d = PictureDecoder(t.format)
        // (The second key picture, two seconds in. Those between it and the first that use both go with the jump.)
        val key = t.samples.indices.first { it > 10 && t.samples[it].second[4].toInt() shr 1 and 63 in 16..21 }
        // Left in the middle, again and again; what comes after is from there, and nothing from before.
        for (n in 0 until 12) {
            val shown = d.run(t, from = if (n % 2 == 0) 0 else key, end = false, slowMs = n % 3L) { p -> assertTrue("from before: ${p.timeUs}", n % 2 == 0 || p.timeUs >= 1_900_000) }
            assertTrue("$shown shown", shown > 20)
            d.flush()
        }
        val times = ArrayList<Long>()
        d.run(t, from = key, startUs = 3_000_000) { times += it.timeUs }
        assertEquals("only from the place that was jumped to, to the last", 24, times.size); assertTrue(times.first() >= 3_000_000)
        d.flush()
        assertEquals("and once more from the start", 96, d.run(t, startUs = 0) { })
        d.release()
        // Closed while it's at it.
        repeat(6) { n -> PictureDecoder(t.format).apply { runCatching { repeat(4) { dequeueInputBuffer()!!.let { b -> val (time, data) = t.samples[it]; b.ensureSpaceForWrite(data.size); b.data!!.put(data); b.flip(); b.timeUs = time; queueInputBuffer(b) } } }; Thread.sleep(n * 5L); release() } }
    }

    @Test fun damagedFilmsGoOn() {
        val f = film("hevc10.mkv", "-c:v", "libx265", "-x265-params", "log-level=error:keyint=48", "-pix_fmt", "yuv420p10le", "-an"); val t = track(f, C.TRACK_TYPE_VIDEO)
        val r = java.util.Random(5)
        for (round in 0 until 12) {
            val bad = Track(t.format, t.samples.mapIndexed { i, (time, data) ->
                time to when {
                    i == 0 || r.nextInt(4) > 0 -> data
                    round % 3 == 0 -> data.copyOf(1 + r.nextInt(data.size))
                    else -> data.copyOf().also { d -> repeat(1 + r.nextInt(12)) { d[r.nextInt(d.size)] = r.nextInt().toByte() } }
                }
            })
            val d = PictureDecoder(bad.format)
            val n = d.run(bad) { }
            assertTrue("$n shown", n > 10) // (a damaged key picture takes those with it that build on it)
            d.release()
        }
        // Nothing but noise.
        val noise = Track(t.format, t.samples.map { (time, d) -> time to ByteArray(d.size).also(r::nextBytes) })
        PictureDecoder(t.format).apply { run(noise) { }; release() }
    }

    /** How loud [hz] is in [s], one channel of [channels]. */
    private fun tone(s: ShortArray, channels: Int, channel: Int, rate: Int, hz: Double): Double {
        val n = s.size / channels; val k = 2 * cos(2 * Math.PI * hz / rate); var a = 0.0; var b = 0.0
        for (i in 0 until n) { val c = s[i * channels + channel] / 32768.0 + k * a - b; b = a; a = c }
        return 2 * sqrt((a * a + b * b - k * a * b).coerceAtLeast(0.0)) / n
    }

    @Test fun theSameSound() {
        val six = arrayOf("-filter_complex", "[1:a]pan=5.1(side)|FL=c0|FR=0.5*c0|FC=0.25*c0|LFE=0*c0|SL=0*c0|SR=0.1*c0[a]", "-map", "[a]")
        for ((name, how, channels) in listOf(
            Triple("eac3.mkv", arrayOf(*six, "-c:a", "eac3", "-b:a", "448k", "-vn"), 6), Triple("ac3.mkv", arrayOf(*six, "-c:a", "ac3", "-b:a", "448k", "-vn"), 6),
            Triple("dts.mkv", arrayOf(*six, "-c:a", "dca", "-strict", "-2", "-vn"), 6), Triple("truehd.mkv", arrayOf(*six, "-c:a", "truehd", "-strict", "-2", "-vn"), 6),
            Triple("stereo.mkv", arrayOf("-ac", "2", "-c:a", "eac3", "-b:a", "128k", "-vn"), 2), Triple("mp2.mkv", arrayOf("-ac", "2", "-c:a", "mp2", "-vn"), 2), Triple("alac.m4a", arrayOf("-ac", "2", "-c:a", "alac", "-vn"), 2),
        )) {
            val f = film(name, *how); val t = track(f, C.TRACK_TYPE_AUDIO)
            val d = SoundDecoder(t.format); val out = java.io.ByteArrayOutputStream(); var i = 0; var done = false
            val until = System.currentTimeMillis() + 20_000
            while (!done) {
                assertTrue("$name never ends", System.currentTimeMillis() < until)
                if (i <= t.samples.size) d.dequeueInputBuffer()?.let { b ->
                    if (i < t.samples.size) { val (time, data) = t.samples[i]; b.ensureSpaceForWrite(data.size); b.data!!.put(data); b.flip(); b.timeUs = time } else b.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                    d.queueInputBuffer(b); i++
                }
                val o = d.dequeueOutputBuffer()
                if (o == null) Thread.sleep(1) else { if (o.isEndOfStream) done = true else { val b = ByteArray(o.data!!.remaining()); o.data!!.get(b); out.write(b) }; o.release() }
            }
            assertEquals("$name: channels", channels, d.channels); assertEquals(48_000, d.rate); d.release()
            val s = ShortArray(out.size() / 2).also { ByteBuffer.wrap(out.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            assertEquals("$name: as long as the film", 4.0, s.size / channels / 48_000.0, 0.1)
            val loud = (0 until channels).map { tone(s, channels, it, 48_000, 440.0) }
            println("RESULT $name ${loud.joinToString { "%.3f".format(it) }}")
            assertTrue("$name: $loud", loud[0] > 0.08)
            // Left, right, middle, bass, and the two behind: each where it belongs.
            if (channels == 6) { assertEquals(name, 0.5, loud[1] / loud[0], 0.05); assertEquals(name, 0.25, loud[2] / loud[0], 0.05); assertEquals(name, 0.0, loud[4] / loud[0], 0.05); assertEquals(name, 0.1, loud[5] / loud[0], 0.05) }
        }
    }

    @Test fun whatItsGoodFor() {
        fun look(c: Look.Codec, deep: Boolean?, q: String) = Look(c, deep, app.kinostash.android.data.VideoQuality.of(q))
        assertTrue(OwnPicture.can(look(Look.Codec.HEVC, true, "1080p"))); assertTrue(OwnPicture.can(look(Look.Codec.AVC, true, "720p")))
        assertFalse("too much", OwnPicture.can(look(Look.Codec.HEVC, true, "2160p"))); assertFalse("it has none for that", OwnPicture.can(look(Look.Codec.AV1, null, "1080p")))
        assertEquals(0, SoundDecoder.kind(MimeTypes.AUDIO_AAC)); assertEquals(0, PictureDecoder.kind(MimeTypes.VIDEO_AV1)); assertNull(runCatching { PictureDecoder(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1).build()) }.getOrNull())
    }

    /** What goes to Android's own decoders for the small pictures on the TV: the same picture with start codes instead of lengths. (Here ours reads it; it can both.) */
    @Test fun asAndroidsDecodersWantIt() = kotlinx.coroutines.runBlocking {
        assertTrue(Native.there)
        for ((name, how) in mapOf("a.mkv" to arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p"), "a.mp4" to arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p"), "h.mkv" to arrayOf("-c:v", "libx265", "-x265-params", "log-level=error", "-pix_fmt", "yuv420p10le"), "h.mp4" to arrayOf("-c:v", "libx265", "-x265-params", "log-level=error", "-tag:v", "hvc1", "-pix_fmt", "yuv420p"))) {
            val f = File.createTempFile("glance", name); ffmpeg("-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24", "-t", "3", *how, "-g", "24", f.path)
            val r = app.kinostash.android.player.Glances.Source.file(f).reader; val v = app.kinostash.android.data.FilmIndex.of(f.length(), r)!!.video!!
            val data = v.picture(1, r)!!; val size = IntArray(2)
            val right = Native.glance(v.kind, v.extra, data, 320, size)!!
            val (head, length) = app.kinostash.android.player.own.SystemGlance.heads(v.kind, v.extra); assertEquals(name, 4, length)
            val whole = head + app.kinostash.android.player.own.SystemGlance.starts(data, length)
            org.junit.Assert.assertArrayEquals(name, right, Native.glance(v.kind, null, whole, 320, size)); assertEquals(320, v.wide); assertEquals(180, v.high)
            f.delete()
        }
        // Odd ones: nothing, and no crash.
        val r = java.util.Random(3)
        repeat(300) { val b = ByteArray(r.nextInt(60)).also(r::nextBytes); if (b.isNotEmpty()) b[0] = 1; for (k in listOf(Native.H264, Native.HEVC)) app.kinostash.android.player.own.SystemGlance.heads(k, b); app.kinostash.android.player.own.SystemGlance.starts(b, 1 + r.nextInt(4)) }
    }

    /** The TV makes the small ones itself out of what Android's decoder gives: they look like ours, also from a film for bright screens. */
    @Test fun theTvsSmallOnesLookTheSame() = kotlinx.coroutines.runBlocking {
        assertTrue(Native.there)
        for ((name, how) in mapOf(
            "sdr" to listOf("-pix_fmt", "yuv420p", "-c:v", "libx264", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709"),
            "pq" to listOf("-pix_fmt", "yuv420p10le", "-c:v", "libx265", "-x265-params", "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc"),
            "hlg" to listOf("-pix_fmt", "yuv420p10le", "-c:v", "libx265", "-x265-params", "log-level=error:colorprim=bt2020:transfer=arib-std-b67:colormatrix=bt2020nc"),
        )) {
            val f = File.createTempFile("small", ".mkv"); ffmpeg("-f", "lavfi", "-i", "gradients=s=1280x720:c0=red:c1=blue:c2=yellow:c3=white:x0=0:y0=0:x1=1280:y1=720:n=4:d=1:r=2", "-t", "1", *how.toTypedArray(), f.path)
            val r = app.kinostash.android.player.Glances.Source.file(f).reader; val v = app.kinostash.android.data.FilmIndex.of(f.length(), r)!!.video!!
            val size = IntArray(2); val ours = Native.glance(v.kind, v.extra, v.picture(0, r)!!, 320, size)!!
            // As Android's decoder gives it: brightness, and both colours point by point (of ten bits, in the upper part of sixteen).
            val deep = name != "sdr"; val one = if (deep) 2 else 1
            val raw = java.nio.ByteBuffer.wrap(ffmpeg("-i", f.path, "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", if (deep) "p010le" else "nv12", "-"))
            fun from(at: Int): java.nio.ByteBuffer { raw.position(at); return raw.slice() }
            val row = 1280 * one; val p = app.kinostash.android.player.own.SystemGlance.Planes(
                listOf(from(0), from(row * 720), from(row * 720 + one)), listOf(row, row, row), listOf(one, 2 * one, 2 * one), 0, 0, 1280, 720, deep,
                if (deep) android.media.MediaFormat.COLOR_STANDARD_BT2020 else android.media.MediaFormat.COLOR_STANDARD_BT709, false,
                when (name) { "pq" -> android.media.MediaFormat.COLOR_TRANSFER_ST2084; "hlg" -> android.media.MediaFormat.COLOR_TRANSFER_HLG; else -> android.media.MediaFormat.COLOR_TRANSFER_SDR_VIDEO },
            )
            val t = System.nanoTime(); val theirs = app.kinostash.android.player.own.SystemGlance.small(p, 320, size); val took = (System.nanoTime() - t) / 1_000_000
            assertEquals(320 to 180, size[0] to size[1])
            val off = ours.indices.sumOf { i -> (0..2).sumOf { c -> kotlin.math.abs((ours[i] shr (8 * c) and 255) - (theirs[i] shr (8 * c) and 255)) } }.toDouble() / ours.size / 3
            println("RESULT small $name: $off off, $took ms"); assertTrue("$name: $off", off < 3); f.delete()
        }
    }
}

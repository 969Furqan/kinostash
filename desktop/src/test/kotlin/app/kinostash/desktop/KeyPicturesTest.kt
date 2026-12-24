package app.kinostash.desktop

import app.kinostash.android.data.FilmIndex
import app.kinostash.android.player.own.Native
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** One picture taken out of a film: it's the one FFmpeg's own program finds at that moment. (Where KS_DECODERS says where our decoders are, built for this computer.) */
class KeyPicturesTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "ks-pictures").apply { mkdirs() }
    private val lib = System.getenv("KS_DECODERS")
    private var asked = 0L
    private var times = 0

    @Before fun setUp() { assumeTrue(lib != null); System.setProperty("kinostash.decoders", lib!!); assertTrue(Native.there) }

    private fun reader(f: File) = FilmIndex.Reader { from, count ->
        times++; asked += count
        RandomAccessFile(f, "r").use { r -> r.seek(from); ByteArray(minOf(count.toLong(), f.length() - from).toInt()).also(r::readFully) }
    }
    private fun run(vararg cmd: String): ByteArray = ProcessBuilder(*cmd).directory(dir).redirectError(ProcessBuilder.Redirect.INHERIT).start().let { p -> p.inputStream.readBytes().also { assertEquals(cmd.joinToString(" "), 0, p.waitFor()) } }

    private fun film(name: String, vararg how: String, size: String = "640x360", secs: Int = 24): File {
        run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=$size:rate=24,hue=H=t/4", "-f", "lavfi", "-i", "sine", "-t", "$secs", "-c:a", "aac", *how, name)
        return File(dir, name)
    }

    /** How far the points of [ours] are from those FFmpeg has at [ms], on average. */
    private fun far(f: File, ms: Long, ours: IntArray, w: Int, h: Int, more: String = ""): Double {
        val right = run("ffmpeg", "-v", "error", "-ss", "${ms / 1000.0}", "-i", f.path, "-frames:v", "1", "-vf", "scale=$w:$h:flags=area:out_range=full$more,format=rgb24", "-f", "rawvideo", "-")
        assertEquals(w * h * 3, right.size)
        var sum = 0L
        for (i in ours.indices) for (c in 0..2) sum += abs((right[i * 3 + c].toInt() and 255) - (ours[i] shr (16 - 8 * c) and 255))
        return sum.toDouble() / right.size
    }

    private fun check(f: File, kind: Int, keys: Int, more: String = "", w: Int = 320, h: Int = 180, most: Double = 4.0) = runBlocking {
        asked = 0; times = 0
        val v = FilmIndex.of(f.length(), reader(f))?.video
        assertNotNull("${f.name}: its pictures can't be found", v)
        assertEquals(f.name, kind, v!!.kind); assertTrue("${f.name}: ${v.wide}x${v.high}", v.wide >= w && v.high >= h && (more.isNotEmpty() || v.wide * h == v.high * w || f.name == "dvd.mkv")); assertTrue("${f.name}: ${v.times.size} pictures", v.times.size in keys - 1..keys + 1)
        val size = IntArray(2); var worst = 0.0
        for (ms in listOf(0L, 5_100L, 13_000L, 23_900L)) {
            val i = v.at(ms)
            assertTrue("${f.name}: ${v.times[i]} for $ms", v.times[i] <= ms && (i == v.times.lastIndex || v.times[i + 1] > ms))
            val data = v.picture(i, reader(f)); assertNotNull("${f.name}: nothing at $ms", data)
            val p = Native.glance(v.kind, v.extra, data!!, 320, size); assertNotNull("${f.name}: can't be decoded at $ms", p)
            assertEquals("${f.name}: how big", w to h, size[0] to size[1])
            worst = maxOf(worst, far(f, v.times[i], p!!, w, h, more))
        }
        println("RESULT ${f.name}: $worst off, ${asked / 1024} KB in $times pieces, of ${f.length() / 1024} KB")
        assertTrue("${f.name}: $worst off", worst < most)
    }

    @Test fun fromFilmsOfEveryKind() {
        val x265 = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:keyint=48")
        check(film("h264.mkv", "-c:v", "libx264", "-preset", "veryfast", "-g", "48", "-pix_fmt", "yuv420p"), Native.H264, 12)
        check(film("hevc10.mkv", *x265, "-pix_fmt", "yuv420p10le"), Native.HEVC, 12)
        check(film("h264.mp4", "-c:v", "libx264", "-preset", "veryfast", "-g", "48", "-pix_fmt", "yuv420p", "-movflags", "+faststart"), Native.H264, 12)
        check(film("hevc10.mp4", *x265, "-pix_fmt", "yuv420p10le", "-tag:v", "hvc1"), Native.HEVC, 12)
        check(film("mpeg2.mkv", "-c:v", "mpeg2video", "-q:v", "3", "-g", "48", "-bf", "2"), Native.MPEG2, 12)
        check(film("mpeg4.mkv", "-c:v", "mpeg4", "-q:v", "3", "-g", "48"), Native.MPEG4, 12)
    }

    @Test fun bigSmallAndNotSquare() {
        // As films are: full HD with sound in between, its colours said.
        val hd = arrayOf("-vf", "scale=out_color_matrix=bt709:out_range=tv,format=yuv420p", "-c:v", "libx264", "-preset", "ultrafast", "-g", "120", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709")
        check(film("hd.mkv", *hd, size = "1920x1080"), Native.H264, 5, ":in_color_matrix=bt709")
        // (A film from a DVD is 720 wide, and shown wider.)
        check(film("dvd.mkv", "-vf", "setsar=64/45", "-c:v", "mpeg2video", "-q:v", "3", "-g", "24", size = "720x576"), Native.MPEG2, 24)
        // Upright, and smaller than asked for.
        check(film("up.mp4", "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-pix_fmt", "yuv420p", size = "180x320"), Native.H264, 12, w = 180, h = 320)
    }

    @Test fun fromFilmsWithoutOrWithOddOnes() = runBlocking {
        suspend fun video(f: File) = FilmIndex.of(f.length(), reader(f))?.video
        assertNull("nothing here for AV1", video(film("av1.mkv", "-c:v", "libsvtav1", "-preset", "13", secs = 4)))
        // Cut off in the middle, and with a hole: nothing, rather than nonsense.
        val f = File(dir, "h264.mkv").takeIf { it.exists() } ?: film("h264.mkv", "-c:v", "libx264", "-preset", "veryfast", "-g", "48", "-pix_fmt", "yuv420p")
        val v = video(f)!!; val bytes = f.readBytes()
        assertNull(v.picture(6) { from, count -> bytes.copyOfRange(from.toInt(), minOf(bytes.size, from.toInt() + minOf(count, 3_000))) })
        assertNull(v.picture(6) { _, count -> ByteArray(count) })
        val r = java.util.Random(4); val size = IntArray(2)
        repeat(60) { n -> val d = v.picture(n % 12, reader(f))!!; repeat(1 + r.nextInt(30)) { d[r.nextInt(d.size)] = r.nextInt().toByte() }; Native.glance(v.kind, v.extra, if (n % 3 == 0) d.copyOf(1 + r.nextInt(d.size)) else d, 320, size) }
        assertNull(Native.glance(v.kind, v.extra, ByteArray(500), 320, size)); assertNull(Native.glance(99, null, ByteArray(500), 320, size))
    }
}

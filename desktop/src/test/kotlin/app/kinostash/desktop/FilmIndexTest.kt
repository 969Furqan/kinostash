package app.kinostash.desktop

import app.kinostash.android.data.FilmIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Where a moment of the film is in the file, compared with what ffprobe finds by reading all of it. */
class FilmIndexTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "ks-index-${System.nanoTime()}").apply { mkdirs(); deleteOnExit() }
    private var asked = 0L

    private fun index(f: File) = runBlocking {
        asked = 0
        FilmIndex.of(f.length()) { from, count -> RandomAccessFile(f, "r").use { r -> r.seek(from); ByteArray(minOf(count.toLong(), f.length() - from).toInt()).also { r.readFully(it); asked += it.size } } }
    }

    private fun run(vararg cmd: String): String = ProcessBuilder(*cmd).directory(dir).redirectErrorStream(true).start().let { p -> p.inputStream.bufferedReader().readText().also { check(p.waitFor() == 0) { it } } }

    /** Key pictures: when (ms), and where in the file. */
    private fun keys(f: File) = run("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "packet=pts_time,pos,flags", "-of", "csv=p=0", f.name).lines()
        .map { it.split(',') }.filter { it.size >= 3 && it[2].startsWith("K") }.map { (it[0].toDouble() * 1000).toLong() to it[1].toLong() }

    private fun check(name: String, vararg options: String) {
        val f = File(dir, name)
        // Quiet, then noise: the second half takes far more room than the first.
        run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "color=black:size=640x360:rate=24:d=60[a];testsrc2=size=640x360:rate=24:d=60,noise=alls=60:allf=t[b];[a][b]concat", "-f", "lavfi", "-i", "sine=d=120",
            "-c:v", "libx264", "-preset", "ultrafast", "-g", "96", "-c:a", "aac", *options, name)
        val index = index(f)!!
        val keys = keys(f)
        assertTrue("$name: $asked of ${f.length()} bytes read", asked < f.length() / 2)
        for (at in listOf(0L, 5_000L, 59_000L, 61_500L, 90_000L, 119_000L)) {
            val key = keys.last { it.first <= at + 5 }
            val from = index.offsetAt(at)
            assertTrue("$name at $at ms: from $from, the picture is at ${key.second}", from <= key.second)
            // Not from much too far back: not from the key picture before that one.
            keys.lastOrNull { it.first < key.first }?.let { before -> assertTrue("$name at $at ms: from $from, the one before is at ${before.second}", from >= before.second - 200_000) }
            // With everything up to the key picture after it in, the film goes at least to here.
            assertTrue("$name: ${index.timeAt(key.second)} at ${key.first}", index.timeAt(key.second) in key.first - 4_100..key.first + 50)
        }
        assertEquals(Long.MAX_VALUE, index.timeAt(f.length()))
    }

    @Test fun findsThePlaceInFilesOfEveryKind() {
        assumeTrue(File("/usr/bin/ffmpeg").exists())
        check("end.mkv")
        check("front.mkv", "-cues_to_front", "1")
        check("end.mp4")
        check("front.mp4", "-movflags", "+faststart")
        dir.deleteRecursively()
    }

    @Test fun othersHaveNone() {
        assumeTrue(File("/usr/bin/ffmpeg").exists())
        run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=d=5", "-c:v", "mpeg4", "x.avi")
        assertNull(index(File(dir, "x.avi")))
        run("ffmpeg", "-v", "error", "-y", "-i", "x.avi", "-c:v", "libx264", "-movflags", "frag_keyframe+empty_moov", "pieces.mp4")
        assertNull(index(File(dir, "pieces.mp4")))
        // Cut off or damaged: no index either, and no trouble.
        run("ffmpeg", "-v", "error", "-y", "-i", "x.avi", "-c:v", "libx264", "x.mkv")
        val whole = File(dir, "x.mkv").readBytes()
        File(dir, "cut.mkv").writeBytes(whole.copyOf(whole.size / 2))
        assertNull(index(File(dir, "cut.mkv")))
        repeat(300) { n ->
            val r = java.util.Random(n.toLong()); val bad = whole.copyOf()
            repeat(12) { bad[r.nextInt(if (n % 2 == 0) 4_000 else bad.size)] = r.nextInt().toByte() }
            File(dir, "bad.mkv").writeBytes(bad)
            index(File(dir, "bad.mkv"))
        }
        run("ffmpeg", "-v", "error", "-y", "-i", "x.avi", "-c:v", "libx264", "x.mp4")
        val mp4 = File(dir, "x.mp4").readBytes(); val moov = String(mp4, Charsets.ISO_8859_1).indexOf("moov") - 4
        repeat(300) { n ->
            val r = java.util.Random(n.toLong()); val bad = mp4.copyOf()
            repeat(12) { bad[moov + r.nextInt(mp4.size - moov)] = r.nextInt().toByte() }
            File(dir, "bad.mp4").writeBytes(bad)
            index(File(dir, "bad.mp4"))
        }
        val even = FilmIndex.even(1_000_000, 100_000)
        assertEquals(500_000L, even.offsetAt(55_000)); assertEquals(50_000L, even.timeAt(555_000))
        dir.deleteRecursively()
    }
}

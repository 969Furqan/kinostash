package app.kinostash.desktop

import app.kinostash.android.data.AnimeIds
import app.kinostash.android.data.inLong
import app.kinostash.android.data.rewrite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Long texts are gone through once, and it comes to the same as with Kotlin's own functions (which Android copies the whole text for, at each hit). */
class LongTextsTest {
    @Test fun theSameHits() {
        val r = Random(3); val pattern = Regex("""(a+)(b?)|c""")
        repeat(2_000) {
            val text = String(CharArray(r.nextInt(40)) { "aabcd "[r.nextInt(6)] })
            assertEquals(pattern.findAll(text).map { it.value to it.groupValues[2] }.toList(), pattern.inLong(text) { it.group() to it.group(2).orEmpty() }.toList())
            assertEquals(pattern.replace(text) { "[" + it.groupValues[1].uppercase() + "]" }, pattern.rewrite(text) { "[" + it.group(1).orEmpty().uppercase() + "]" })
        }
        assertEquals("$1 \\ stays as it is", "x$1\\y", Regex("b").rewrite("xby") { "$1\\" })
    }

    /** The ids of the anime list, however its pieces happen to be cut. */
    @Test fun idsWhereverTheyAreCut() {
        val r = Random(4); val pattern = Regex("tt\\d{7,}")
        repeat(3_000) {
            val text = buildString { repeat(r.nextInt(12)) { append(listOf("t", "tt", "ttt", "tt123456", "tt1234567", "tt0${r.nextInt(9_000_000)}", "\"", ":", "12", " ", "é", "tt12345678901")[r.nextInt(12)]) } }
            val bytes = text.toByteArray(); var at = 0
            val inPieces = object : java.io.InputStream() {
                override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() and 255 else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int { if (at >= bytes.size) return -1; val n = minOf(len, bytes.size - at, 1 + r.nextInt(9)); bytes.copyInto(b, off, at, at + n); at += n; return n }
            }
            assertEquals(text, pattern.findAll(text).map { it.value }.toSet(), AnimeIds.idsIn(inPieces))
        }
    }

    /** As long as the real one: read in a moment, without ever having all of it in memory. */
    @Test fun aListOfElevenMegabytes() {
        val line = """{"type":"TV","anidb_id":%d,"anilist_id":%d,"kitsu_id":%d,"mal_id":%d,"imdb_id":"tt%07d","themoviedb_id":%d},"""
        val entries = 90_000
        val long = object : java.io.InputStream() {
            var n = 0; var now = byteArrayOf(); var at = 0; var all = 0L
            fun more(): Boolean { if (at < now.size) return true; if (n >= entries) return false; now = line.format(n, n + 1, n + 2, n + 3, n % 40_000, n + 5).toByteArray(); at = 0; n++; return true }
            override fun read(): Int = if (more()) now[at++].toInt() and 255 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (!more()) return -1; val k = minOf(len, now.size - at); now.copyInto(b, off, at, at + k); at += k; all += k; return k }
        }
        val began = System.nanoTime(); val ids = AnimeIds.idsIn(long); val ms = (System.nanoTime() - began) / 1_000_000
        assertEquals(40_000, ids.size); assertTrue("${long.all shr 20} MB", long.all > 10L shl 20)
        assertTrue("in $ms ms", ms < 5_000)
    }
}

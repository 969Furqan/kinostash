package app.kinostash.desktop

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamKind
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.downloads.DownloadCheck
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

/** Telling a file from a list of pieces, and a film's list from a live channel's. */
class StreamKindTest {
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            asked += x.requestURI.path
            val text = when (x.requestURI.path) {
                "/film" -> FILM; "/tv/now" -> CHANNEL
                "/tv/" -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nnow?q=low\n#EXT-X-STREAM-INF:BANDWIDTH=4000000\nnow?q=high\n"
                "/qualities" -> "\uFEFF#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\n\n/film\n"
                "/page" -> "<!doctype html><html>Sign in</html>"
                else -> null
            }
            val b = text?.toByteArray() ?: ByteArray(0)
            x.sendResponseHeaders(if (text == null) 404 else 200, if (b.isEmpty()) -1 else b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After fun tearDown() = server.stop(0)

    private fun live(path: String) = runBlocking { StreamKind.isLive(base + path) }
    private fun kind(path: String) = runBlocking { StreamKind.of(base + path) }

    @Test fun whatTheListSays() {
        assertTrue(live("/tv/now"))
        assertTrue("one list for each quality", live("/tv/"))
        assertFalse(live("/film")); assertFalse(live("/qualities"))
        assertFalse(live("/page")); assertFalse(live("/gone")); assertFalse(live(":not an address"))
        asked.clear()
        assertFalse(live("/film.mkv?token=1")); assertFalse(live("/Film.MP4"))
        assertEquals("a file's name says enough", 0, asked.size)
    }

    @Test fun whatItIs() {
        assertEquals(StreamKind.HLS, kind("/film")); assertEquals(StreamKind.HLS, kind("/qualities"))
        assertNull(kind("/page")); assertNull(kind("/gone"))
        assertEquals(StreamKind.DASH, StreamKind.read("<?xml version=\"1.0\"?>\n<MPD type=\"static\">".toByteArray()))
        assertEquals(StreamKind.FILE, StreamKind.read(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(1000)))
    }

    @Test fun dash() {
        assertTrue(StreamKind.goesOn("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="dynamic" minimumUpdatePeriod="PT2S">"""))
        assertFalse(StreamKind.goesOn("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT1H">"""))
        assertFalse(StreamKind.goesOn("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011">"""))
    }

    /** A download of one would keep the list and not the film. */
    @Test fun aDownloadSaysWhy() {
        val f = File.createTempFile("list", ".part").apply { deleteOnExit() }
        for (list in listOf(FILM, CHANNEL, "<?xml version=\"1.0\"?><MPD type=\"static\">")) {
            f.writeText(list)
            val problem = assertNotNull(DownloadCheck.problem(f)).let { DownloadCheck.problem(f)!! }
            assertTrue(problem, "pieces" in problem)
        }
    }

    /** Picking a copy to download by itself: not one that can only be streamed, unless there's nothing else (then it says why). */
    @Test fun aDownloadPicksAFile() {
        fun copy(name: String, url: String) = StreamItem("A", name, name, null, null, url, emptyList(), null)
        val pieces = copy("Film 1080p", "https://a.example/film/master.m3u8?t=1"); val file = copy("Film 720p", "https://a.example/film.mp4")
        assertEquals(pieces, StreamPicker.pick(listOf(pieces, file), QualityPref.HIGHEST))
        assertEquals(file, StreamPicker.pick(listOf(pieces, file), QualityPref.HIGHEST, forDownload = true))
        assertEquals(pieces, StreamPicker.pick(listOf(pieces), QualityPref.HIGHEST, forDownload = true))
    }

    private companion object {
        const val CHANNEL = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA-SEQUENCE:71\n#EXTINF:6.0,\na.ts\n#EXTINF:6.0,\nb.ts\n"
        const val FILM = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:6.0,\na.ts\n#EXTINF:6.0,\nb.ts\n#EXT-X-ENDLIST\n"
    }
}

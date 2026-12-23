package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.CopyChange
import app.kinostash.android.player.PlaybackRecovery
import app.kinostash.android.player.CopyChange.Why
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors

/** The film plays on while another copy gets ready, and stays with its own when the other won't do. */
class CopyChangeTest {
    /** A film of five minutes, watched from the third on, without a player. */
    private inner class Film : CopyChange.Film {
        val began = System.nanoTime()
        @Volatile var jumped = 0L
        /** It stands still there. */
        @Volatile var still = -1L
        override val positionMs get() = if (still >= 0) still else 180_000 + jumped + (System.nanoTime() - began) / 1_000_000
        override val durationMs = 300_000L
        @Volatile override var playing = true
        @Volatile override var shows = true
        @Volatile override var waiting = false
        val said: MutableList<String> = Collections.synchronizedList(ArrayList())
        override suspend fun address(stream: StreamItem) = "http://127.0.0.1:${server.address.port}/${stream.infoHash}"
        override fun change(stream: StreamItem, byHand: Boolean) { said += "change ${stream.name}" + if (byHand) " by hand" else "" }
        override fun stay(stream: StreamItem, why: Why) { said += "stay $why" }
        val dropped: MutableList<String> = Collections.synchronizedList(ArrayList())
        override suspend fun drop(hash: String) { dropped += hash }
    }

    private lateinit var server: HttpServer
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    /** Where in the file it was asked to read from. */
    private val asked: MutableList<Long> = java.util.concurrent.CopyOnWriteArrayList()
    /** Bytes a second, or 0: no answer at all. */
    @Volatile private var speed = 20_000_000
    private val silent: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var served = video
    private val size get() = served.length()

    @Before fun setUp() {
        assumeTrue(File("/usr/bin/ffmpeg").exists())
        Core.init(TestPlatform("change")); OfflineDownloads.init()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            createContext("/") { x ->
                runCatching {
                    val name = x.requestURI.path.substringAfterLast('-')
                    if (name == "refused") { x.sendResponseHeaders(403, -1); return@runCatching }
                    while (speed == 0 || name in silent) Thread.sleep(50)
                    val (from, to) = Regex("bytes=(\\d+)-(\\d*)").find(x.requestHeaders.getFirst("Range"))!!.destructured.let { (a, b) -> a.toLong() to (b.toLongOrNull() ?: (size - 1)).coerceAtMost(size - 1) }
                    if (to - from > 1_000) asked += from
                    x.responseHeaders.add("Content-Range", "bytes $from-$to/$size")
                    x.sendResponseHeaders(206, to - from + 1)
                    RandomAccessFile(served, "r").use { f ->
                        f.seek(from); var left = to - from + 1; val b = ByteArray(16 * 1024)
                        while (left > 0) { val n = f.read(b, 0, minOf(b.size.toLong(), left).toInt()); x.responseBody.write(b, 0, n); x.responseBody.flush(); left -= n; Thread.sleep(n * 1_000L / speed) }
                    }
                }
                x.close()
            }
            start()
        }
    }
    @After fun tearDown() { scope.cancel(); if (::server.isInitialized) server.stop(0) }

    private fun torrent(name: String) = StreamItem("Test", name, "", "hash-$name", 0, null, emptyList(), "$name.mkv")
    private fun until(what: String, seconds: Int = 10, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); Thread.sleep(10) }
    }
    /** The file's index lists the lines of its subtitles too, several in one part of it, and the film stands before the last of them: it's enough all the same, not asked for over and over. */
    @Test fun severalMomentsInOnePart() {
        val i = app.kinostash.android.data.FilmIndex.even(1_000_000, 100_000)
        assertEquals(0L, i.firstAt(0)); assertEquals(20_000L, i.firstAt(i.offsetAt(25_000)))
        val lines = File.createTempFile("ks-lines", ".srt").apply { deleteOnExit() }
        fun at(s: Int) = "00:%02d:%02d,000".format(s / 60, s % 60)
        lines.writeText((0 until 60).joinToString("\n") { "${it + 1}\n${at(it * 2 + 1)} --> ${at(it * 2 + 2)}\nLine ${it + 1}\n" })
        val talky = File.createTempFile("ks-talky", ".mkv").apply { deleteOnExit() }
        assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-y", "-i", video.path, "-i", lines.path, "-map", "0:v", "-map", "1:s", "-t", "120", "-c:v", "libx264", "-preset", "ultrafast", "-g", "240", "-cluster_time_limit", "20000", "-cluster_size_limit", "50000000", "-c:s", "srt", talky.path).inheritIO().start().waitFor())
        served = talky
        val film = Film().apply { still = 61_000 }; val change = change(film)
        change.to(torrent("same part"))
        until("that it changes") { film.said.isNotEmpty() }
        assertTrue("asked ${asked.size} times: $asked", asked.size < 8)
    }

    /** The film's own copy shows nothing yet: the other one gets ready, and says so once it can play. */
    @Test fun nextToOneThatDoesntStart() {
        val film = Film().apply { shows = false }; val change = change(film)
        val said = Collections.synchronizedList(ArrayList<String>())
        speed = (size / 60).toInt()
        change.alongside(torrent("B")) { said += "B $it" }
        assertTrue(change.hasBeside); assertNull("nothing about it over the film", change.next.value)
        until("that it's ready") { said.isNotEmpty() }
        assertEquals(listOf("B READY"), said.toList()); assertTrue(!change.hasBeside); assertEquals(emptyList<String>(), film.said)
        assertEquals("(it's to be played)", emptyList<String>(), film.dropped)
        // Not needed any more: it's let go, and doesn't say anything.
        speed = 0
        change.alongside(torrent("C")) { said += "C $it" }; change.endAlongside()
        until("it's let go") { film.dropped.toList() == listOf("hash-C") }
        change.alongside(torrent("D")) { said += "D $it" }; change.cancel(torrent("D").copy(fileIdx = 1))
        change.alongside(torrent("E")) { said += "E $it" }; change.cancel(torrent("F"))
        until("only the one that isn't the same torrent") { film.dropped.size == 2 }; Thread.sleep(200)
        assertEquals(listOf("hash-C", "hash-E"), film.dropped.toList()); assertEquals(1, said.size)
    }

    /** The film's own copy is a link: nothing says whether anything of it comes in, so it's asked itself. */
    @Test fun nextToALink() {
        val film = Film().apply { shows = false }; val change = change(film)
        fun beside(own: String): PlaybackRecovery.Beside {
            val said = java.util.concurrent.atomic.AtomicReference<PlaybackRecovery.Beside>()
            change.alongside(torrent("B"), own = torrent(own)) { said.set(it) }
            until("it's known what comes of it, next to one that's $own") { said.get() != null }
            return said.get()
        }
        assertEquals("only slow", PlaybackRecovery.Beside.NOT_NEEDED, beside("slow"))
        until("the other one is let go") { film.dropped.toList() == listOf("hash-B") }
        assertEquals("the player hears that by itself", PlaybackRecovery.Beside.NOT_NEEDED, beside("refused"))
        until("the other one is let go again") { film.dropped.size == 2 }
        silent += "dead"; assertEquals(PlaybackRecovery.Beside.READY, beside("dead"))
        silent += "B"; assertEquals("neither has said anything yet, then this one does", PlaybackRecovery.Beside.NOT_NEEDED, beside("slow"))
    }

    /** The next one is downloaded already: it can play at once, whether anyone still shares it or not. */
    @Test fun nextToOneThatsDownloaded() {
        silent += "Kept"
        OfflineDownloads.store.add(app.kinostash.android.downloads.DownloadItem("kept", "Kept", "", null, "movie", "tt1", "tt1", "${app.kinostash.android.server.ServerUrls.BASE_URL}/hash-Kept/0", "hash-Kept", 0, null,
            status = app.kinostash.android.downloads.DownloadStatus.COMPLETED, filePath = video.path))
        val film = Film().apply { shows = false }; val said = java.util.concurrent.atomic.AtomicReference<PlaybackRecovery.Beside>()
        change(film).alongside(torrent("Kept")) { said.set(it) }
        until("it can play", 2) { said.get() == PlaybackRecovery.Beside.READY }
    }

    private fun change(film: Film, mostMs: Long = 20_000, stuckMs: Long = 3_000) = CopyChange(scope, film, readsExtras = true, mostMs, stuckMs)

    @Test fun thePartTheFilmIsAtIsThereFirst() {
        speed = (size / 60).toInt() // five times as fast as it plays
        val film = Film(); val change = change(film)
        change.to(torrent("4K"))
        assertEquals("4K", change.next.value!!.name)
        until("that it changes") { film.said.isNotEmpty() }
        assertEquals(listOf("change 4K"), film.said)
        assertNull(change.next.value)
        // Its start, its index (at the end), and about where the film is: two thirds into it.
        val parts = asked.map { (it * 100 / size).toInt() }
        assertEquals(0, parts.first())
        assertTrue("the index: $parts", parts.any { it >= 99 })
        assertTrue("the film: $parts", parts.last() in 55..65)
        assertTrue("it takes a while: ${film.positionMs}", film.positionMs > 181_000)
    }

    @Test fun oneThatsTooSlowIsntChangedTo() {
        speed = (size / 300 * 7 / 10).toInt() // slower than it plays
        val film = Film(); val change = change(film, mostMs = 6_000)
        change.to(torrent("4K"))
        until("that it stays") { film.said.isNotEmpty() }
        assertEquals(listOf("stay TOO_SLOW"), film.said)
        assertNull(change.next.value)
    }

    @Test fun norOneNobodyHas() {
        speed = 0
        val film = Film(); val change = change(film, mostMs = 1_000)
        change.to(torrent("4K"))
        until("that it stays") { film.said.isNotEmpty() }
        assertEquals(listOf("stay NOBODY_ANSWERS"), film.said)
    }

    @Test fun whenTheFilmIsStuckTheresNothingToWaitFor() {
        speed = 0
        val film = Film(); val change = change(film, stuckMs = 700)
        change.to(torrent("720p"))
        film.waiting = true; Thread.sleep(300); film.waiting = false; Thread.sleep(600) // (a short hiccup is nothing)
        assertEquals(emptyList<String>(), film.said)
        film.waiting = true
        until("that it changes") { film.said.isNotEmpty() }
        assertEquals(listOf("change 720p"), film.said)
    }

    @Test fun pickedBecauseTheFilmIsStuckItChangesSoon() {
        speed = 0
        val film = Film(); val change = change(film, stuckMs = 60_000)
        film.waiting = true
        change.to(torrent("720p"))
        until("that it changes", seconds = 3) { film.said == listOf("change 720p") }
        // In the middle of a hiccup that's over right away: it plays on.
        change.to(torrent("480p")); Thread.sleep(200); film.waiting = false; Thread.sleep(1_200)
        assertEquals("480p", change.next.value!!.name)
        assertEquals(1, film.said.size)
    }

    @Test fun youCanChangeYourMind() {
        speed = 0
        val film = Film(); val change = change(film)
        change.to(torrent("4K")); change.cancel()
        assertNull(change.next.value)
        change.to(torrent("4K")); change.to(torrent("720p"))
        assertEquals("720p", change.next.value!!.name)
        assertEquals(emptyList<String>(), film.said)
        change.now()
        assertEquals(listOf("change 720p by hand"), film.said)
        change.to(torrent("4K")); change.to(torrent("4K")) // tapped again: that's "now", too
        speed = 20_000_000; Thread.sleep(500)
        assertEquals(listOf("change 720p by hand", "change 4K by hand"), film.said)
        assertNull(change.next.value)
    }

    @Test fun somewhereElseInTheFilmItComesInFromThere() {
        speed = (size / 300 * 3 / 2).toInt()
        val film = Film(); val change = change(film, mostMs = 30_000)
        change.to(torrent("4K"))
        until("that it reads where the film is") { asked.any { it * 100 / size in 55..65 } }
        film.jumped = -120_000
        until("that it reads there instead") { asked.last() * 100 / size in 15..25 }
        film.jumped = 100_000; speed = (size / 30).toInt()
        until("that it's enough up to the end") { film.said.isNotEmpty() }
        assertEquals(listOf("change 4K"), film.said)
    }

    @Test fun linksAndAPausedFilmDontWait() {
        speed = 0
        val film = Film(); val change = change(film)
        change.to(StreamItem("Test", "link", "", null, null, "http://127.0.0.1:9/x.mkv", emptyList(), null))
        film.playing = false; change.to(torrent("4K"))
        film.playing = true; film.shows = false; change.to(torrent("720p"))
        assertEquals(listOf("change link by hand", "change 4K by hand", "change 720p by hand"), film.said)
        assertNull(change.next.value)
    }

    @Test fun whatItSays() {
        val now = torrent("1080p")
        assertEquals("4K comes in too slowly to play without stopping. Still playing 1080p.", CopyChange.staying(torrent("4K"), now, Why.TOO_SLOW))
        assertEquals("Nobody who has the 4K copy answered. Still playing 1080p.", CopyChange.staying(torrent("4K"), now, Why.NOBODY_ANSWERS))
        assertEquals("Nobody who has the 1080p copy answered. Still playing the one you had.", CopyChange.staying(torrent("1080p"), now, Why.NOBODY_ANSWERS))
        assertEquals("That copy comes in too slowly to play without stopping. Still playing the one you had.", CopyChange.staying(torrent("x"), null, Why.TOO_SLOW))
    }

    private companion object {
        val video: File by lazy {
            File.createTempFile("ks-change", ".mkv").apply {
                deleteOnExit()
                check(ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24:d=300", "-c:v", "libx264", "-preset", "ultrafast", "-g", "96", absolutePath).inheritIO().start().waitFor() == 0)
            }
        }
    }
}

package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.AutoClean
import app.kinostash.android.downloads.DownloadCheck
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Segments
import app.kinostash.android.downloads.StorageGuard
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** What doesn't fit is said before it begins, and those that do fit aren't held up by it. */
class DownloadRoomTest {
    private val mb = 1024 * 1024
    private val films = mapOf("big" to Random(5).nextBytes(40 * mb), "small" to Random(6).nextBytes(2 * mb))
    /** What was fetched of which film. (Not the look at its size.) */
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var pause = 5L
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { ex ->
            val name = ex.requestURI.path.substringAfterLast('/'); val film = films.getValue(name.substringBefore('-'))
            val range = ex.requestHeaders.getFirst("Range")!!.removePrefix("bytes=")
            val from = range.substringBefore('-').toInt(); val to = range.substringAfter('-').toIntOrNull() ?: (film.size - 1)
            ex.responseHeaders.add("Content-Range", "bytes $from-$to/${film.size}"); ex.sendResponseHeaders(206, (to - from + 1).toLong())
            runCatching { ex.responseBody.use { o -> var at = from; while (at <= to) { val n = minOf(mb / 4, to + 1 - at); o.write(film, at, n); at += n; if (to > from) { asked += name; Thread.sleep(pause) } } } }
        }
        start()
    }
    private val engine = object : DownloadEngine() {
        override fun networkAllowed() = true
        override fun onIdle() = true
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) {}
    }
    private lateinit var platform: TestPlatform
    private val said = CopyOnWriteArrayList<String>()
    /** On a disk with this much free to begin with, less what's been written since. */
    @Volatile private var disk = 0L

    @Before fun setUp() {
        platform = object : TestPlatform("room") {
            override fun toast(message: String, long: Boolean) { said += message }
            override fun startDownloads() = engine.ensureRunning()
        }
        Core.init(platform); OfflineDownloads.init()
        AutoClean.usable = { disk - OfflineDownloads.store.items.value.sumOf { d -> OfflineDownloads.itemDir(d.id).let { maxOf(Segments.takes(File(it, "download.part"), File(it, "download.segments")), d.filePath?.let { f -> File(f).length() } ?: 0) } } }
    }
    @After fun tearDown() { AutoClean.usable = File::getUsableSpace; runBlocking { engine.standDown() }; server.stop(0); platform.filesDir.parentFile.deleteRecursively() }

    private fun item(id: String) = OfflineDownloads.store.get(id)!!
    private var n = 0L
    private fun want(id: String) = OfflineDownloads.store.add(DownloadItem(id, "Film $id", "", null, "movie", "tt$id", "tt$id", "http://127.0.0.1:${server.address.port}/$id", null, null, "Film.mkv", addedAt = 1_000 + n++))
    private fun until(what: String, seconds: Int = 20, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what (${OfflineDownloads.store.items.value})"); Thread.sleep(20) }
    }
    private fun whole(id: String) = assertArrayEquals(films.getValue(id.substringBefore('-')), File(item(id).filePath!!).readBytes())

    @Test fun saidBeforeItBegins() {
        disk = StorageGuard.RESERVE + 30 * mb
        want("big-1"); engine.ensureRunning()
        until("it says what's missing") { item("big-1").error == StorageGuard.note(10L * mb) }
        Thread.sleep(1_500); assertEquals("nothing was fetched for nothing", 0, asked.size); assertEquals(1, said.count { "Free up 10.0 MB" in it })
        disk += 10 * mb
        until("it goes on by itself") { item("big-1").status == DownloadStatus.COMPLETED }; whole("big-1")
    }

    /** Each would fit, both don't: one after the other, instead of both stopping halfway. (Which one is first: the one whose size is known first.) */
    @Test fun oneOfTwoGetsFinished() {
        disk = StorageGuard.RESERVE + 60 * mb; pause = 60
        want("big-1"); want("big-2"); engine.ensureRunning()
        until("one is at it") { item("big-1").bytesDone > 0 || item("big-2").bytesDone > 0 }
        val (one, other) = if (item("big-1").bytesDone > 0) "big-1" to "big-2" else "big-2" to "big-1"
        until("the other waits for room") { item(other).error == StorageGuard.note(20L * mb) }
        pause = 5; until("the one is finished") { item(one).status == DownloadStatus.COMPLETED }; whole(one)
        assertEquals("the other hasn't begun", 0, asked.count { it == other }); assertEquals(StorageGuard.note(20L * mb), item(other).error)
        disk += 20 * mb; until("then the other") { item(other).status == DownloadStatus.COMPLETED }; whole(other)
    }

    /** One that waits for room doesn't stand in the way of those that fit. */
    @Test fun smallerOnesGoMeanwhile() {
        OfflineDownloads.setMaxActive(1); disk = StorageGuard.RESERVE + 30 * mb
        want("big-1"); want("big-2"); want("small-1"); want("small-2"); engine.ensureRunning()
        until("both small ones") { item("small-1").status == DownloadStatus.COMPLETED && item("small-2").status == DownloadStatus.COMPLETED }; whole("small-1")
        assertTrue("${item("big-1")}", StorageGuard.isNote(item("big-1").error)); assertEquals(0, asked.count { it.startsWith("big") })
    }

    /** Paused halfway with little room left: it only needs the rest. */
    @Test fun onlyTheRestIsNeeded() {
        disk = StorageGuard.RESERVE + 41 * mb; pause = 100
        want("big-1"); engine.ensureRunning(); until("some of it") { item("big-1").bytesDone > 8 * mb }
        OfflineDownloads.pause("big-1"); Thread.sleep(1_500); pause = 5
        val dir = OfflineDownloads.itemDir("big-1"); val part = File(dir, "download.part")
        assertEquals(40L * mb, part.length()); assertTrue("it only takes what's there: ${Segments.takes(part, File(dir, "download.segments"))}", Segments.takes(part, File(dir, "download.segments")) < 39 * mb)
        OfflineDownloads.resume("big-1"); until("all of it") { item("big-1").status == DownloadStatus.COMPLETED }; whole("big-1")
    }

    @Test fun whatAPartialFileTakes() {
        val dir = File(platform.cacheDir, "x").apply { mkdirs() }; val part = File(dir, "p"); val seg = File(dir, "s")
        assertEquals(0L, Segments.takes(part, seg))
        assertTrue(Segments.createWithHoles(part)); assertFalse("never over one that's there", Segments.createWithHoles(part))
        java.io.RandomAccessFile(part, "rw").use { it.setLength(1_000) }
        assertEquals("one connection: as long as it is", 1_000L, Segments.takes(part, seg))
        Segments.plan(1_000).apply { ranges[0].done = 100 }.save(seg); assertEquals("reserved, as up to 1.22.0", 1_000L, Segments.takes(part, seg))
        Segments.plan(1_000, holes = true).apply { ranges[0].done = 100 }.save(seg); assertEquals(100L, Segments.takes(part, seg)); assertTrue(Segments.load(seg, 1_000)!!.holes)
    }

    /** Cut off in its first seconds by an older version: a file of the right length with nothing in it isn't a film. */
    @Test fun reservedButNeverWritten() {
        disk = 100_000L * mb; want("big-1"); val dir = OfflineDownloads.itemDir("big-1").apply { mkdirs() }
        java.io.RandomAccessFile(File(dir, "download.part"), "rw").use { it.setLength(40L * mb) }
        engine.ensureRunning(); until("it's fetched all the same", 40) { item("big-1").status == DownloadStatus.COMPLETED }; whole("big-1")
        assertEquals("The file is empty", DownloadCheck.problem(ByteArray(512))); assertNull(DownloadCheck.problem(byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray() + ByteArray(500)))
    }
}

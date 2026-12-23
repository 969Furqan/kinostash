package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** The downloader stops when it must (Android takes the app's time away) and goes on where it was. */
class EngineStandDownTest {
    private val bytes = Random(3).nextBytes(24 * 1024 * 1024)
    private val sent = AtomicLong()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/v.mkv") { ex ->
            val range = ex.requestHeaders.getFirst("Range")!!.removePrefix("bytes=")
            val from = range.substringBefore('-').toInt(); val to = range.substringAfter('-').toIntOrNull() ?: (bytes.size - 1)
            ex.responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
            ex.sendResponseHeaders(206, (to - from + 1).toLong())
            runCatching {
                ex.responseBody.use { out ->
                    var at = from
                    while (at <= to) { val n = minOf(1 shl 17, to + 1 - at); out.write(bytes, at, n); at += n; sent.addAndGet(n.toLong()); Thread.sleep(40) }
                }
            }
        }
        start()
    }
    private val idle = AtomicInteger()
    private inner class Engine(val whenIdle: Engine.() -> Unit = {}) : DownloadEngine() {
        override fun networkAllowed() = true
        override fun onIdle(): Boolean { idle.incrementAndGet(); whenIdle(); return true }
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) {}
    }

    @Before fun setUp() { Core.init(TestPlatform("standdown")); OfflineDownloads.init() }
    @After fun tearDown() = server.stop(0)

    private val item get() = OfflineDownloads.store.get("d1")!!
    private fun until(what: String, ms: Long = 30_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what (${runCatching { item }.getOrNull()})"); Thread.sleep(20) }
    }

    @Test fun stopsInGoodOrderAndGoesOnWhereItWas() {
        OfflineDownloads.store.add(DownloadItem("d1", "Film", "", null, "movie", "tt1", "tt1", "http://127.0.0.1:${server.address.port}/v.mkv", null, null, "Film.mkv"))
        val engine = Engine()
        repeat(3) { round ->
            engine.ensureRunning()
            val had = item.bytesDone
            until("some of it, round $round") { item.bytesDone > had + 1_000_000 }
            runBlocking { engine.standDown() }
            assertEquals(DownloadStatus.QUEUED, item.status); assertEquals(0, item.speed); assertNull("not a failure", item.error)
            val sentNow = sent.get(); Thread.sleep(400)
            assertTrue("still downloading", sent.get() - sentNow < 1_000_000)
        }
        engine.ensureRunning() // at once: nothing to wait out, as after a failure
        val t = System.currentTimeMillis()
        until("downloading again") { item.status == DownloadStatus.DOWNLOADING }
        assertTrue(System.currentTimeMillis() - t < 2_000)
        until("all of it") { item.status == DownloadStatus.COMPLETED }
        assertArrayEquals(bytes, File(item.filePath!!).readBytes())
        assertTrue("went on where it was, sent ${sent.get()} of ${bytes.size}", sent.get() < bytes.size * 3 / 2)
    }

    @Test fun startedAgainWhileFinishingItLooksAgain() {
        // The phone's service is started once more just as the downloader is about to stop: it must hear that there's nothing to do.
        var again = true
        val engine = Engine { if (again) { again = false; ensureRunning() } }
        engine.ensureRunning()
        until("a second look") { idle.get() == 2 }
        Thread.sleep(1_500); assertEquals("then it's done", 2, idle.get())
    }
}

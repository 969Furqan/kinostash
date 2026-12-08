package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Segments
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class SplitDownloadTest {
    private val bytes = Random(7).nextBytes(40 * 1024 * 1024)

    /** Serves [bytes] with Range support; [refuseParts]: answer explicit ranges (but the probe) with 503. */
    private fun server(maxParallel: AtomicInteger, refuseParts: Boolean = false): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newFixedThreadPool(8)
            val now = AtomicInteger()
            createContext("/video.mkv") { ex ->
                val n = now.incrementAndGet(); maxParallel.accumulateAndGet(n, ::maxOf)
                try {
                    val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                    val from = range?.substringBefore('-')?.toInt() ?: 0
                    val to = range?.substringAfter('-')?.takeIf { it.isNotEmpty() }?.toInt() ?: (bytes.size - 1)
                    if (refuseParts && range != null && range != "0-0" && range.substringAfter('-').isNotEmpty()) {
                        ex.sendResponseHeaders(503, -1); ex.close(); return@createContext
                    }
                    val body = bytes.copyOfRange(from, to + 1)
                    if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
                    ex.sendResponseHeaders(if (range != null) 206 else 200, body.size.toLong())
                    ex.responseBody.use { out -> body.toList().chunked(1 shl 20).forEach { out.write(it.toByteArray()); Thread.sleep(5) } }
                } finally { now.decrementAndGet() }
            }
            start()
        }

    private class Engine : DownloadEngine() {
        override fun networkAllowed() = true
        override fun onIdle() = false
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(title: String) {}
    }

    private fun run(name: String, refuseParts: Boolean): Pair<DownloadItem, Int> {
        val parallel = AtomicInteger()
        val srv = server(parallel, refuseParts)
        val engine = Engine()
        try {
            Core.init(TestPlatform(name))
            OfflineDownloads.init()
            val item = DownloadItem("d1", "Film", "", null, "movie", "tt1", "tt1", "http://127.0.0.1:${srv.address.port}/video.mkv", null, null, "Film.mkv")
            OfflineDownloads.store.add(item)
            engine.ensureRunning()
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline) {
                val s = OfflineDownloads.store.get("d1")!!
                if (s.status == DownloadStatus.COMPLETED || s.status == DownloadStatus.FAILED) break
                Thread.sleep(100)
            }
            return OfflineDownloads.store.get("d1")!! to parallel.get()
        } finally { engine.shutdown(); srv.stop(0) }
    }

    @Test fun bigDirectDownloadUsesSeveralConnections() {
        val (done, parallel) = run("split-ok", refuseParts = false)
        assertEquals(DownloadStatus.COMPLETED, done.status)
        assertArrayEquals(bytes, File(done.filePath!!).readBytes())
        assertTrue("parallel connections: $parallel", parallel >= Segments.CONNECTIONS)
        assertTrue(File(done.filePath!!).parentFile.listFiles()!!.none { it.name.startsWith("download.") })
    }

    @Test fun hostRefusingPartsFallsBackToOneConnection() {
        val (done, _) = run("split-refused", refuseParts = true)
        assertEquals(DownloadStatus.COMPLETED, done.status)
        assertArrayEquals(bytes, File(done.filePath!!).readBytes())
        assertNull(done.error)
    }

    @Test fun segmentsPlanCoversTheFileAndResumes() {
        val s = Segments.plan(10, 4)
        assertEquals(listOf(0L to 1L, 2L to 3L, 4L to 5L, 6L to 9L), s.ranges.map { it.start to it.end })
        s.ranges[0].done = 2; s.ranges[3].done = 1
        val f = File.createTempFile("seg", ".json")
        s.save(f)
        val back = Segments.load(f, 10)!!
        assertEquals(3L, back.doneBytes)
        assertEquals(7L, back.ranges[3].next)
        assertNull(Segments.load(f, 11)) // another file size: start over
    }
}

class SlotsTest {
    @Test fun slowDownloadsFreeExtraSlotsUpToTwo() {
        val now = 1_000_000L
        val s = app.kinostash.android.downloads.Slots
        assertEquals(2, s.count(2, emptyList(), now))
        assertEquals(2, s.count(2, listOf(now - 10_000), now)) // slow only briefly
        assertEquals(3, s.count(2, listOf(now - s.SLOW_FOR_MS), now))
        assertEquals(4, s.count(2, List(3) { now - 200_000 }, now))
    }
}

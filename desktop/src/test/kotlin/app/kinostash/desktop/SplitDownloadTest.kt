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
    private fun server(maxParallel: AtomicInteger, refuseParts: Boolean = false, slowFirst: Boolean = false, requests: AtomicInteger = AtomicInteger(), busyFor: AtomicInteger = AtomicInteger()): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newFixedThreadPool(8)
            val now = AtomicInteger()
            createContext("/video.mkv") { ex ->
                requests.incrementAndGet()
                val n = now.incrementAndGet(); maxParallel.accumulateAndGet(n, ::maxOf)
                try {
                    val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                    val from = range?.substringBefore('-')?.toInt() ?: 0
                    val to = range?.substringAfter('-')?.takeIf { it.isNotEmpty() }?.toInt() ?: (bytes.size - 1)
                    // busyFor: the next few part requests get "busy" (503), then everything's served again.
                    if (range != null && range != "0-0" && busyFor.getAndDecrement() > 0) {
                        ex.sendResponseHeaders(503, -1); ex.close(); return@createContext
                    }
                    if (refuseParts && range != null && range != "0-0" && range.substringAfter('-').isNotEmpty()) {
                        ex.sendResponseHeaders(503, -1); ex.close(); return@createContext
                    }
                    val length = to - from + 1
                    if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
                    ex.sendResponseHeaders(if (range != null) 206 else 200, length.toLong())
                    // slowFirst: the connection for the start of the file crawls (one slow connection out of several).
                    val pause = if (slowFirst && from == 0 && to > 0) 400L else 5L
                    // Written straight from [bytes] in 1 MB slices. Copying or boxing the body per request used
                    // hundreds of MB, and on a small test heap the server ran out of memory mid-body, left the
                    // response short and the connection open, and the download waited for bytes that never came.
                    try {
                        ex.responseBody.use { out ->
                            var at = from
                            while (at <= to) {
                                val n = minOf(1 shl 20, to + 1 - at)
                                out.write(bytes, at, n); at += n
                                Thread.sleep(pause)
                            }
                        }
                    } catch (_: java.io.IOException) {
                        // The client hung up early, as it does when another connection takes over part of a range.
                    }
                } finally { now.decrementAndGet() }
            }
            start()
        }

    private class Engine : DownloadEngine() {
        override fun networkAllowed() = true
        override fun onIdle() = false
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) {}
    }

    private fun run(name: String, refuseParts: Boolean, slowFirst: Boolean = false, requests: AtomicInteger = AtomicInteger(), busyFor: AtomicInteger = AtomicInteger()): Pair<DownloadItem, Int> {
        val parallel = AtomicInteger()
        val srv = server(parallel, refuseParts, slowFirst, requests, busyFor)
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
            val last = OfflineDownloads.store.get("d1")!!
            if (last.status != DownloadStatus.COMPLETED && last.status != DownloadStatus.FAILED) throw AssertionError(stuckReport(last, requests))
            return last to parallel.get()
        } finally { kotlinx.coroutines.runBlocking { engine.standDown() }; srv.stop(0) }
    }

    /** Why a download didn't finish in time: where it got to, and what each download and server thread was doing. */
    private fun stuckReport(d: DownloadItem, requests: AtomicInteger): String {
        val threads = Thread.getAllStackTraces().filter { (_, st) ->
            st.any { f -> f.className.startsWith("app.kinostash") || f.className.contains("okhttp3") || f.className.contains("httpserver") }
        }.entries.joinToString("\n") { (t, st) ->
            "  ${t.name} ${t.state}:\n" + st.take(12).joinToString("\n") { "      at $it" }
        }
        return "still ${d.status} after 60 s: ${d.bytesDone}/${d.bytesTotal} bytes, error ${d.error}, ${requests.get()} requests\n$threads"
    }

    @Test fun bigDirectDownloadUsesSeveralConnections() {
        val (done, parallel) = run("split-ok", refuseParts = false)
        assertEquals("status (error: ${done.error})", DownloadStatus.COMPLETED, done.status)
        assertArrayEquals(bytes, File(done.filePath!!).readBytes())
        assertTrue("parallel connections: $parallel", parallel >= Segments.CONNECTIONS)
        assertTrue(File(done.filePath!!).parentFile.listFiles()!!.none { it.name.startsWith("download.") })
    }

    @Test fun slowConnectionGetsHelpAndTheFileIsIntact() {
        val requests = AtomicInteger()
        val started = System.currentTimeMillis()
        val (done, _) = run("split-steal", refuseParts = false, slowFirst = true, requests = requests)
        assertEquals("status (error: ${done.error})", DownloadStatus.COMPLETED, done.status)
        assertArrayEquals(bytes, File(done.filePath!!).readBytes())
        // Probe + 4 parts, plus at least one extra connection that took over half of the slow part.
        assertTrue("requests: ${requests.get()}", requests.get() > 1 + Segments.CONNECTIONS)
        // Alone, the slow part would take about 4 s (10 MB at 400 ms each).
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 3_800)
    }

    @Test fun hostRefusingPartsFallsBackToOneConnection() {
        val (done, _) = run("split-refused", refuseParts = true)
        assertEquals("status (error: ${done.error})", DownloadStatus.COMPLETED, done.status)
        assertArrayEquals(bytes, File(done.filePath!!).readBytes())
        assertNull(done.error)
    }

    /** A host that's briefly busy (a few 503s) keeps several connections and the file comes out whole. */
    @Test fun briefBusyHostKeepsTheSplitDownload() {
        val (done, parallel) = run("split-busy", refuseParts = false, busyFor = AtomicInteger(3))
        assertEquals("status (error: ${done.error})", DownloadStatus.COMPLETED, done.status)
        assertArrayEquals(bytes, File(done.filePath!!).readBytes())
        assertTrue("still used several connections ($parallel)", parallel > 1)
    }

    /** The finished file can't be moved into place (on Windows: something has it open). It isn't downloaded again for that. */
    @Test fun aFileThatCantBeSavedYetIsntDownloadedAgain() {
        val requests = AtomicInteger()
        val srv = server(AtomicInteger(), requests = requests)
        val engine = Engine()
        try {
            Core.init(TestPlatform("split-locked")); OfflineDownloads.init()
            val inTheWay = File(OfflineDownloads.itemDir("d1"), "Film · 1.mkv").apply { mkdirs(); File(this, "x").writeText("x") }
            OfflineDownloads.store.add(DownloadItem("d1", "Film", "", null, "movie", "tt1", "tt1", "http://127.0.0.1:${srv.address.port}/video.mkv", null, null, "Film · 1.mkv"))
            fun until(what: String, ok: (DownloadItem) -> Boolean) {
                val end = System.currentTimeMillis() + 30_000
                while (!ok(OfflineDownloads.store.get("d1")!!)) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what ${OfflineDownloads.store.get("d1")}"); Thread.sleep(50) }
            }
            engine.ensureRunning()
            until("can't save it") { it.error == "Retrying… (Couldn't save file)" }
            assertEquals("all of it is there", bytes.size.toLong(), OfflineDownloads.store.get("d1")!!.bytesDone)
            val before = requests.get()
            inTheWay.deleteRecursively()
            // Asked to go on: right away, not in ten seconds.
            val t = System.currentTimeMillis()
            OfflineDownloads.pause("d1"); OfflineDownloads.resume("d1")
            until("saved") { it.status == DownloadStatus.COMPLETED }
            assertTrue("took ${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 5_000)
            assertEquals("only a look at the file's size", before + 1, requests.get())
            val done = OfflineDownloads.store.get("d1")!!
            assertArrayEquals(bytes, File(done.filePath!!).readBytes())
            assertEquals(1, OfflineDownloads.itemDir("d1").listFiles()!!.count { it.extension != "vtt" && it.isFile })
        } finally { kotlinx.coroutines.runBlocking { engine.standDown() }; srv.stop(0) }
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
    @Test fun finishedConnectionTakesOverHalfOfTheSlowestPart() {
        val mb = 1024L * 1024
        val s = Segments.plan(400 * mb, 4)
        s.ranges[0].done = s.ranges[0].size; s.ranges[1].done = s.ranges[1].size
        s.ranges[2].done = s.ranges[2].size - 4 * mb // nearly done: not worth splitting
        val slow = s.ranges[3]; slow.done = 10 * mb
        val taken = s.steal()!!
        assertEquals(slow.end + 1, taken.start)
        assertEquals(400 * mb - 1, taken.end)
        assertEquals(slow.size - slow.done, taken.size) // split evenly
        // Saved and loaded, the parts still cover the file in order.
        val f = java.io.File.createTempFile("seg", ".json"); s.save(f)
        val back = Segments.load(f, 400 * mb)!!
        assertEquals(5, back.ranges.size); assertEquals(s.doneBytes, back.doneBytes)
        // Nothing big enough left: no more splitting.
        s.ranges.forEach { it.done = it.size - mb }
        assertNull(s.steal())
    }

    @Test fun slowDownloadsFreeExtraSlotsUpToTwo() {
        val now = 1_000_000L
        val s = app.kinostash.android.downloads.Slots
        assertEquals(2, s.count(2, emptyList(), now))
        assertEquals(2, s.count(2, listOf(now - 10_000), now)) // slow only briefly
        assertEquals(3, s.count(2, listOf(now - s.SLOW_FOR_MS), now))
        assertEquals(4, s.count(2, List(3) { now - 200_000 }, now))
    }
}

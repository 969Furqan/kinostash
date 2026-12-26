package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeServer
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadRepairs
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Segments
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.server.StreamingServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** The streaming server hands on whatever comes in: what a download is in the end is up to the downloader. */
class TorrentRightTest {
    private val mb = 1 shl 20
    private val hash = "ab".repeat(20)
    private val before = Random(1).nextBytes(3 * mb + 1234)
    /** What the people who share it send that's wrong: this share of the blocks, and always these (with something else in them). */
    @Volatile private var wrong = 0.0
    @Volatile private var always = emptySet<Int>()
    @Volatile private var pause = 0L
    private val sent = AtomicLong()
    private var film = ByteArray(0)
    private val toasts = CopyOnWriteArrayList<String>()

    private class Engine : DownloadEngine() {
        @Volatile var allowed = true
        override fun networkAllowed() = allowed
        override fun onIdle() = false
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) {}
    }
    private var engine = Engine()

    /** The streaming server, as far as a download needs it. */
    private val server = ServerSocket(0).also { s ->
        thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { c.use(::answer) } } } }
    }
    private fun answer(c: Socket) {
        val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        while (true) {
            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
            val head = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            head["content-length"]?.toInt()?.let { n -> repeat(n) { input.read() } }
            val out = c.getOutputStream(); val file = Regex("/$hash/(\\d+)\\?").find(path)?.groupValues?.get(1)?.toInt()
            if (file == null) { out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".toByteArray()); continue }
            val b = if (file == 0) before else film
            val (a, z) = head["range"]!!.removePrefix("bytes=").split('-').let { it[0].toInt() to (it[1].toIntOrNull() ?: (b.size - 1)) }
            out.write("HTTP/1.1 206 OK\r\nContent-Range: bytes $a-$z/${b.size}\r\nContent-Length: ${z - a + 1}\r\nContent-Type: video/x-matroska\r\n\r\n".toByteArray())
            var at = a; val r = Random(System.nanoTime())
            while (at <= z) {
                val n = minOf(16384 - at % 16384, z + 1 - at)
                val some = if (file == 1 && at / 16384 in always) ByteArray(n) { 7 } else if (z > 0 && r.nextDouble() < wrong) r.nextBytes(n) else b.copyOfRange(at, at + n)
                out.write(some); at += n; sent.addAndGet(n.toLong())
                if (pause > 0) Thread.sleep(pause)
            }
        }
    }

    private fun begin(name: String, size: Int, piece: Int = mb, checksums: Boolean = true) {
        film = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + Random(2).nextBytes(size - 4)
        val p = object : TestPlatform("right-$name") {
            override fun toast(message: String, long: Boolean) { toasts += message }
            override fun startDownloads() = engine.ensureRunning()
        }
        Core.init(p); OfflineDownloads.init(); ServerUrls.base = "http://127.0.0.1:${server.localPort}"
        val torrent = File(p.filesDir, "torrent").apply { writeBytes(MendingTest.torrent(piece, before, film)) }
        Core.server = object : StreamingServer by FakeServer() { override fun torrentFile(infoHash: String) = torrent.takeIf { checksums && infoHash == hash } }
    }
    @After fun end() { runBlocking { engine.standDown() }; runCatching { server.close() }; ServerUrls.base = ServerUrls.BASE_URL }

    private fun add(status: DownloadStatus = DownloadStatus.QUEUED) = DownloadItem("d", "Film", "", null, "movie", "tt1", "tt1", "http://127.0.0.1:11470/$hash/1", hash, 1, "Film.mkv", status = status).also { OfflineDownloads.store.add(it); engine.ensureRunning() }
    private fun now() = OfflineDownloads.store.get("d")!!
    private fun until(what: String, seconds: Int = 40, ok: () -> Boolean) { val end = System.nanoTime() + seconds * 1_000_000_000L; while (!ok()) { assertTrue("Never: $what (${now()}, $toasts)", System.nanoTime() < end); Thread.sleep(20) } }
    private fun isRight() = assertArrayEquals(film, File(now().filePath!!).readBytes())

    @Test fun overSeveralConnections() {
        begin("several", 44 * mb + 777); wrong = 0.03; add()
        val said = HashSet<String>()
        until("it's here") { said += DownloadStatusText.tag(now()).first; now().status == DownloadStatus.COMPLETED }
        isRight(); assertEquals(0, now().damaged); assertNull(now().error)
        val files = File(now().filePath!!).parentFile.listFiles()!!.map { it.name }.toSet()
        assertEquals("only the film and its checksums stay", setOf("Film.mkv", "checksums"), files)
        println("RESULT ${sent.get() / mb} MB sent for a film of ${film.size / mb} with 3% of it wrong; it said $said")
        // It isn't compared again when it's played.
        OfflineDownloads.compareOnce("d"); Thread.sleep(1_500); assertTrue("$toasts", toasts.isEmpty())
    }

    @Test fun overOne() { begin("one", 20 * mb + 5, piece = 4 * mb); wrong = 0.02; add(); until("it's here") { now().status == DownloadStatus.COMPLETED }; isRight() }

    @Test fun pausedAndGoneOnWith() {
        begin("paused", 42 * mb); wrong = 0.02; pause = 2; add()
        until("a third of it") { now().bytesDone > 14 * mb }
        OfflineDownloads.pause("d"); Thread.sleep(2_500); assertEquals("a pause stays one", DownloadStatus.PAUSED, now().status)
        val notes = File(OfflineDownloads.itemDir("d"), "download.segments"); val compared = Segments.load(notes, film.size.toLong())!!.right.cardinality()
        assertTrue("$compared pieces are known to be right", compared > 5)
        // The app is closed and opened again.
        runBlocking { engine.standDown() }; engine = Engine(); pause = 0
        OfflineDownloads.resume("d"); until("it's here") { now().status == DownloadStatus.COMPLETED }; isRight()
    }

    @Test fun withoutItsChecksums() {
        begin("without", 40 * mb, checksums = false); add(); val t = System.nanoTime()
        until("it's here") { now().status == DownloadStatus.COMPLETED }; isRight(); assertTrue((System.nanoTime() - t) / 1_000_000_000 < 12)
    }

    /** One from before: damaged, and nobody has noticed until it's played. */
    @Test fun aFinishedOne() {
        begin("finished", 40 * mb + 9, piece = 2 * mb); val file = File(OfflineDownloads.itemDir("d"), "Film.mkv").apply { parentFile.mkdirs() }
        file.writeBytes(film.copyOf().also { b -> Random(9).nextBytes(16384).copyInto(b, 30 * 16384); Random(9).nextBytes(40_000).copyInto(b, 21 * mb) })
        add(DownloadStatus.COMPLETED); OfflineDownloads.store.update("d") { it.copy(filePath = file.path, bytesDone = file.length(), bytesTotal = file.length()) }
        OfflineDownloads.foundDamage("d"); assertTrue(now().repair)
        until("it's repaired") { !now().repair }
        isRight(); assertEquals(DownloadRepairs.AS_SHARED, now().damaged); assertEquals(DownloadStatus.COMPLETED, now().status)
        until("it says so") { toasts.isNotEmpty() }; assertEquals(listOf("\"Film\" is repaired: 2 damaged parts fetched again."), toasts.toList())
        assertTrue("only what was damaged: ${sent.get() / mb} MB", sent.get() < 12L * mb)
        // Found again: then it's the release.
        OfflineDownloads.foundDamage("d"); assertFalse(now().repair)
    }

    /** VLC doesn't say when something's wrong: an old one is compared once when it's played, and only spoken of when it was worth it. */
    @Test fun comparedInTheBackground() {
        begin("quiet", 34 * mb); val file = File(OfflineDownloads.itemDir("d"), "Film.mkv").apply { parentFile.mkdirs(); writeBytes(film) }
        add(DownloadStatus.COMPLETED); OfflineDownloads.store.update("d") { it.copy(filePath = file.path) }
        // (Without Wi-Fi, say: there's no hurry, the next time it's played will do.)
        engine.allowed = false; OfflineDownloads.compareOnce("d"); Thread.sleep(2_500); engine.allowed = true; engine.ensureRunning(); Thread.sleep(2_500); assertEquals(0, now().damaged)
        OfflineDownloads.compareOnce("d"); until("it's compared") { now().damaged == DownloadRepairs.AS_SHARED }; assertTrue(toasts.isEmpty()); assertTrue(File(file.parentFile, "checksums").exists())
        OfflineDownloads.store.update("d") { it.copy(damaged = 0) }; File(file.parentFile, "checksums").delete(); java.io.RandomAccessFile(file, "rw").use { it.seek(20L * mb); it.write(ByteArray(30_000)) }
        OfflineDownloads.compareOnce("d"); until("it's put right") { now().damaged == DownloadRepairs.AS_SHARED }; isRight(); assertEquals(1, toasts.size)
    }

    /** One part of it is wrong whoever sends it: it's here all the same, and says so; and later it can be repaired. */
    @Test fun nobodyHasItRight() {
        begin("nobody", 36 * mb); always = setOf(500); add()
        until("it's here") { now().status == DownloadStatus.COMPLETED }
        assertEquals(1, now().damaged); assertEquals("Part of it is damaged", DownloadStatusText.damage(now())); assertTrue("damaged" in DownloadStatusText.detail(now()))
        always = emptySet(); OfflineDownloads.repair("d"); until("repaired") { !now().repair }; isRight(); assertNull(DownloadStatusText.damage(now()))
    }
}

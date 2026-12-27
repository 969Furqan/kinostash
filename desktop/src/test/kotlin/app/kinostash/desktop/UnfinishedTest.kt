package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.SpeedLimit
import app.kinostash.android.downloads.Unfinished
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** A download that's watched before it's finished: from what's there of it, the rest where you are, and nothing twice. */
class UnfinishedTest {
    private val mb = 1L shl 20

    /** What a film has at each place: nothing alike anywhere. */
    private object Film {
        private val block = Random(3).nextBytes(1 shl 20)
        fun fill(b: ByteArray, n: Int, at: Long) { for (i in 0 until n) { val p = at + i; b[i] = (block[(p and 0xFFFFF).toInt()] + (p shr 20) * 31).toByte() } }
    }

    /** Has a film of [size], for [each] MB a second on every connection, [all] MB a second together; counts what it sends. */
    private inner class Host(val size: Long, var each: Double = 1000.0, var all: Double = 1000.0, var latency: Long = 0, val parts: Boolean = true, val most: Int = 99) : AutoCloseable {
        private val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val sent = AtomicLong(); val asked = CopyOnWriteArrayList<String>(); val open = AtomicInteger(); @Volatile var down = false
        private val sockets = CopyOnWriteArrayList<Socket>()
        private val lock = Any(); private var free = System.nanoTime()
        val url get() = "http://127.0.0.1:${s.localPort}/film.mkv"
        /** Another speed than [each] for what's asked for from there on. */
        @Volatile var slower: (from: Long) -> Double? = { null }
        init { thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; if (down) { c.close(); continue }; sockets += c; c.sendBufferSize = 32 * 1024; thread(isDaemon = true) { c.use { runCatching { while (serve(c)) Unit } }; sockets -= c } } } }
        private fun line(c: Socket): String? { val b = StringBuilder(); while (true) { val x = c.getInputStream().read(); if (x < 0) return null; if (x == 10) return b.toString().trim(); b.append(x.toChar()) } }
        private fun serve(c: Socket): Boolean {
            val first = line(c) ?: return false; var range: String? = null
            while (true) { val l = line(c) ?: return false; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter("bytes=") }
            asked += range ?: "all"; if (latency > 0) Thread.sleep(latency)
            val out = c.getOutputStream()
            if (open.incrementAndGet() > most && range != "0-0") { open.decrementAndGet(); out.write("HTTP/1.1 429 Slow down\r\nContent-Length: 0\r\n\r\n".toByteArray()); return true }
            try {
                val from = if (parts) range?.substringBefore('-')?.toLongOrNull() ?: 0 else 0; val to = if (parts) range?.substringAfter('-')?.toLongOrNull() ?: (size - 1) else size - 1
                out.write(((if (parts && range != null) "HTTP/1.1 206 Part\r\nContent-Range: bytes $from-$to/$size\r\n" else "HTTP/1.1 200 OK\r\n") + "Content-Type: video/x-matroska\r\nContent-Length: ${to - from + 1}\r\n\r\n").toByteArray())
                if (first.startsWith("HEAD")) return true
                val b = ByteArray(32 * 1024); var at = from; val t0 = System.nanoTime(); val each = slower(from) ?: each
                while (at <= to) {
                    val n = minOf(b.size.toLong(), to - at + 1).toInt(); Film.fill(b, n, at)
                    val turn = synchronized(lock) { val now = System.nanoTime(); free = maxOf(free, now - 20_000_000) + (n / all * 1000).toLong(); free }
                    val due = maxOf(turn, t0 + ((at - from + n) / each * 1000).toLong()); val wait = (due - System.nanoTime()) / 1_000_000; if (wait > 0) Thread.sleep(wait)
                    out.write(b, 0, n); at += n; sent.addAndGet(n.toLong())
                }
                out.flush(); return true
            } finally { open.decrementAndGet() }
        }
        /** Nobody gets through any more, and what's open breaks off. */
        fun goAway() { down = true; sockets.forEach { runCatching { it.close() } } }
        override fun close() { runCatching { s.close() }; sockets.forEach { runCatching { it.close() } } }
    }

    private class Engine : DownloadEngine() {
        @Volatile var network = true; val told = CopyOnWriteArrayList<String>()
        override fun networkAllowed() = network
        override fun onIdle() = false
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) { told += item.id }
    }
    private val engine = Engine(); private val hosts = ArrayList<Host>()
    /** (Another one in each test: what's known about one stays known.) */
    private var a = ""
    private fun begin(name: String) { a = "a$name"; Core.init(TestPlatform("unfinished-$name")); OfflineDownloads.init(); engine.ensureRunning() }
    private fun host(size: Long, each: Double = 1000.0, all: Double = 1000.0, latency: Long = 0, parts: Boolean = true, most: Int = 99) = Host(size, each, all, latency, parts, most).also { hosts += it }
    @After fun end() { players.forEach { Unfinished.watch(it, null); OfflineDownloads.setStreaming(it, false) }; runBlocking { engine.standDown() }; hosts.forEach { it.close() }; SpeedLimit.bytesPerSec = 0; Core.platform.downloadsDir.deleteRecursively() }

    private fun add(id: String, h: Host, status: DownloadStatus = DownloadStatus.QUEUED) = DownloadItem(id, "Film $id", "", null, "movie", "tt$id", "tt$id", h.url, null, null, "Film.mkv", status = status).also { OfflineDownloads.store.add(it) }
    private fun now(id: String) = OfflineDownloads.store.get(id)!!
    private fun until(what: String, seconds: Int = 30, ok: () -> Boolean): Long {
        val t = System.nanoTime(); while (!ok()) { if (System.nanoTime() - t > seconds * 1_000_000_000L) throw AssertionError("Never: $what; ${OfflineDownloads.store.items.value.map { "${it.id} ${it.status} ${it.bytesDone / mb} MB ${it.error}" }}"); Thread.sleep(10) }; return (System.nanoTime() - t) / 1_000_000
    }

    private val players = ArrayList<Any>()
    /** Opens [id] as the players do. */
    private fun play(id: String): String {
        val me = Any().also { players += it }; val d = Unfinished.of(PlayRequest(null, "Film", "movie", "tt$id", "tt$id", "Film", null, null, downloadId = id))!!
        Unfinished.watch(me, d); OfflineDownloads.setStreaming(me, true); return Unfinished.address(d)
    }
    private fun close() { players.forEach { Unfinished.watch(it, null); OfflineDownloads.setStreaming(it, false) }; players.clear() }

    private class Read(val first: Long, val longest: Long, val got: Long)
    /** Reads [n] bytes from [from] on, at [rate] MB a second at most, and looks at each of them. How long it took to the first one, and the longest wait after that. */
    private fun read(at: String, from: Long, n: Long, rate: Double = 1000.0): Read {
        val t0 = System.nanoTime(); val c = URL(at).openConnection() as HttpURLConnection; c.setRequestProperty("Range", "bytes=$from-"); c.connectTimeout = 2_000; c.readTimeout = 30_000
        try {
            val i = c.inputStream; assertEquals(206, c.responseCode); assertTrue(c.getHeaderField("Content-Range"), c.getHeaderField("Content-Range").startsWith("bytes $from-"))
            val b = ByteArray(64 * 1024); val want = ByteArray(b.size); var got = 0L; var first = -1L; var longest = 0L; var last = t0
            while (got < n) {
                val r = i.read(b, 0, minOf(b.size.toLong(), n - got).toInt()); if (r < 0) break
                val t = System.nanoTime(); if (first < 0) first = (t - t0) / 1_000_000 else longest = maxOf(longest, (t - last) / 1_000_000)
                Film.fill(want, r, from + got); if ((0 until r).any { b[it] != want[it] }) throw AssertionError("wrong at ${from + got}")
                got += r; val ahead = got / rate * 1000 - (System.nanoTime() - t0); if (ahead > 0) Thread.sleep((ahead / 1_000_000).toLong()); last = System.nanoTime()
            }
            return Read(first, longest, got)
        } finally { c.disconnect() }
    }
    private fun File.isFilm(size: Long): Boolean = length() == size && inputStream().buffered().use { i ->
        val b = ByteArray(1 shl 16); val want = ByteArray(1 shl 16); var at = 0L
        while (true) { val r = i.read(b); if (r < 0) break; Film.fill(want, r, at); if ((0 until r).any { b[it] != want[it] }) return false; at += r }; true
    }

    /** It's in the middle of coming in when you open it: everything you see is right, the host sends hardly anything twice, and at the end the download is complete. */
    @Test fun fromStartToEnd() {
        begin("all"); val size = 120 * mb + 12_345; val h = host(size, each = 8.0, all = 30.0, latency = 60); add(a, h)
        until("a third") { now(a).bytesDone > size / 3 }
        val r = read(play(a), 0, size); assertEquals(size, r.got)
        assertTrue("begins at once: ${r.first} ms", r.first < 300); assertTrue("never waits long: ${r.longest} ms", r.longest < 1_500)
        until("it's done") { now(a).status == DownloadStatus.COMPLETED }
        assertTrue(File(now(a).filePath!!).isFilm(size))
        println("RESULT all of it: first ${r.first} ms, longest wait ${r.longest} ms, sent ${h.sent.get() * 100 / size}% in ${h.asked.size} requests")
        assertTrue("sent ${h.sent.get() / mb} MB for ${size / mb}", h.sent.get() < size * 107 / 100)
        assertEquals("whoever watches it isn't told that they can", emptyList<String>(), engine.told)
    }

    /** As a player begins: the start, the end, where you left off; then you jump. */
    @Test fun aPlayersWay() {
        begin("jumps"); val size = 200 * mb; val h = host(size, each = 5.0, all = 20.0, latency = 80); add(a, h)
        until("some of it") { now(a).bytesDone > 20 * mb }
        val at = play(a); val times = ArrayList<Long>()
        times += read(at, 0, 200_000).first; times += read(at, size - 300_000, 300_000).first
        for (share in listOf(0.4, 0.7, 0.1, 0.93, 0.41)) { val r = read(at, (size * share).toLong(), 6 * mb, rate = 4.0); times += r.first; assertTrue("at $share: waits ${r.longest} ms", r.longest < 1_200) }
        println("RESULT jumps: first bytes after $times ms; sent ${h.sent.get() / mb} MB for ${now(a).bytesDone / mb}")
        assertTrue("$times", times.all { it < 900 })
        assertTrue("sent ${h.sent.get() / mb} MB for ${now(a).bytesDone / mb}", h.sent.get() < now(a).bytesDone + 14 * mb)
        close(); until("the rest comes in", 40) { now(a).status == DownloadStatus.COMPLETED }; assertTrue(File(now(a).filePath!!).isFilm(size))
    }

    /** Opened in the last moments, when most of its connections have nothing left to do: the rest still comes in, and what you want to see first. A torrent as well as a link. */
    @Test fun openedInTheLastMoments() {
        for (torrent in listOf(true, false)) {
            begin("last-$torrent"); Core.server = app.kinostash.android.FakeServer(); val size = 40 * mb; val h = host(size, each = 6.0)
            // (One part of four comes in slowly. What's left of it when the others are done isn't worth sharing.)
            h.slower = { from -> if (from in size / 4 until size / 2) 2.0 else null }
            OfflineDownloads.store.add(DownloadItem(a, "Film", "", null, "movie", "tt$a", "tt$a", h.url, "ab".repeat(20).takeIf { torrent }, 0.takeIf { torrent }, "Film.mkv", status = DownloadStatus.QUEUED)); engine.ensureRunning()
            var left: List<app.kinostash.android.downloads.Segments.Range> = emptyList()
            until("nearly all of it") { left = if (now(a).bytesTotal > 0) Unfinished.incoming(a)?.seg?.ranges.orEmpty().filter { !it.complete } else emptyList(); left.size == 1 && left[0].taken }
            Thread.sleep(300); val at = left[0].next; assertTrue("${(left[0].end - at) / 1024} KB left", left[0].end - at > 2 * mb)
            val r = read(play(a), at + mb, 200_000); assertTrue("torrent $torrent: what you want to see waits ${r.first} ms", r.first < 2_500)
            until("all of it (torrent $torrent)", 12) { now(a).status == DownloadStatus.COMPLETED }; assertTrue(File(now(a).filePath!!).isFilm(size)); close()
        }
    }

    /** A line hardly faster than the film: all of it goes to where you are, so it doesn't stop. */
    @Test fun aSlowLine() {
        begin("slow"); val size = 100 * mb; val h = host(size, each = 2.0, all = 3.0, latency = 50); add(a, h)
        until("begun") { now(a).bytesDone > 3 * mb }
        val r = read(play(a), 40 * mb, 24 * mb, rate = 2.2)
        println("RESULT 2.2 of 3 MB/s: first ${r.first} ms, longest wait ${r.longest} ms"); assertTrue("${r.longest} ms", r.longest < 1_500)
    }

    /** Others are in line before it, and have the places; one you had paused goes on as long as you watch it. */
    @Test fun itGoesBeforeTheOthers() {
        begin("line"); OfflineDownloads.setMaxActive(1); val h = host(90 * mb, each = 3.0, all = 12.0); val other = host(300 * mb, each = 2.0)
        add("other", other); until("the other one runs") { now("other").status == DownloadStatus.DOWNLOADING && now("other").bytesDone > mb }
        add(a, h, DownloadStatus.PAUSED); Thread.sleep(1_200); assertEquals("nothing of it is there", 0, h.asked.size)
        val r = read(play(a), 30 * mb, 10 * mb); assertTrue("${r.first} ms", r.first < 2_500)
        until("the other one makes way") { now("other").status == DownloadStatus.QUEUED && now("other").error == DownloadEngine.STREAMING_NOTE }
        assertEquals(DownloadStatus.DOWNLOADING, now(a).status)
        close(); until("paused again") { now(a).status == DownloadStatus.PAUSED }; until("the other one goes on") { now("other").status == DownloadStatus.DOWNLOADING }
        until("what came in stays") { now(a).bytesDone >= 10 * mb }
        // Opened again: that's there at once.
        val again = read(play(a), 30 * mb, 10 * mb); assertTrue("${again.first} ms", again.first < 200)
    }

    /** Nobody watches it yet: it comes in from start to end, so that most of what's there can be watched without the rest. And no slower for that. */
    @Test fun theBeginningFirst() {
        begin("order"); val size = 600 * mb; val h = host(size, each = 12.0, all = 40.0, latency = 100); add(a, h); val t = System.nanoTime()
        val shares = listOf(200, 400).map { at -> until("$at MB") { now(a).bytesDone > at * mb }; val i = Unfinished.incoming(a)!!; (i.seg.there(0) * 100 / i.seg.doneBytes).toInt() }
        until("it's done") { now(a).status == DownloadStatus.COMPLETED }; val s = (System.nanoTime() - t) / 1e9
        println("RESULT from the beginning without a gap: $shares% of what was there; ${"%.1f".format(size / 1e6 / s)} of 40 MB/s, ${h.asked.size} requests, sent ${h.sent.get() * 100 / size}%")
        assertTrue("$shares%", shares[0] >= 50 && shares[1] >= 70); assertTrue("$s s", s < 19.0); assertTrue("${h.asked.size} requests", h.asked.size < 40)
        assertTrue(File(now(a).filePath!!).isFilm(size)); assertEquals(listOf(a), engine.told)
    }

    /** No internet: what's there plays, and it goes on by itself once that's back. */
    @Test fun withoutInternet() {
        begin("offline"); val size = 160 * mb; val h = host(size, each = 10.0, all = 40.0); add(a, h)
        until("some of it") { now(a).bytesDone > 60 * mb }; h.goAway(); until("it stops") { now(a).speed == 0L || now(a).status != DownloadStatus.DOWNLOADING }
        val there = Unfinished.incoming(a)!!.seg.there(0); assertTrue("${there / mb} MB from the start", there > 8 * mb)
        assertTrue(Unfinished.hasSome(now(a), 0f)); assertFalse("nothing near its end", Unfinished.hasSome(now(a), 0.9f))
        val at = play(a); val r = read(at, 0, there); assertEquals(there, r.got); assertTrue("${r.first} ms", r.first < 200)
        // Its end is there from the beginning: many files say there what's where in them.
        assertEquals(500_000, read(at, size - 500_000, 500_000).got)
        var more: Read? = null; val t = thread { more = read(at, there - mb, 3 * mb) }; Thread.sleep(1_500); assertNull("it waits", more)
        h.down = false; t.join(15_000); assertEquals(3 * mb, more!!.got)
    }

    /** VLC keeps several connections open: one reads on while another looks something up, and one only waits. */
    @Test fun severalConnections() {
        begin("several"); val size = 160 * mb; val h = host(size, each = 6.0, all = 24.0, latency = 40); add(a, h); until("begun") { now(a).bytesDone > 10 * mb }
        val at = play(a); val waits = (URL(at).openConnection() as HttpURLConnection).apply { setRequestProperty("Range", "bytes=0-") }; waits.inputStream.read()
        val problems = CopyOnWriteArrayList<Throwable>(); var film: Read? = null
        val reads = thread { runCatching { film = read(at, 50 * mb, 40 * mb, rate = 5.0) }.onFailure { problems += it } }
        val looks = thread { runCatching { repeat(8) { n -> Thread.sleep(500); assertEquals(200_000, read(at, size - (n + 2) * 3 * mb, 200_000).got) } }.onFailure { problems += it } }
        reads.join(); looks.join(); waits.disconnect(); assertEquals(emptyList<Throwable>(), problems)
        println("RESULT with others looking things up: first ${film!!.first} ms, longest wait ${film!!.longest} ms; sent ${h.sent.get() / mb} MB for ${Unfinished.incoming(a)!!.seg.doneBytes / mb}"); assertTrue("${film!!.longest} ms", film!!.longest < 1_500)
        // (Not what the list says: that's up to a second old.)
        val there = Unfinished.incoming(a)!!.seg.doneBytes; assertTrue("sent ${h.sent.get() / mb} MB for ${there / mb}", h.sent.get() < there + 16 * mb)
    }

    /** It's deleted, or paused in its notification, while you watch: the player is sent to where it's from. */
    @Test fun takenAwayMeanwhile() {
        begin("away"); val size = 100 * mb; val h = host(size, each = 1.0, all = 3.0); add(a, h); until("begun") { now(a).bytesDone > 4 * mb }
        val at = play(a); read(at, 0, mb); OfflineDownloads.pause(a)
        fun ask() = (URL(at).openConnection() as HttpURLConnection).run { instanceFollowRedirects = false; readTimeout = 10_000; setRequestProperty("Range", "bytes=${60 * mb}-"); runCatching { responseCode }.getOrDefault(-1) }
        until("it's sent elsewhere") { ask() == 302 }; assertEquals("it stays paused", DownloadStatus.PAUSED, now(a).status)
        OfflineDownloads.store.remove(a); assertEquals(404, ask())
    }

    /** On mobile data only the next minutes come in, and the rest once you're back on Wi-Fi. */
    @Test fun onMobileData() {
        begin("mobile"); val size = 400 * mb; val h = host(size, each = 20.0, all = 60.0); add(a, h); until("begun") { now(a).bytesDone > 2 * mb }
        engine.network = false; until("it waits for Wi-Fi") { now(a).status == DownloadStatus.WAITING_FOR_WIFI }
        Thread.sleep(1_500); val had = now(a).bytesDone; val at = play(a); assertEquals("(nothing of that is there)", 0L, Unfinished.incoming(a)!!.seg.there(285 * mb))
        read(at, 285 * mb, 5 * mb); Thread.sleep(4_000)
        // (110 minutes for 400 MB: five of them are 18 MB.)
        val more = now(a).bytesDone - had; println("RESULT on mobile data ${more / mb} MB came in for 5 watched"); assertTrue("${more / mb} MB", more in 15 * mb..45 * mb)
        close(); until("it waits again") { now(a).status == DownloadStatus.WAITING_FOR_WIFI }
    }

    /** The speed limit is for downloads. What you watch isn't held up by it, only what comes in long before you need it. */
    @Test fun withASpeedLimit() {
        begin("limit"); SpeedLimit.bytesPerSec = mb; val size = 300 * mb; val h = host(size, each = 10.0, all = 30.0); add(a, h); until("begun") { now(a).bytesDone > mb }
        val r = read(play(a), 100 * mb, 30 * mb, rate = 8.0); assertTrue("first ${r.first}, longest ${r.longest} ms", r.first < 1_500 && r.longest < 1_000)
    }

    /** A host that only sends whole files: then it's streamed from there, as any other copy. */
    @Test fun wholeFilesOnly() {
        begin("whole"); val size = 50 * mb; val h = host(size, parts = false); add(a, h, DownloadStatus.PAUSED)
        val c = URL(play(a)).openConnection() as HttpURLConnection; c.instanceFollowRedirects = false; c.readTimeout = 20_000; c.setRequestProperty("Range", "bytes=0-")
        assertEquals(302, c.responseCode); val to = c.getHeaderField("Location"); assertTrue(to, to.startsWith("http://127.0.0.1:")) // (from http to http, as not every player goes on from there to https)
        val b = ByteArray(1000); val want = ByteArray(1000); URL(to).openStream().use { java.io.DataInputStream(it).readFully(b) }; Film.fill(want, 1000, 0); assertTrue(b.contentEquals(want))
        assertNull("not like this again", Unfinished.of(PlayRequest(null, "Film", "movie", "tt$a", "tt$a", "Film", null, null, downloadId = a)))
    }

    /** A host that allows two connections: it goes on with those, instead of giving up what's there. */
    @Test fun aHostWithFewConnections() {
        begin("few"); val size = 80 * mb; val h = host(size, each = 6.0, most = 1); add(a, h, DownloadStatus.PAUSED)
        val r = read(play(a), 0, 30 * mb); println("RESULT one connection only: first ${r.first} ms, longest wait ${r.longest} ms, ${h.asked.size} requests"); assertEquals(30 * mb, r.got); assertTrue("${r.longest} ms", r.longest < 2_500)
        until("it's in the download") { now(a).bytesDone >= 30 * mb }
    }

    /** Which downloads it's for: the one you asked for, or the very copy you picked, as long as it isn't finished or failed. */
    @Test fun which() {
        begin("which"); val h = host(50 * mb); add(a, h, DownloadStatus.PAUSED)
        fun req(stream: StreamItem?, id: String? = null, path: String? = null) = Unfinished.of(PlayRequest(stream, "Film", "movie", "tt$a", "tt$a", "Film", null, null, filePath = path, downloadId = id))
        assertEquals(a, req(null, a)?.id); assertEquals(a, req(now(a).source)?.id); assertNull(req(null, a, "/x.mkv")); assertNull(req(now(a).source!!.copy(url = h.url + "2")))
        for (s in listOf(DownloadStatus.FAILED, DownloadStatus.COMPLETED)) { OfflineDownloads.store.update(a) { it.copy(status = s) }; assertNull("$s", req(null, a)) }
        OfflineDownloads.store.update(a) { it.copy(status = DownloadStatus.PAUSED) }; assertNotNull(req(null, a))
        Core.settings.player = app.kinostash.android.data.PlayerChoice.VLC; assertNull("another app gets its real address", req(null, a)); Core.settings.player = app.kinostash.android.data.PlayerChoice.BUILT_IN
        // Nobody else on this device can read it.
        assertEquals(404, (URL(Unfinished.address(now(a)).replace(Regex("/[0-9a-f]{32}/"), "/${"0".repeat(32)}/")).openConnection() as HttpURLConnection).responseCode)
    }
}

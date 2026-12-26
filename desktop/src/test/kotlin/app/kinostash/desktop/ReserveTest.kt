package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.KeptFilm
import app.kinostash.android.player.Pieces
import app.kinostash.android.player.Reserve
import app.kinostash.android.player.Spans
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** A film that streams is loaded ahead and kept while it's watched. */
class ReserveTest {
    private companion object {
        const val mb = 1 shl 20
        const val SIZE = 120 * mb
        /** What's in the film at each place (worked out, not kept: a hundred megabytes for each test would be a bit much). */
        val block = Random(3).nextBytes(mb)
        fun at(p: Int): Byte = if (p < 4) byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())[p] else (block[p and 0xFFFFF] + (p shr 20) * 31).toByte()
        fun fill(b: ByteArray, n: Int, from: Int) { for (i in 0 until n) b[i] = at(from + i) }
    }
    private val hosts = CopyOnWriteArrayList<Host>()
    private val players = CopyOnWriteArrayList<Any>()

    /** Where the film is: it takes a while to answer, and sends no faster than its line allows. */
    private inner class Host(@Volatile var perSecond: Double = 200.0, @Volatile var latency: Long = 0, val content: ByteArray? = null, val ranges: Boolean = true, val length: Boolean = true) : AutoCloseable {
        private val s = ServerSocket(0); private val open = CopyOnWriteArrayList<Socket>()
        val asked = CopyOnWriteArrayList<String>(); val sent = AtomicLong(); val now = AtomicInteger()
        @Volatile var code = 0; @Volatile var away = false; @Volatile var silent = false
        val url get() = "http://127.0.0.1:${s.localPort}/film.mkv"
        init { hosts += this; thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; open += c; thread(isDaemon = true) { runCatching { c.use(::answer) } } } } }
        private fun answer(c: Socket) {
            val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1); val out = c.getOutputStream()
            while (true) {
                input.readLine() ?: return
                val size = content?.size ?: SIZE; val head = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                if (away) return
                val range = head["range"]?.takeIf { ranges }; asked += range ?: "all"
                Thread.sleep(latency)
                if (code != 0) { out.write("HTTP/1.1 $code No\r\nContent-Length: 0\r\n\r\n".toByteArray()); continue }
                val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0; val to = range?.substringAfter('-')?.toIntOrNull() ?: (size - 1)
                out.write((if (range != null) "HTTP/1.1 206 OK\r\nContent-Range: bytes $from-$to/$size\r\n" else "HTTP/1.1 200 OK\r\n").toByteArray())
                out.write((if (length) "Content-Length: ${to - from + 1}\r\n\r\n" else "Connection: close\r\n\r\n").toByteArray())
                now.incrementAndGet()
                try {
                    var at = from; val t0 = System.nanoTime(); val began = at; val b = ByteArray(32 * 1024)
                    while (at <= to) {
                        while (silent) Thread.sleep(20)
                        if (away) return
                        val n = minOf(32 * 1024, to + 1 - at); if (content != null) content.copyInto(b, 0, at, at + n) else fill(b, n, at); out.write(b, 0, n); at += n; sent.addAndGet(n.toLong())
                        val due = (at - began) / (perSecond * mb) * 1e9 - (System.nanoTime() - t0); if (due > 1e6) Thread.sleep((due / 1e6).toLong())
                    }
                } finally { now.decrementAndGet() }
                if (!length) return
            }
        }
        fun goAway() { away = true; open.forEach { runCatching { it.close() } }; open.clear() }
        override fun close() { runCatching { s.close() }; open.forEach { runCatching { it.close() } } }
    }

    private inner class Player(host: Host, seconds: Int = 120, name: String? = "film.mkv") {
        @Volatile var loads = true
        val watched = object : Reserve.Watched { override val lengthMs = seconds * 1000L; override val loads get() = this@Player.loads }
        val address = Reserve.address(this, host.url, name, watched).also { players += this }
        /** Reads [n] bytes from [from] on, and says how long the first of them took (ms), and the longest wait after that. */
        fun read(from: Int, n: Int, perSecond: Double = 1000.0): Pair<Long, Long> {
            val c = URL(address).openConnection() as HttpURLConnection; c.setRequestProperty("Range", "bytes=$from-"); c.connectTimeout = 2_000; c.readTimeout = 20_000
            val t0 = System.nanoTime(); var first = -1L; var longest = 0L; var last = t0; var at = from; val b = ByteArray(64 * 1024)
            assertEquals(206, c.responseCode); assertEquals("bytes $from-${SIZE - 1}/$SIZE", c.getHeaderField("Content-Range"))
            c.inputStream.use { i ->
                while (at < from + n) {
                    val k = i.read(b, 0, minOf(b.size, from + n - at)); if (k < 0) throw java.io.EOFException("at ${at - from}")
                    val now = System.nanoTime(); if (first < 0) first = (now - t0) / 1_000_000 else longest = maxOf(longest, (now - last) / 1_000_000)
                    for (x in 0 until k step 997) assertEquals("at ${at + x}", at(at + x), b[x])
                    at += k; val due = (at - from) / (perSecond * mb) * 1e9 - (System.nanoTime() - t0); if (due > 1e6) Thread.sleep((due / 1e6).toLong())
                    last = System.nanoTime()
                }
            }
            return first to longest
        }
        fun here(share: Float = 0f) = (Reserve.upTo(this, share)!!.toDouble() * SIZE).toLong() / mb
    }

    private fun begin(name: String) { KeptFilm.quicker = 1_000; KeptFilm.first = 10.0; Core.init(TestPlatform("reserve-$name")); OfflineDownloads.init() }
    @After fun end() { KeptFilm.quicker = 4; KeptFilm.first = 3.0; players.forEach(Reserve::leave); hosts.forEach { it.close() } }
    private fun until(what: String, seconds: Int = 20, ok: () -> Boolean) { val end = System.nanoTime() + seconds * 1_000_000_000L; while (!ok()) { assertTrue("Never: $what", System.nanoTime() < end); Thread.sleep(10) } }

    /** What it's for: ten seconds back, ten forward, again and again, with a host that takes half a second to answer. */
    @Test fun skippingTakesAMoment() {
        begin("skip"); val h = Host(perSecond = 20.0, latency = 500); val p = Player(h) // (1 MB is a second of it)
        val start = p.read(0, 3 * mb).first; Thread.sleep(2_500)
        val times = listOf(10, 0, 10, 20, 30, 15, 5, 25, 35).map { p.read(it * mb, 2 * mb).first }
        println("RESULT the beginning after $start ms; then skips of ten seconds after $times ms, ${h.asked.size} questions, ${h.sent.get() / mb} MB")
        assertTrue("$times", times.all { it < 60 }); assertEquals("one question for all of it", 1, h.asked.size)
        // The small pictures on the seek bar are made of what's here, too.
        val b = Reserve.look(h.url, 21L * mb - 7, 5 * mb)!!; assertEquals(5 * mb, b.size); for (i in b.indices step 1_001) assertEquals(at(21 * mb - 7 + i), b[i])
        assertEquals(null, Reserve.look(h.url, 110L * mb, 1_000)); assertEquals(null, Reserve.look("http://x/other.mkv", 0, 10))
    }

    /** As players begin: what's in it, the index at its end, and then where you were. */
    @Test fun aPlayersWay() {
        begin("way"); val h = Host(perSecond = 30.0, latency = 60); val p = Player(h)
        val a = p.read(0, 200_000); val b = p.read(119 * mb, 300_000); val c = p.read(60 * mb, 5 * mb)
        println("RESULT the beginning, the index, the middle after ${a.first}, ${b.first}, ${c.first} ms: ${h.asked}")
        assertTrue(c.first < 600); assertEquals(3, h.asked.size)
        until("loaded ahead") { p.here(0.5f) > 85 }; val was = h.asked.size
        // Back over what was loaded, and where a gap is: only that is asked for.
        p.read(62 * mb, 20 * mb); p.read(50 * mb, 12 * mb); assertTrue("${h.asked}", h.asked.size in was..was + 2)
    }

    /** Ten minutes of it, not everything; and once some of that is used up it goes on. */
    @Test fun aFewMinutesAhead() {
        begin("ahead"); val h = Host(); val p = Player(h, seconds = 7_200) // (a second of it is 17 KB, taken for 50: ten minutes are 29 MB)
        p.read(0, mb); until("some of it") { p.here() >= 28 }; Thread.sleep(1_500); assertTrue("${p.here()} MB", p.here() in 28..34); val had = h.sent.get()
        Thread.sleep(700); assertTrue("it rests", h.sent.get() - had < 2 * mb); assertEquals("and keeps its connection", 1, h.now.get())
        p.read(0, 22 * mb); until("it goes on") { p.here() > 40 }; assertEquals(1, h.asked.size)
    }

    @Test fun pausedForLong() {
        begin("paused"); val h = Host(); val p = Player(h, seconds = 1_200); p.loads = false
        p.read(0, mb); Thread.sleep(1_500); assertTrue("a minute is enough: ${p.here()}", p.here() < 12); p.loads = true; until("on again") { p.here() > 20 }
    }

    /** The connection is away for some seconds: nobody notices as long as there's something in hand. */
    @Test fun aBreakInTheConnection() {
        begin("break"); val h = Host(perSecond = 12.0); val p = Player(h)
        val done = java.util.concurrent.FutureTask { p.read(0, 60 * mb, perSecond = 6.0) }.also { thread(isDaemon = true) { it.run() } }
        Thread.sleep(3_000); h.goAway(); Thread.sleep(1_800); h.away = false
        val (_, longest) = done.get(); println("RESULT away for 1.8 s: the longest wait was $longest ms"); assertTrue("$longest", longest < 400)
    }

    /** It says nothing any more, and its connection stays: another one is tried. */
    @Test fun aHostThatFallsSilent() {
        begin("silent"); val h = Host(perSecond = 20.0); val p = Player(h); p.read(0, 5 * mb); h.silent = true; Thread.sleep(500)
        thread(isDaemon = true) { Thread.sleep(3_000); h.silent = false }
        p.read(5 * mb, 40 * mb)
    }

    /** It's stuck with what comes next, and you go somewhere else: that doesn't wait for it. */
    @Test fun awayFromWhereItsStuck() {
        begin("stuck"); val h = Host(perSecond = 30.0); val p = Player(h); p.read(0, 3 * mb); until("some of it") { p.here() > 8 }; h.silent = true; Thread.sleep(300)
        val t = thread(isDaemon = true) { Thread.sleep(700); h.silent = false }; val (first, _) = p.read(70 * mb, 2 * mb); t.join()
        assertTrue("$first ms", first < 1_200); val again = p.read(5 * mb, mb).first; assertTrue("$again ms", again < 60)
        // Left while it waits: nobody loads anything any more.
        Reserve.leave(p); Thread.sleep(400); val sent = h.sent.get(); Thread.sleep(500); assertEquals(sent, h.sent.get()); assertTrue(kept().single { it.url == h.url }.rests)
    }

    /** What came in was wrong: it's had again, and only that. */
    @Test fun onceMore() {
        begin("again"); val h = Host(perSecond = 60.0); val p = Player(h); p.read(0, 30 * mb); until("some more") { p.here() > 45 }; val was = h.asked.size
        Reserve.forget(p); assertTrue("${p.here()}", p.here() in 20..24); p.read(20 * mb, 20 * mb)
        assertTrue("${h.asked}", h.asked.size in was + 1..was + 2); assertTrue("what comes after is still here: ${h.asked}", h.asked.drop(was).all { it.removePrefix("bytes=").substringBefore('-').toInt() / mb in 20..24 || it.removePrefix("bytes=").substringBefore('-').toInt() / mb > 44 })
    }

    /** What the host says when it doesn't want to, the player hears as if it had asked itself. */
    @Test fun whenItsRefused() {
        begin("refused"); fun ask(p: Player, from: Int = 0) = (URL(p.address).openConnection() as HttpURLConnection).run { setRequestProperty("Range", "bytes=$from-"); readTimeout = 10_000; instanceFollowRedirects = false; runCatching { responseCode }.getOrDefault(-1) }
        for (c in listOf(403, 404, 410, 503)) { val h = Host().apply { code = c }; val p = Player(h); assertEquals(c, ask(p)); h.code = 0; assertEquals("and when it does after all", 206, ask(p)) }
        // An address that runs out in the middle.
        val h = Host(perSecond = 10.0); val p = Player(h); p.read(0, mb); h.code = 410; assertEquals(410, ask(p, 100 * mb)); assertEquals("what's here is here", 206, ask(p, 0))
        // Nobody there at all: it breaks off, as it would for the player.
        val gone = Host().apply { away = true }; assertEquals(-1, ask(Player(gone)))
    }

    /** What can't be kept, the player reads from where it is. */
    @Test fun whatCantBeKept() {
        begin("direct"); fun where(p: Player) = (URL(p.address).openConnection() as HttpURLConnection).run { setRequestProperty("Range", "bytes=0-"); readTimeout = 10_000; instanceFollowRedirects = false; responseCode to getHeaderField("Location") }
        for (h in listOf(Host(ranges = false), Host(ranges = false, length = false), Host(content = "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray() + ByteArray(5_000)))) {
            val p = Player(h); assertEquals(302 to h.url, where(p)); assertEquals("the next time it's known", h.url, Player(h).address)
        }
        val p = Any(); assertEquals("http://x/live/index.m3u8?a=b", Reserve.address(p, "http://x/live/index.m3u8?a=b", null, Player(Host()).watched)); assertEquals("file:///a.mkv", Reserve.address(p, "file:///a.mkv", null, Player(Host()).watched))
    }

    /** Three minutes at first: many a film is left again soon. */
    @Test fun atFirst() {
        begin("first"); KeptFilm.first = 3.0; val h = Host(); val p = Player(h, seconds = 1_200) // (a tenth of a megabyte is a second of it)
        p.read(0, mb); until("some of it") { p.here() >= 18 }; Thread.sleep(1_500); assertTrue("${p.here()} MB", p.here() in 18..23)
    }

    /** Its host doesn't want to any more while there's still a lot in hand: it isn't asked again and again. */
    @Test fun askedNowAndThen() {
        begin("now-and-then"); val h = Host(perSecond = 20.0); val p = Player(h); p.read(0, 2 * mb); until("some of it") { p.here() > 20 }; h.code = 403; h.goAway(); h.away = false; val was = h.asked.size
        p.read(0, 15 * mb, perSecond = 5.0); assertTrue("asked ${h.asked.size - was} times in 3 s", h.asked.size - was in 1..3)
    }

    /** It isn't loaded faster than there's any use for: others want to use the connection. */
    @Test fun atItsLeisure() {
        begin("leisure"); KeptFilm.quicker = 4; val h = Host(); val p = Player(h, seconds = 240) // (half a megabyte is a second of it)
        p.read(0, mb); until("a minute at once", 5) { p.here() >= 30 }; val at = p.here(); Thread.sleep(3_000); val more = p.here() - at
        assertTrue("$more MB in 3 s, where 1.5 are watched", more in 4..8)
    }

    /** One player closes while the next one opens, again and again, as at the end of an episode. */
    @Test fun oneAfterTheOther() {
        begin("after"); var last: Player? = null
        repeat(12) { n -> val h = Host(); val before = last; val t = thread { before?.let(Reserve::leave) }; val p = Player(h); t.join(); p.read(n * mb, mb); assertTrue(p.here(n * mb / SIZE.toFloat()) > n); last = p }
    }

    /** Another copy, the same again, and nobody any more. */
    @Test fun whoReadsWhat() {
        begin("who"); val a = Host(); val b = Host(); val one = Player(a); one.read(0, 10 * mb); until("a") { one.here() > 50 }
        val again = Player(a); assertEquals("the same film: what's here is here", one.address, again.address); Reserve.leave(one)
        again.read(3 * mb, mb); assertEquals(1, a.asked.size)
        Reserve.leave(again); until("it stops loading") { a.now.get() == 0 }
        val two = Player(b); two.read(0, mb); assertTrue(two.address != one.address); Reserve.leave(two); val sent = b.sent.get(); Thread.sleep(500); assertTrue(b.sent.get() - sent < 3 * mb)
        // Come back to the last one: it's still here.
        val back = Player(b); assertTrue(back.here() >= 1); back.read(0, mb)
        until("only the last one is kept") { kept().size == 1 && kept().single().dir.parentFile.list()!!.size == 1 }
    }

    private fun kept() = (Reserve::class.java.getDeclaredField("films").apply { isAccessible = true }.get(Reserve) as Map<*, *>).values.map { it as KeptFilm }

    /** Less room than the film takes: what's furthest behind goes. */
    @Test fun aRoomThatsTooSmall() {
        begin("small"); val h = Host(perSecond = 80.0); val p = Player(h); p.read(0, mb)
        val film = kept().single { it.url == h.url }
        film.room = { 40L * mb }; p.read(0, 119 * mb, perSecond = 40.0)
        val kept = film.dir.listFiles()!!.sumOf { it.length() }; assertTrue("${kept / mb} MB", kept <= 52L * mb)
        p.read(2 * mb, 3 * mb) // (the beginning has to come again)
    }

    @Test fun spans() {
        val r = Random(5); val s = Spans(); val there = BooleanArray(300)
        repeat(20_000) {
            val a = r.nextInt(300); val b = a + r.nextInt(1, 40).coerceAtMost(300 - a).coerceAtLeast(1).let { if (a + it > 300) 300 - a else it }
            if (b > a) { if (r.nextInt(3) > 0) { s.add(a.toLong(), b.toLong()); there.fill(true, a, b) } else { s.remove(a.toLong(), b.toLong()); there.fill(false, a, b) } }
            val at = r.nextInt(300); var n = 0; while (at + n < 300 && there[at + n]) n++
            assertEquals(n.toLong(), s.from(at.toLong())); assertEquals(there.count { it }.toLong(), s.size)
            assertEquals(there.indexOfFirst { it }.takeIf { it >= 0 }?.toLong(), s.first()); assertEquals(there.indexOfLast { it }.takeIf { it >= 0 }?.let { it + 1L }, s.last())
        }
    }

    @Test fun pieces() {
        val dir = passing("pieces"); val b = Random(1).nextBytes(11 * mb)
        Pieces(dir).use { p -> p.write(3L * mb + 5, b, b.size); val got = ByteArray(b.size); var n = 0; while (n < got.size) { val some = ByteArray(300_000); val k = p.read(3L * mb + 5 + n, some, minOf(some.size, got.size - n)); assertTrue(k > 0); some.copyInto(got, n, 0, k); n += k }; assertArrayEquals(b, got); assertEquals(0, p.read(90L * mb, ByteArray(9), 9)) }
        assertEquals(4, dir.list()!!.size)
    }
}

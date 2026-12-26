package app.kinostash.desktop

import app.kinostash.android.downloads.Checksums
import app.kinostash.android.downloads.Mending
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** Downloads of torrents are compared with the checksums that come with them, and what's wrong is fetched again. */
class MendingTest {
    companion object {
        /** A torrent file for [files] (name to contents), cut into pieces of [piece] bytes. */
        fun torrent(piece: Int, vararg files: ByteArray, single: Boolean = false): ByteArray {
            val all = java.io.SequenceInputStream(java.util.Collections.enumeration(files.map { it.inputStream() }))
            val sums = ByteArrayOutputStream()
            while (true) sums.write(MessageDigest.getInstance("SHA-1").digest(all.readNBytes(piece).takeIf { it.isNotEmpty() } ?: break))
            val out = ByteArrayOutputStream()
            fun put(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
            put("d13:announce-listle4:infod")
            if (single) put("6:lengthi${files[0].size}e") else { put("5:filesl"); files.forEachIndexed { i, f -> put("d6:lengthi${f.size}e4:pathl3:Sub${"file$i".let { "${it.length}:$it" }}ee") }; put("e") }
            put("4:name4:Film12:piece lengthi${piece}e6:pieces${sums.size()}:"); out.write(sums.toByteArray()); put("ee")
            return out.toByteArray()
        }
    }

    private val mb = 1 shl 20
    private fun bytes(n: Int, seed: Int) = Random(seed).nextBytes(n)
    private val dir = passing("mending").apply { mkdirs() }

    /** People who share [files]: a [share] of the blocks they send is wrong, and [always] the same ones in the same way. */
    private inner class Swarm(val files: List<ByteArray>, var share: Double = 0.0, val always: Set<Pair<Int, Int>> = emptySet(), seed: Int = 5) {
        private val r = Random(seed); val sent = AtomicLong(); val asked = AtomicInteger(); @Volatile var trouble = 0
        suspend fun fetch(i: Int, from: Long, to: Long, each: (ByteArray, Int) -> Unit) {
            asked.incrementAndGet()
            if (trouble > 0) { trouble--; throw IOException("Connection reset") }
            val b = files[i].copyOfRange(from.toInt(), to.toInt() + 1)
            for (at in b.indices step Mending.BLOCK) {
                val block = i to ((from + at) / Mending.BLOCK).toInt()
                val n = minOf(Mending.BLOCK, b.size - at)
                if (block in always) for (k in 0 until n) b[at + k] = (k * 7).toByte()
                else if (synchronized(r) { r.nextDouble() } < share) synchronized(r) { r.nextBytes(n) }.copyInto(b, at)
            }
            sent.addAndGet(b.size.toLong())
            for (at in b.indices step 50_000) { val n = minOf(50_000, b.size - at); each(b.copyOfRange(at, at + n), n) }
            delay(1)
        }
    }

    private fun mending(torrent: ByteArray, index: Int, file: File, swarm: Swarm) =
        Mending(Checksums.read(torrent)!!, index, file, File(dir, "again")) { i, from, to, each -> swarm.fetch(i, from, to, each) }
    /** Puts something else into [n] places of [b]. */
    private fun damaged(b: ByteArray, n: Int, seed: Int = 3): ByteArray { val r = Random(seed); val c = b.copyOf(); repeat(n) { val at = r.nextInt(b.size - 20_000); r.nextBytes(16_384).copyInto(c, at) }; return c }

    @Test fun whatATorrentSays() {
        val a = bytes(3 * mb + 17, 1); val b = bytes(5 * mb, 2)
        val c = Checksums.read(torrent(mb, a, b))!!
        assertEquals(8L * mb + 17, c.total); assertEquals(9, c.count); assertEquals(3L * mb + 17, c.begins(1))
        assertEquals(1, c.which(null, 5L * mb)); assertEquals(0, c.which(0, 3L * mb + 17)); assertEquals("not as long as was said", 1, c.which(0, 5L * mb)); assertNull(c.which(1, 12))
        assertNull("two that are as long", Checksums.read(torrent(mb, b, b))!!.which(null, 5L * mb)); assertEquals(1, Checksums.read(torrent(mb, b, b))!!.which(1, 5L * mb))
        assertEquals(listOf(5L * mb), Checksums.read(torrent(mb, b, single = true))!!.files.toList())
        // Not all of it yet, or nothing of the kind.
        val t = torrent(mb, a, b)
        for (n in listOf(0, 1, 20, t.size / 2, t.size - 1)) assertNull("the first $n bytes", Checksums.read(t.copyOf(n)))
        assertNull(Checksums.read("<html>".toByteArray())); assertNull(Checksums.read(ByteArray(200_000) { 'l'.code.toByte() })); assertNull(Checksums.read("d4:info99999999999:xe".toByteArray()))
    }

    @Test fun aFileThatsRightIsLeftAlone() = runBlocking {
        val film = bytes(9 * mb + 5, 4); val f = File(dir, "right").apply { writeBytes(film) }; val when0 = f.lastModified()
        val s = Swarm(listOf(film)); val m = mending(torrent(mb, film, single = true), 0, f, s); m.everything()
        assertEquals(0, s.asked.get()); assertEquals(0, m.mended); assertEquals(0, m.hopeless); assertEquals(when0, f.lastModified())
    }

    @Test fun damagedPlacesAreFetchedAgain() = runBlocking {
        val film = bytes(20 * mb + 999, 4); val f = File(dir, "damaged").apply { writeBytes(damaged(film, 6)) }
        val s = Swarm(listOf(film)); val m = mending(torrent(mb, film, single = true), 0, f, s); m.everything()
        assertArrayEquals(film, f.readBytes()); assertTrue("${m.mended}", m.mended in 3..12); assertEquals(0, m.hopeless + m.left)
        assertTrue("only what's damaged: ${s.sent.get() / mb} MB", s.sent.get() <= 12L * mb)
        assertTrue("nothing is left lying around", dir.listFiles()!!.none { it.name.startsWith("again") })
    }

    /** An episode in the middle of a season: its first and last pieces are shared with the ones next to it. */
    @Test fun oneOfSeveral() = runBlocking {
        val before = bytes(3 * mb + 4321, 1); val nfo = bytes(700, 9); val film = bytes(12 * mb + 77, 2); val after = bytes(5 * mb, 3)
        val t = torrent(mb, before, nfo, film, after); val broken = damaged(film, 5).also { bytes(20_000, 8).copyInto(it, 100); bytes(9_000, 8).copyInto(it, it.size - 9_000) }
        val f = File(dir, "one").apply { writeBytes(broken) }; val s = Swarm(listOf(before, nfo, film, after))
        val m = mending(t, 2, f, s); m.everything()
        assertArrayEquals(film, f.readBytes()); assertEquals(0, m.hopeless); assertEquals(film.size.toLong(), f.length())
    }

    /** Smaller than a piece, in the middle of one. */
    @Test fun aSmallOne() = runBlocking {
        val a = bytes(300_000, 1); val film = bytes(200_000, 2); val c = bytes(900_000, 3)
        val f = File(dir, "small").apply { writeBytes(damaged(film, 1)) }
        mending(torrent(4 * mb, a, film, c), 1, f, Swarm(listOf(a, film, c))).everything()
        assertArrayEquals(film, f.readBytes())
    }

    /** Somebody among those who share it sends a lot that's wrong: no piece ever comes in without that, and it's put together from several times all the same. */
    @Test fun whenMuchOfItIsWrong() = runBlocking {
        val film = bytes(24 * mb, 4); val t = torrent(4 * mb, film, single = true)
        for (share in listOf(0.01, 0.05, 0.12)) {
            val f = File(dir, "much").apply { delete() }; val first = Swarm(listOf(film), share); f.outputStream().use { o -> first.fetch(0, 0, film.size - 1L) { b, n -> o.write(b, 0, n) } }
            val wrong = f.readBytes().let { b -> (0 until 24 * 64).count { i -> !b.copyOfRange(i * 16384, i * 16384 + 16384).contentEquals(film.copyOfRange(i * 16384, i * 16384 + 16384)) } }
            val s = Swarm(listOf(film), share, seed = 77); val t0 = System.nanoTime(); val m = mending(t, 0, f, s); m.everything()
            println("RESULT ${share * 100}% wrong: $wrong places of 16 KB; put right with ${s.sent.get() / mb} MB for a film of 24 in ${(System.nanoTime() - t0) / 1_000_000} ms")
            assertArrayEquals("$share", film, f.readBytes()); assertEquals(0, m.hopeless)
        }
    }

    /** One of them has a damaged copy himself, and sends the same wrong places each time; now and then the right one comes from somebody else. */
    @Test fun whenTheSameIsWrongAgainAndAgain() = runBlocking {
        val film = bytes(8 * mb, 4); val t = torrent(4 * mb, film, single = true); val f = File(dir, "same")
        val bad = setOf(0 to 3, 0 to 100, 0 to 101)
        Swarm(listOf(film), always = bad).let { s -> f.outputStream().use { o -> s.fetch(0, 0, film.size - 1L) { b, n -> o.write(b, 0, n) } } }
        val worse = Swarm(listOf(film), always = bad); val good = Swarm(listOf(film), 0.02); var n = 0
        val m = Mending(Checksums.read(t)!!, 0, f, File(dir, "again")) { i, from, to, each -> (if (n++ % 3 < 2) worse else good).fetch(i, from, to, each) }
        m.everything(); assertArrayEquals(film, f.readBytes())
        // Nobody has it right: that much of it stays as it is, and it says so.
        f.writeBytes(film.copyOf().also { ByteArray(16384) { k -> (k * 7).toByte() }.copyInto(it, 3 * 16384) })
        val hopeless = mending(t, 0, f, Swarm(listOf(film), always = bad)); hopeless.everything()
        assertEquals(1, hopeless.hopeless); assertEquals(0, hopeless.left); assertArrayEquals(film.copyOfRange(4 * mb, 8 * mb), f.readBytes().copyOfRange(4 * mb, 8 * mb))
    }

    /** While it's still coming in: pieces are compared once they're there, and put right while the rest comes. */
    @Test fun alongsideADownload() = runBlocking {
        val film = bytes(30 * mb, 4); val broken = damaged(film, 10); val f = File(dir, "coming"); java.io.RandomAccessFile(f, "rw").use { it.setLength(film.size.toLong()) }
        val s = Swarm(listOf(film)); val m = mending(torrent(mb, film, single = true), 0, f, s)
        val there = AtomicLong(); var may = false; val early = AtomicInteger()
        val job = async(kotlinx.coroutines.Dispatchers.IO) { m.alongside({ there.get() >= film.size }, { may }, { _, to -> to < there.get() }) }
        java.io.RandomAccessFile(f, "rw").use { o -> for (at in 0 until film.size step mb) { o.seek(at.toLong()); o.write(broken, at, mb); there.addAndGet(mb.toLong()); delay(30); if (at == 15 * mb) { assertEquals("not while somebody's in a hurry", 0, s.asked.get()); may = true }; if (at == 28 * mb) early.set(m.mended) } }
        job.await(); m.everything()
        assertArrayEquals(film, f.readBytes()); assertTrue("while it still came in: ${early.get()} of ${m.mended}", early.get() > 0)
    }

    /** What's known to be right isn't compared again. */
    @Test fun whatWasComparedBefore() = runBlocking {
        val film = bytes(6 * mb, 4); val f = File(dir, "before").apply { writeBytes(damaged(film, 4)) }; val right = java.util.BitSet().apply { set(0, 6) }
        val s = Swarm(listOf(film)); Mending(Checksums.read(torrent(mb, film, single = true))!!, 0, f, File(dir, "again"), right) { i, a, b, e -> s.fetch(i, a, b, e) }.everything()
        assertEquals(0, s.asked.get())
    }

    /** How long it still takes, by a clock that goes on with what comes in ([perSecond] bytes, whoever fetches them): what it says from the third second on, and what it was. */
    private fun going(name: String, broken: ByteArray, film: ByteArray, perSecond: Long, share: Double): Triple<List<app.kinostash.android.downloads.Mend>, List<Pair<Long, Long>>, Mending> = runBlocking {
        val f = File(dir, name).apply { writeBytes(broken) }; val s = Swarm(listOf(film), share); val clock = AtomicLong(1_000_000)
        val said = ArrayList<app.kinostash.android.downloads.Mend>(); val left = ArrayList<Pair<Long, Long>>(); var next = 0L; lateinit var m: Mending
        m = Mending(Checksums.read(torrent(mb, film, single = true))!!, 0, f, File(dir, "again-$name")) { i, from, to, each ->
            s.fetch(i, from, to) { b, n ->
                each(b, n); val ms = clock.addAndGet(n * 1000L / perSecond)
                synchronized(said) { if (ms >= next) { next = ms + 500; val now = m.now(ms); said += now; now.left?.takeIf { said.size > 6 }?.let { left += ms to it } } }
            }
        }
        m.everything(); assertArrayEquals(film, f.readBytes())
        Triple(said, left.map { (at, secs) -> secs to (clock.get() - at) / 1000 }, m)
    }

    @Test fun howLongItStillTakes() {
        val film = bytes(60 * mb, 4); val broken = film.copyOf().also { b -> for (n in 0 until 60 step 2) bytes(16_384, n).copyInto(b, n * mb + 300_000) }
        for (share in listOf(0.0, 0.01)) {
            val (said, left, m) = going("long$share", broken, film, 2_000_000, share)
            println("RESULT ${share * 100}% of what comes in is wrong: said and was (seconds) " + left.filterIndexed { i, _ -> i % 5 == 0 })
            assertEquals(30, m.mended); assertTrue("${left.size}", left.size > 8)
            for ((secs, was) in left) assertTrue("said $secs s, and it was $was s ($left)", secs in (was * 0.6 - 2).toLong()..(was * 1.5 + 3).toLong())
            assertEquals("it never goes back", said.map { it.percent!! }, said.map { it.percent!! }.sorted()); assertTrue(said.none { it.comparing }); assertEquals(30, said.first().parts); assertTrue(said.last().parts <= 4)
            assertTrue("${said.last()}", said.last().speed in 1_900_000..2_100_000); assertTrue(said.none { it.waits }); assertTrue(said.last().percent!! in 80..99)
        }
    }

    /** What's shared with the file next to it isn't known to be damaged until that one's part of it is here. */
    @Test fun notDamagedOnlyUnknown() = runBlocking {
        val before = bytes(3 * mb + 4321, 1); val film = bytes(12 * mb + 77, 2); val after = bytes(5 * mb, 3); val f = File(dir, "unknown").apply { writeBytes(film) }
        val s = Swarm(listOf(before, film, after)); val said = java.util.concurrent.CopyOnWriteArrayList<app.kinostash.android.downloads.Mend>(); lateinit var m: Mending
        m = Mending(Checksums.read(torrent(mb, before, film, after))!!, 1, f, File(dir, "again")) { i, from, to, each -> said += m.now(); s.fetch(i, from, to, each) }
        assertEquals(0, m.now().percent); m.compare(); assertTrue(m.open); assertEquals(0, m.left); assertEquals("nobody was asked", 0, s.asked.get()); assertEquals(84, m.now().percent)
        m.putRight(); assertTrue(!m.open); assertEquals(0, m.mended); assertTrue("$said", said.isNotEmpty() && said.all { it.comparing && it.parts == 0 }); assertEquals(100, m.now().percent)
        // One of them is damaged: from then on it counts.
        f.writeBytes(film.copyOf().also { bytes(9_000, 8).copyInto(it, 100) })
        m = Mending(Checksums.read(torrent(mb, before, film, after))!!, 1, f, File(dir, "again")) { i, from, to, each -> said += m.now(); s.fetch(i, from, to, each) }
        said.clear(); m.everything(); assertArrayEquals(film, f.readBytes()); assertEquals(1, m.mended); assertTrue("$said", said.any { !it.comparing && it.parts == 1 })
    }

    /** Nobody sends the part that would tell: it's still only unknown, not damaged. */
    @Test fun nobodyToTell() = runBlocking {
        val before = bytes(3 * mb + 4321, 1); val film = bytes(6 * mb, 2); val f = File(dir, "tell").apply { writeBytes(film) }; val s = Swarm(listOf(before, film)).apply { trouble = 99 }
        val m = mending(torrent(mb, before, film), 1, f, s); m.compare()
        assertTrue(runCatching { m.putRight() }.exceptionOrNull() is IOException); assertEquals(0, m.left); assertTrue(m.open); assertTrue(m.now().comparing); assertArrayEquals(film, f.readBytes())
        s.trouble = 0; m.putRight(); assertTrue(!m.open); assertEquals(0, m.mended)
    }

    /** Comparing says how long it takes, too; and nobody sending anything is said as well. */
    @Test fun whileNothingComes() {
        val pace = app.kinostash.android.downloads.Mending(Checksums.read(torrent(mb, bytes(4 * mb, 1), single = true))!!, 0, File(dir, "pace").apply { writeBytes(bytes(4 * mb, 2)) }, File(dir, "again")) { _, _, _, _ -> throw IOException("Nobody") }
        assertNull(pace.now(1_000).left); pace.look { _, _ -> true }; assertNull("too early", pace.now(2_000).left); pace.look { _, _ -> true }
        assertEquals(app.kinostash.android.downloads.Mend(true, 50, 2, left = 2, done = 2L * mb), pace.now(3_000))
        runBlocking { pace.compare() }; assertEquals(4, pace.now(10_000).parts); assertTrue(!pace.now(15_900).waits); val quiet = pace.now(16_100); assertTrue("$quiet", quiet.waits && quiet.left == null && quiet.percent == 0 && !quiet.comparing)
    }

    @Test fun whenNobodyAnswers() = runBlocking {
        val film = bytes(3 * mb, 4); val f = File(dir, "nobody").apply { writeBytes(damaged(film, 2)) }; val s = Swarm(listOf(film)).apply { trouble = 99 }
        val m = mending(torrent(mb, film, single = true), 0, f, s)
        assertTrue(runCatching { m.everything() }.exceptionOrNull() is IOException); assertTrue(m.left > 0); assertEquals(0, m.hopeless)
        s.trouble = 0; m.everything(); assertArrayEquals(film, f.readBytes())
    }
}

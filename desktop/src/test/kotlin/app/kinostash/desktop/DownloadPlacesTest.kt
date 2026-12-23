package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.Backup
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.downloads.Place
import app.kinostash.android.downloads.Segments
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Downloads are kept on the phone or its memory card (or on any drive of a PC), and can be moved between them. */
class DownloadPlacesTest {
    private val bytes = Random(11).nextBytes(40 * 1024 * 1024)
    private val asked = CopyOnWriteArrayList<LongRange>()
    private val now = AtomicInteger(); private val most = AtomicInteger()
    @Volatile private var pause = 4L
    @Volatile private var refuses = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/server/") { ex -> if (ex.requestURI.path.endsWith("/0")) film(ex) else { ex.requestBody.readBytes(); val b = "{}".toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } } }
        createContext("/v.mkv", ::film)
        start()
    }
    private fun film(ex: com.sun.net.httpserver.HttpExchange) {
            val range = ex.requestHeaders.getFirst("Range")!!.removePrefix("bytes=")
            val from = range.substringBefore('-').toInt(); val end = range.substringAfter('-').toIntOrNull(); val to = end ?: (bytes.size - 1)
            if (to > from) { asked += from.toLong()..to.toLong(); most.accumulateAndGet(now.incrementAndGet(), ::maxOf) }
            try {
                if (refuses && end != null && to > from) { ex.sendResponseHeaders(503, -1); return }
                ex.responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
                ex.sendResponseHeaders(206, (to - from + 1).toLong())
                runCatching { ex.responseBody.use { o -> var at = from; while (at <= to) { val n = minOf(1 shl 18, to + 1 - at); o.write(bytes, at, n); at += n; Thread.sleep(pause) } } }
            } finally { if (to > from) now.decrementAndGet(); ex.close() }
    }

    private val windows = System.getProperty("os.name").startsWith("Windows")
    private class Engine : DownloadEngine() {
        override fun networkAllowed() = true
        override fun onIdle() = true
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) {}
    }
    private val engine = Engine()

    /** A phone with a memory card in it. [far]: the card has a disk of its own, as it should (moving there is copying), if there's one here. */
    private inner class Phone(name: String, far: Boolean) : TestPlatform(name) {
        private val root = filesDir.parentFile.also(cards::add)
        val phone = File(root, "phone").apply { mkdirs() }
        private val memory = File("/dev/shm").takeIf { far && it.usableSpace > 1_000_000_000 }?.let { File(it, "ks-$name-${System.nanoTime()}").also(cards::add) } ?: root
        private val slot = File(memory, "slot").apply { mkdirs() }
        val drawer = File(memory, "drawer")
        val sameDisk get() = memory == filesDir.parentFile
        val card = File(slot, "card/Movies").apply { mkdirs() }
        var chosen = phone
        @Volatile var most = Long.MAX_VALUE
        @Volatile var mostOnPhone = Long.MAX_VALUE
        val said = CopyOnWriteArrayList<String>()
        val cardIn get() = slot.isDirectory
        // (Nobody but Android itself can make folders where the card was.)
        // (Windows doesn't rename a folder while a file in it is open: no pulling it out halfway there. False, then.)
        fun takeOut(look: Boolean = true): Boolean {
            if (!slot.renameTo(drawer)) { assertTrue(windows); return false }
            slot.writeText(""); if (look) OfflineDownloads.lookForPlaces()
            return true
        }
        fun putIn() { slot.delete(); assertTrue(drawer.renameTo(slot)); OfflineDownloads.lookForPlaces() }
        override val downloadsDir get() = if (chosen == card && !cardIn) phone else chosen
        override fun downloadPlaces() = listOf(Place(phone, "Phone", mostPerFile = mostOnPhone)) + if (cardIn) listOf(Place(card, "SD card", card = true, mostPerFile = most)) else emptyList()
        override fun keepDownloadsIn(dir: File) { chosen = dir }
        override fun isThere(dir: File) = cardIn || !dir.startsWith(card)
        override fun toast(message: String, long: Boolean) { said += message }
        override fun startDownloads() = engine.ensureRunning()
    }

    /** (A quarter of a gigabyte each: not left lying around.) */
    private val cards = ArrayList<File>()
    private fun phone(name: String, far: Boolean = true) = Phone(name, far).also { Core.init(it); OfflineDownloads.init() }
    @After fun tearDown() { runBlocking { engine.standDown() }; server.stop(0); cards.forEach { it.deleteRecursively() } }

    private fun item(id: String) = OfflineDownloads.store.get(id)!!
    private fun wanted(id: String, status: DownloadStatus = DownloadStatus.QUEUED) =
        DownloadItem(id, "Film $id", "", null, "movie", "tt$id", "tt$id", "http://127.0.0.1:${server.address.port}/v.mkv", null, null, "Film.mkv", status = status)
    private fun until(what: String, seconds: Int = 20, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what (${OfflineDownloads.store.items.value})"); Thread.sleep(20) }
    }
    /** A finished download in [place], with subtitles. */
    private fun finished(id: String, place: File, size: Int = 3_000_000, folder: String? = place.path): File {
        val dir = File(place, id); File(dir, "subs").mkdirs(); File(dir, "subs/en.1.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n")
        val f = File(dir, "Film $id.mkv").apply { writeBytes(bytes.copyOf(size)) }
        OfflineDownloads.store.add(wanted(id, DownloadStatus.COMPLETED).copy(filePath = f.path, bytesDone = size.toLong(), bytesTotal = size.toLong(), folder = folder))
        return f
    }

    /** New ones go somewhere else from now on. What's there already is still found, and goes when it's deleted. */
    @Test fun whatsThereStaysInReach() {
        val p = phone("stays"); val a = finished("a", p.phone); pause = 120
        OfflineDownloads.store.add(wanted("half")); engine.ensureRunning()
        until("some of it") { item("half").bytesDone > 8_000_000 }
        OfflineDownloads.pause("half"); Thread.sleep(1_500); val had = item("half").bytesDone
        assertTrue(OfflineDownloads.keepIn(p.card))
        assertEquals("its subtitles", 1, OfflineSubtitles.saved("a").size); pause = 4
        asked.clear(); OfflineDownloads.resume("half")
        until("all of it") { item("half").status == DownloadStatus.COMPLETED }
        assertTrue("where it was begun: ${item("half").filePath}", File(item("half").filePath!!).startsWith(p.phone))
        assertArrayEquals(bytes, File(item("half").filePath!!).readBytes())
        val again = asked.sumOf { it.last - it.first + 1 }
        assertTrue("only the rest is fetched: $again of ${bytes.size}, $had were there", again < bytes.size - had / 2)
        OfflineDownloads.delete("a"); OfflineDownloads.delete("half")
        until("nothing is left behind") { p.phone.list()!!.isEmpty() && !a.exists() }
        // New ones do go there.
        OfflineDownloads.store.add(wanted("b")); engine.ensureRunning()
        until("the new one") { item("b").status == DownloadStatus.COMPLETED }
        assertTrue(File(item("b").filePath!!).startsWith(p.card))
    }

    /** The list from before 1.22.0 doesn't say where they are, and the folder may have been changed since. */
    @Test fun onesFromBeforeAreFound() {
        val p = phone("before"); p.chosen = p.card
        finished("a", p.phone, folder = null); finished("b", p.card, folder = null)
        File(p.phone, "half").mkdirs(); File(p.phone, "half/download.part").writeBytes(ByteArray(100))
        OfflineDownloads.store.add(wanted("half", DownloadStatus.PAUSED)); OfflineDownloads.store.add(wanted("new", DownloadStatus.PAUSED))
        OfflineDownloads.init()
        assertEquals(listOf(p.phone.path, p.card.path, p.phone.path, null), listOf("a", "b", "half", "new").map { item(it).folder })
        assertEquals(File(p.card, "new"), OfflineDownloads.itemDir("new"))
    }

    /** On a card it's written from start to end (all of it would have to be filled first otherwise), over several connections all the same. */
    @Test fun inOrderOnACard() {
        val p = phone("card"); p.chosen = p.card; pause = 25
        OfflineDownloads.store.add(wanted("a")); engine.ensureRunning()
        val part = File(p.card, "a/download.part")
        until("some of it") { part.length() in 4_000_000..30_000_000 }
        val there = part.inputStream().use { it.readNBytes(3_500_000) }
        assertArrayEquals("from the start on", bytes.copyOf(there.size), there)
        assertFalse(File(p.card, "a/download.segments").exists())
        until("all of it") { item("a").status == DownloadStatus.COMPLETED }
        assertArrayEquals(bytes, File(item("a").filePath!!).readBytes())
        // (One more than it opens: this server may notice the end of one only after the next has begun.)
        assertTrue("connections: ${most.get()}", most.get() in 3..Segments.CONNECTIONS + 1)
        assertEquals("nothing twice", bytes.size.toLong(), asked.sumOf { it.last - it.first + 1 })
        assertTrue(File(p.card, "a").list()!!.none { it.startsWith("download.") })
    }

    /** A torrent comes over one connection there: the streaming server looks ahead by itself, and many small questions would keep it from that. */
    @Test fun aTorrentOnACard() {
        val p = phone("torrent"); p.chosen = p.card; pause = 25; val hash = "cd".repeat(20)
        Core.server = app.kinostash.android.FakeServer(); app.kinostash.android.server.ServerUrls.base = "http://127.0.0.1:${server.address.port}/server"
        try {
            OfflineDownloads.store.add(wanted("a").copy(sourceUrl = "${app.kinostash.android.server.ServerUrls.BASE_URL}/$hash/0", infoHash = hash, fileIdx = 0)); engine.ensureRunning()
            until("some of it") { item("a").bytesDone > 8_000_000 }
            OfflineDownloads.pause("a"); until("it lets go") { now.get() == 0 }; val had = File(p.card, "a/download.part").length()
            until("it's noted that all of it is there") { runCatching { File(p.card, "a/download.sure").readText().toLong() }.getOrNull() == had }
            asked.clear(); pause = 4; OfflineDownloads.resume("a")
            until("all of it") { item("a").status == DownloadStatus.COMPLETED }
            assertEquals("one connection, from where it was", listOf(had until bytes.size.toLong()), asked.toList()); assertEquals(1, most.get())
            assertArrayEquals(bytes, File(item("a").filePath!!).readBytes())
        } finally { app.kinostash.android.server.ServerUrls.base = app.kinostash.android.server.ServerUrls.BASE_URL }
    }

    /** Paused, and the card pulled out: what may not have reached it is fetched again, nothing else. */
    @Test fun aCardThatWasPulledOut() {
        org.junit.Assume.assumeFalse(windows)
        val p = phone("pulled"); p.chosen = p.card; pause = 25; OfflineDownloads.setMaxActive(1) // (one that can't go on doesn't hold up the next)
        OfflineDownloads.store.add(wanted("a")); engine.ensureRunning()
        until("some of it") { item("a").bytesDone > 8_000_000 }
        p.takeOut(look = false) // (nobody says so)
        until("it waits") { item("a").error == DownloadEngine.AWAY_NOTE }
        assertEquals("Not connected", DownloadStatusText.tag(item("a")).first); assertTrue(DownloadStatusText.detail(item("a")), "carries on when it's back" in DownloadStatusText.detail(item("a")))
        // New ones go to the phone meanwhile.
        OfflineDownloads.store.add(wanted("b")); until("the other one") { item("b").status == DownloadStatus.COMPLETED }
        assertTrue(File(item("b").filePath!!).startsWith(p.phone))
        // The card only has the first five megabytes for certain, and rubbish after that.
        val part = File(p.drawer, "card/Movies/a/download.part")
        java.io.RandomAccessFile(part, "rw").use { it.seek(5_000_000); it.write(ByteArray(1_000_000)) }
        File(part.parentFile, "download.sure").writeText("5000000")
        asked.clear(); p.putIn()
        until("all of it") { item("a").status == DownloadStatus.COMPLETED }
        assertEquals(5_000_000L, asked.minOf { it.first }); assertArrayEquals(bytes, File(item("a").filePath!!).readBytes())
    }

    @Test fun aHostThatRefusesParts() {
        val p = phone("refuses"); p.chosen = p.card
        OfflineDownloads.store.add(wanted("a")); engine.ensureRunning()
        until("some of it") { item("a").bytesDone > 4_000_000 }
        refuses = true
        until("all of it, over one connection", 60) { item("a").status == DownloadStatus.COMPLETED }
        assertArrayEquals(bytes, File(item("a").filePath!!).readBytes())
        assertTrue("it went on where it was: ${asked.last()}", asked.last().first > 4_000_000)
    }

    /** Most cards up to 32 GB can't have files over 4 GB. */
    @Test fun tooBigForTheCard() {
        val p = phone("toobig"); p.chosen = p.card; p.most = 30_000_000
        OfflineDownloads.store.add(wanted("a")); engine.ensureRunning()
        until("it's on the phone") { item("a").status == DownloadStatus.COMPLETED }
        assertTrue(File(item("a").filePath!!).startsWith(p.phone)); assertArrayEquals(bytes, File(item("a").filePath!!).readBytes())
        until("nothing is left on the card") { p.card.list()!!.isEmpty() }
        assertTrue("${p.said}", p.said.any { "Film a" in it && "goes to: Phone" in it })
        // Nowhere to go: said once, instead of trying over and over.
        p.mostOnPhone = 30_000_000; asked.clear()
        OfflineDownloads.store.add(wanted("b")); engine.ensureRunning()
        until("it says so") { item("b").status == DownloadStatus.FAILED }
        assertTrue(DownloadStatusText.detail(item("b")), DownloadStatusText.detail(item("b")).endsWith("Pick a smaller copy")); assertEquals("nothing was fetched", 0, asked.size)
    }

    /** What's there already goes along: finished ones, and one that's halfway, which carries on in the new place. */
    @Test fun movedAlong() {
        val p = phone("moved"); val a = finished("a", p.phone); val b = finished("b", p.phone, 5_000_000)
        OfflineDownloads.store.add(wanted("half")); engine.ensureRunning()
        until("some of it") { item("half").bytesDone > 10_000_000 }
        assertTrue(OfflineDownloads.keepIn(p.card))
        val all = OfflineDownloads.elsewhere(p.card); assertEquals(3, all.size)
        OfflineDownloads.move(all, p.card)
        until("all three") { OfflineDownloads.store.items.value.all { it.moveTo == null && it.folder == p.card.path } }
        for ((id, was) in listOf("a" to a, "b" to b)) {
            val f = File(item(id).filePath!!); assertTrue(f.path, f.startsWith(p.card)); assertEquals(was.name, f.name)
            assertArrayEquals(bytes.copyOf(f.length().toInt()), f.readBytes()); assertEquals(1, OfflineSubtitles.saved(id).size)
        }
        until("and the rest of the third") { item("half").status == DownloadStatus.COMPLETED }
        assertArrayEquals(bytes, File(item("half").filePath!!).readBytes()); assertTrue(File(item("half").filePath!!).startsWith(p.card))
        until("nothing is left on the phone") { p.phone.list()!!.isEmpty() }
        until("it says so") { p.said.any { "3 downloads are in the new place now: SD card." in it } }
        assertTrue(OfflineDownloads.elsewhere(p.card).isEmpty()); assertNull(OfflineDownloads.moving.value)
    }

    /** The one you're watching stays where it is until you've closed it; one that's too big for the card stays for good. */
    @Test fun someStay() {
        val p = phone("some"); val a = finished("a", p.phone); finished("b", p.phone); val c = finished("c", p.phone, 9_000_000); p.most = 6_000_000
        val player = Any(); OfflineDownloads.setWatching(player, "a")
        OfflineDownloads.move(OfflineDownloads.store.items.value, p.card)
        until("the second") { item("b").folder == p.card.path }
        until("the third stays") { item("c").moveTo == null }; assertEquals(p.phone.path, item("c").folder); assertTrue(c.exists())
        Thread.sleep(1_500); assertTrue("still watched", a.exists() && item("a").moveTo != null)
        OfflineDownloads.setWatching(player, null)
        until("and the first") { item("a").folder == p.card.path && !a.exists() }
        until("it says so") { p.said.any { "2 downloads are in the new place now: SD card. One stays where it is: SD card takes files up to 4 GB." in it } }
    }

    /** Stopped halfway, or the app was closed: the old one is still whole, and nothing half is left. */
    @Test fun stoppedHalfway() {
        val p = phone("stopped"); val a = finished("a", p.phone)
        // (An earlier try got this far.)
        File(p.card, "a/subs").mkdirs(); File(p.card, "a/Film a.mkv").writeBytes(ByteArray(100)); File(p.card, "a/old").writeText("x")
        OfflineDownloads.move(listOf(item("a")), p.card); OfflineDownloads.stopMoving()
        Thread.sleep(1_500)
        if (item("a").folder == p.phone.path) assertTrue(a.exists()) else assertFalse(a.exists())
        assertTrue(File(item("a").filePath!!).length() == 3_000_000L)
        OfflineDownloads.move(listOf(item("a")), p.card)
        until("it's there") { item("a").folder == p.card.path && item("a").moveTo == null }
        assertEquals(setOf("Film a.mkv", "subs"), File(p.card, "a").list()!!.toSet()); assertEquals(3_000_000L, File(item("a").filePath!!).length())
    }

    /** Stopped while a big one is being copied: that one stops, too, and is still whole where it was. */
    @Test fun stoppedWhileItCopies() {
        val p = phone("midway"); val a = finished("a", p.phone); org.junit.Assume.assumeTrue(!p.sameDisk)
        java.io.RandomAccessFile(a, "rw").use { it.setLength(3_000_000_000) } // (a hole, mostly: it takes a moment to copy, but no room here)
        OfflineDownloads.move(listOf(item("a")), p.card)
        until("it's under way") { (OfflineDownloads.moving.value?.done ?: 0) > 0 }
        assertTrue(DownloadStatusText.moving(item("a"), OfflineDownloads.moving.value)!!, DownloadStatusText.moving(item("a"), OfflineDownloads.moving.value)!!.startsWith("Moving to SD card · "))
        OfflineDownloads.stopMoving()
        until("it stops", 3) { OfflineDownloads.moving.value == null }
        assertEquals(p.phone.path, item("a").folder); assertEquals(3_000_000_000, a.length()); until("nothing half is left") { p.card.list()!!.isEmpty() }
        // Changed your mind about the place: what was on its way to the other one stays.
        finished("b", p.phone); OfflineDownloads.move(OfflineDownloads.elsewhere(p.card), p.card); OfflineDownloads.move(OfflineDownloads.elsewhere(p.phone), p.phone)
        until("all is quiet") { OfflineDownloads.store.items.value.none { it.moveTo != null } && OfflineDownloads.moving.value == null }
        until("both on the phone") { OfflineDownloads.store.items.value.all { it.folder == p.phone.path && File(it.filePath!!).exists() } && p.card.list()!!.isEmpty() }
    }

    /** Its card is out: the list says so, and one you delete meanwhile goes once the card is back. */
    @Test fun whileTheCardIsOut() {
        val p = phone("out"); finished("a", p.card); finished("b", p.card)
        assertNull(OfflineDownloads.missing(item("a"))); assertEquals("Ready", DownloadStatusText.tag(item("a")).first)
        p.takeOut()
        assertTrue(OfflineDownloads.isAway(item("a"))); assertEquals("Not connected", DownloadStatusText.tag(item("a")).first)
        assertTrue(OfflineDownloads.missing(item("a"))!!, "isn't connected" in OfflineDownloads.missing(item("a"))!!)
        OfflineDownloads.delete("a"); Thread.sleep(500)
        p.putIn()
        until("it's gone from the card") { !File(p.card, "a").exists() }; assertTrue(File(p.card, "b").exists()); assertNull(OfflineDownloads.missing(item("b")))
        File(item("b").filePath!!).delete(); assertEquals("Its file isn't there any more.", OfflineDownloads.missing(item("b")))
    }

    /** Everything at once, in any order: in the end each film is whole, in one place, and nothing else is left anywhere. */
    @Test fun anythingInAnyOrder() {
        val seeds = System.getenv("KS_SEEDS")?.split(',')?.map { it.toInt() } ?: listOf(4)
        for (seed in seeds) {
            val rnd = Random(seed); val p = phone("any$seed", far = seed % 2 == 0); pause = 40; val log = ArrayList<String>()
            runCatching {
                val ids = ('a'..'f').map { "$it" }; val gone = HashSet<String>()
                ids.forEachIndexed { i, id -> if (i < 3) finished(id, if (rnd.nextBoolean()) p.phone else p.card, 1_000_000 + i) else OfflineDownloads.store.add(wanted(id)) }
                engine.ensureRunning()
                repeat(28) {
                    val id = ids[rnd.nextInt(ids.size)]; val there = OfflineDownloads.store.get(id) != null; val inIt = p.cardIn
                    val did = when (rnd.nextInt(9)) {
                        0, 1 -> if (inIt) { OfflineDownloads.move(OfflineDownloads.elsewhere(p.card), p.card); "all to the card" } else "-"
                        2 -> { OfflineDownloads.move(OfflineDownloads.elsewhere(p.phone), p.phone); "all to the phone" }
                        3 -> if (there && item(id).status.isActive) { OfflineDownloads.pause(id); "pause $id" } else "-"
                        4 -> if (there && item(id).status == DownloadStatus.PAUSED) { OfflineDownloads.resume(id); "resume $id" } else "-"
                        5 -> if (inIt) { if (p.takeOut(look = rnd.nextBoolean())) "card out" else "-" } else { p.putIn(); "card in" }
                        6 -> { OfflineDownloads.stopMoving(); "stop moving" }
                        7 -> if (there && gone.size < 2 && rnd.nextBoolean()) { gone += id; OfflineDownloads.delete(id); "delete $id" } else "-"
                        else -> { if (inIt || !p.chosen.startsWith(p.card)) OfflineDownloads.keepIn(if (rnd.nextBoolean()) p.card else p.phone); "new ones: ${p.chosen.name}" }
                    }
                    log += did; Thread.sleep(rnd.nextLong(20, 450))
                }
                pause = 1
                if (!p.cardIn) p.putIn()
                OfflineDownloads.store.items.value.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }.forEach { OfflineDownloads.resume(it.id) }; engine.ensureRunning()
                until("all of them", 60) { OfflineDownloads.store.items.value.all { it.status == DownloadStatus.COMPLETED && it.moveTo == null } }
                assertEquals(ids.toSet() - gone, OfflineDownloads.store.items.value.mapTo(HashSet()) { it.id })
                for (d in OfflineDownloads.store.items.value) {
                    val f = File(d.filePath!!); assertTrue("$d", f.isFile && f.startsWith(File(d.folder!!, d.id)))
                    val i = ids.indexOf(d.id); assertArrayEquals("$d", if (i < 3) bytes.copyOf(1_000_000 + i) else bytes, f.readBytes())
                    if (i < 3) assertEquals("$d", 1, OfflineSubtitles.saved(d.id).size)
                }
                val kept = OfflineDownloads.store.items.value.mapTo(HashSet()) { File(it.folder!!, it.id) }
                until("nothing else is left") { (p.phone.listFiles()!! + p.card.listFiles()!!).toSet() == kept }
                kept.forEach { d -> assertTrue("${d.list()!!.toList()}", d.walkTopDown().filter { it.isFile }.none { it.name.startsWith("download.") }) }
            }.onFailure { throw AssertionError("seed $seed after $log: ${listOf(p.phone, p.card).flatMap { d -> d.listFiles().orEmpty().map { "${d.name}/${it.name}: ${it.list().orEmpty().toList()}" } }} $it", it) }
            runBlocking { engine.standDown() }; cards.forEach { it.deleteRecursively() }
        }
    }

    /** Up to 1.21.0 some were left behind. Only folders that look like ours count, never one that's in the list, wherever it is on its way to. */
    @Test fun whatOthersLeftBehind() {
        val p = phone("strays"); val id = "0a1b2c3d-4e5"; val mine = "aaaaaaaa-111"
        finished(mine, p.phone); File(p.card, "$mine/Film.mkv").apply { parentFile.mkdirs(); writeText("on its way") }
        val stray = File(p.phone, "$id/Old film.mkv").apply { parentFile.mkdirs(); writeText("x") }
        File(p.phone, "Holiday 2024/video.mkv").apply { parentFile.mkdirs(); writeText("yours") }; File(p.phone, "bbbbbbbb-222").mkdirs()
        assertEquals(listOf(stray.parentFile), OfflineDownloads.strays())
        OfflineDownloads.deleteStrays(listOf(stray.parentFile, File(p.phone, mine)))
        until("it's gone") { OfflineDownloads.strays().isEmpty() }
        assertTrue(File(p.phone, "Holiday 2024/video.mkv").exists()); assertTrue(File(item(mine).filePath!!).exists())
    }

    /** Where this phone keeps them is nothing for another one. */
    @Test fun aBackupDoesntCarryPlaces() { assertFalse("places" in Backup.PREFS); assertFalse("desktop" in Backup.PREFS) }
}

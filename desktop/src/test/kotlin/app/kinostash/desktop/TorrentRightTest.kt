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
    /** They're there, but nothing comes; or nothing of the file before it. */
    @Volatile private var silent = false
    @Volatile private var onlyThisOne = false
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

    /** (The app keeps its connections for a while, and each of them would keep the film in memory.) */
    private val calls = CopyOnWriteArrayList<Socket>()

    /** The streaming server, as far as a download needs it. */
    private val server = ServerSocket(0).also { s ->
        thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; calls += c; thread(isDaemon = true) { runCatching { c.use(::answer) } } } }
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
            while (silent || onlyThisOne && file == 0) Thread.sleep(20)
            var at = a; val r = Random(System.nanoTime())
            while (at <= z) {
                val n = minOf(16384 - at % 16384, z + 1 - at)
                val some = if (file == 1 && at / 16384 in always) ByteArray(n) { 7 } else if (z > 0 && !(onlyThisOne && at < mb) && r.nextDouble() < wrong) // (nobody could tell in the piece it shares with a file that nobody sends)
                        r.nextBytes(n) else b.copyOfRange(at, at + n)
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
    @After fun end() { silent = false; onlyThisOne = false; DownloadEngine.checksumsMs = 60_000; DownloadRepairs.pauseMs = 60_000; app.kinostash.android.downloads.Mending.aloneMs = 25_000; runBlocking { engine.standDown() }; runCatching { server.close() }; calls.forEach { runCatching { it.close() } }; ServerUrls.base = ServerUrls.BASE_URL }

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

    /** All of it is here and right, but for a piece it shares with the file before it, and nobody sends that one's part of it: that's not waited for long. */
    @Test fun nobodyForTheOneBeforeIt() {
        begin("before-it", 36 * mb); onlyThisOne = true; wrong = 0.01; app.kinostash.android.downloads.Mending.aloneMs = 7_000; add(); val said = HashSet<String>()
        until("it's here") { if (now().bytesDone >= film.size) said += said().substringBefore(" ·"); now().status == DownloadStatus.COMPLETED }; isRight(); assertEquals(0, now().damaged); assertNull(now().mending)
        assertTrue("$said", "Checking: Waiting for someone who shares it" in said); assertTrue("$said", said.none { "Repairing" in it && "Nobody" in it })
    }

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

    // --- Checked by hand ------------------------------------------------------------------------

    /** A finished download, with something else in [places] (in MB). */
    private fun finished(name: String, size: Int, vararg places: Int, checksums: Boolean = true): File {
        begin(name, size, checksums = checksums); val file = File(OfflineDownloads.itemDir("d"), "Film.mkv").apply { parentFile.mkdirs(); writeBytes(film) }
        damage(file, *places); add(DownloadStatus.COMPLETED); OfflineDownloads.store.update("d") { it.copy(filePath = file.path, bytesDone = file.length(), bytesTotal = file.length()) }
        return file
    }
    private fun damage(file: File, vararg places: Int) = java.io.RandomAccessFile(file, "rw").use { f -> for (at in places) { f.seek(at * mb + 200_000L); f.write(Random(at).nextBytes(20_000)) } }
    private fun said() = DownloadStatusText.tag(now()).first + ": " + DownloadStatusText.detail(now())
    /** What it said until it was done. */
    private fun watch(seconds: Int = 30): List<String> { val all = ArrayList<String>(); until("it's done", seconds) { said().let { if (all.lastOrNull() != it) all += it }; !now().repair }; return all }
    private fun choose(label: String) = OfflineDownloads.choices(now()).first { it.label == label }.choose()

    @Test fun checkedByHand() {
        val file = finished("by-hand", 40 * mb + 9); assertEquals(listOf("Check for damage"), OfflineDownloads.choices(now()).map { it.label })
        choose("Check for damage"); val fine = watch()
        assertEquals("No damage found", DownloadStatusText.damage(now())); assertEquals(DownloadRepairs.AS_SHARED, now().damaged); assertTrue("$fine", fine.any { it.startsWith("Checking: ") }); assertTrue("$fine", fine.none { "damaged" in it || "Repair" in it })
        until("it says so") { toasts.isNotEmpty() }; assertTrue("$toasts", toasts.single().startsWith("No damage found in \"Film\". "))
        assertEquals("also when the app was closed since", "No damage found", DownloadStatusText.damage(DownloadItem.fromJson(now().toJson())))
        // Damaged in many places since: how much there's to do, and how long it takes.
        toasts.clear(); damage(file, *(2..32 step 2).toList().toIntArray()); pause = 12
        choose("Check for damage"); val repaired = watch(); isRight(); println("RESULT " + repaired.filterIndexed { i, _ -> i % (repaired.size / 8 + 1) == 0 })
        assertTrue("$repaired", repaired.any { Regex("Repairing: Under a minute left · \\d+% · \\d+ damaged parts? to go · [\\d.]+ .B/s").matches(it) })
        assertEquals("16 damaged parts repaired", DownloadStatusText.damage(now())); until("it says so") { toasts.isNotEmpty() }; assertEquals("\"Film\" is repaired: 16 damaged parts fetched again.", toasts.single())
        assertNull(now().mending); assertEquals("Ready", DownloadStatusText.tag(now()).first)
    }

    /** Nobody has noticed, and somebody watches it: it's compared by itself, and once something is found, they're told how long that takes; in the end that it's done. */
    @Test fun whileItsWatched() {
        val places = (2..32 step 2).toList().toIntArray(); val file = finished("watched", 40 * mb, *places); pause = 80; OfflineDownloads.setWatching(this, "d")
        try {
            OfflineDownloads.compareOnce("d"); until("it's found") { now().repair }; assertEquals(16, now().damaged); assertTrue("$toasts", toasts.isEmpty())
            until("they're told") { toasts.isNotEmpty() }; assertTrue("$toasts", Regex("This download is damaged in places\\. It's being repaired while you watch: (under a minute|\\d+ min) left\\.").matches(toasts.single()))
            Thread.sleep(1_500); assertEquals("once", 1, toasts.size); pause = 0; watch(); isRight(); until("it says so") { toasts.size == 2 }; assertEquals("\"Film\" is repaired: 16 damaged parts fetched again.", toasts[1])
            // The player waits for it instead: it shows that by itself.
            toasts.clear(); damage(file, *places); pause = 80; OfflineDownloads.store.update("d") { it.copy(damaged = 0) }; OfflineDownloads.foundDamage("d"); thread(isDaemon = true) { runBlocking { OfflineDownloads.untilRepaired("d") } }
            until("it says how long") { "left" in said() }; Thread.sleep(1_500); assertTrue("$toasts", toasts.isEmpty()); pause = 0; watch(); isRight()
        } finally { OfflineDownloads.setWatching(this, null) }
    }

    /** Without Wi-Fi: what was found by itself isn't forgotten, it waits like any other. */
    @Test fun foundButNotNow() {
        val file = finished("not-now", 20 * mb, 4, 9); engine.allowed = true; pause = 0
        // (Its checksums come, and then the connection is gone.)
        val server = Core.server; Core.server = object : StreamingServer by server { override fun torrentFile(infoHash: String) = server.torrentFile(infoHash).also { engine.allowed = false } }
        OfflineDownloads.compareOnce("d"); until("it waits") { now().repair && now().error == "Will be repaired once you're on Wi‑Fi" }; assertEquals(2, now().damaged); assertTrue("$toasts", toasts.isEmpty())
        engine.allowed = true; Core.server = server; watch(); isRight(); assertEquals("2 damaged parts repaired", DownloadStatusText.damage(now())); assertTrue(File(file.parentFile, "checksums").exists())
    }

    /** Its checksums are here: comparing needs no internet. What's damaged waits for it, and isn't looked for twice. */
    @Test fun withoutInternet() {
        val file = finished("offline", 30 * mb); File(file.parentFile, "checksums").writeBytes(MendingTest.torrent(mb, before, film)); engine.allowed = false
        choose("Check for damage"); watch(); assertEquals("No damage found", DownloadStatusText.damage(now())); assertEquals(0, sent.get())
        assertEquals("(of what it shares with the file before it, nobody could tell)", 0, now().damaged)
        damage(file, 5, 9, 20); choose("Check for damage"); until("it waits") { now().error != null && !now().error!!.startsWith("Queued") }
        assertEquals("Ready: Will be repaired once you're on Wi‑Fi", said()); assertEquals(3, now().damaged); assertEquals(0, sent.get()); assertEquals("Stop repairing", OfflineDownloads.choices(now()).first().label)
        Thread.sleep(2_500); assertEquals("Ready: Will be repaired once you're on Wi‑Fi", said())
        engine.allowed = true; watch(); isRight(); assertEquals("3 damaged parts repaired", DownloadStatusText.damage(now())); assertEquals(DownloadRepairs.AS_SHARED, now().damaged)
    }

    /** You've changed your mind, and nobody was sending: it's over at once, and doesn't hold up the next. */
    @Test fun stoppedByHand() {
        finished("stopped", 30 * mb, 3, 7, 12, 25); silent = true
        choose("Check for damage"); until("it's at it") { said() == "Repairing: Nobody is sending right now · 0% · 4 damaged parts to go" }; assertEquals(4, now().damaged)
        choose("Stop repairing"); assertEquals("Ready: 4 parts of it are damaged · 30.0 MB", said()); Thread.sleep(1_500); assertEquals("Ready", DownloadStatusText.tag(now()).first); assertNull(now().mending); assertTrue("$toasts", toasts.isEmpty())
        silent = false; val t = System.nanoTime(); choose("Check for damage"); watch(); isRight(); assertTrue("after ${(System.nanoTime() - t) / 1_000_000} ms", System.nanoTime() - t < 8_000_000_000L)
        assertFalse("that's no trouble", "couldn't" in app.kinostash.android.data.ProblemLog.report("").lowercase())
    }

    @Test fun nobodyToSayWhatsRight() {
        finished("nobody-says", 5 * mb, checksums = false); DownloadEngine.checksumsMs = 1_200; DownloadRepairs.pauseMs = 700
        choose("Check for damage"); val all = watch(); assertTrue("$all", "Checking: Looking for someone who shares it, to compare it with" in all); assertTrue("$all", "Ready: Nobody who shares it can be reached. Next try in a minute" in all)
        assertEquals("Couldn't be checked: nobody who shares it can be reached", DownloadStatusText.damage(now())); assertEquals("nobody knows of any damage", 0, now().damaged); until("it says so") { toasts.isNotEmpty() }; assertTrue("$toasts", "couldn't be checked" in toasts.single())
    }

    /** All of it is right but for what only others could tell, and nobody is there any more: that will do. */
    @Test fun nobodySendsAnything() {
        val file = finished("silent", 12 * mb); File(file.parentFile, "checksums").writeBytes(MendingTest.torrent(mb, before, film)); silent = true; app.kinostash.android.downloads.Mending.aloneMs = 7_000
        val t = System.nanoTime(); choose("Check for damage"); val all = watch(); val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals("No damage found", DownloadStatusText.damage(now())); assertEquals(0, now().damaged); assertTrue("$ms ms, $all", ms < 15_000 && all.any { it == "Checking: Waiting for someone who shares it · 92%" })
    }

    /** All episodes of a show, one after the other; one from a link has nothing to be compared with. */
    @Test fun severalInARow() {
        finished("several-checked", 8 * mb, 3)
        for (n in 1..4) {
            val f = File(OfflineDownloads.itemDir("e$n"), "E$n.mkv").apply { parentFile.mkdirs(); writeBytes(film) }
            OfflineDownloads.store.add(DownloadItem("e$n", "Show · S1E$n", "", null, "series", "tt2", "tt2:1:$n", if (n < 4) "http://127.0.0.1:11470/$hash/1" else "https://a.host/4.mkv", hash.takeIf { n < 4 }, 1, f.name, status = DownloadStatus.COMPLETED, filePath = f.path, bytesTotal = f.length(), showName = "Show", season = 1, episode = n))
        }
        fun e(n: Int) = OfflineDownloads.store.get("e$n")!!
        assertEquals(listOf("Check for damage" to true, "Check all 3 episodes" to true), OfflineDownloads.choices(e(1)).map { it.label to (it.not == null) }); assertEquals(listOf("Check for damage" to false, "Check all 3 episodes" to true), OfflineDownloads.choices(e(4)).map { it.label to (it.not == null) })
        engine.allowed = false; OfflineDownloads.choices(e(2)).last().choose(); assertEquals(listOf(true, true, true, false), (1..4).map { e(it).repair })
        until("they wait") { (1..3).all { e(it).error == "Will be checked once you're on Wi‑Fi" } }; assertEquals(listOf("Stop checking", "Stop all 3 checks"), OfflineDownloads.choices(e(2)).map { it.label })
        pause = 1; engine.allowed = true; val lines = HashSet<String>(); until("they're all checked") { DownloadStatusText.repairs(OfflineDownloads.store.items.value)?.let(lines::add); (1..3).none { e(it).repair } }
        assertEquals(listOf("No damage found", "No damage found", "No damage found", null), (1..4).map { DownloadStatusText.damage(e(it)) }); assertTrue("$lines", lines.any { it.startsWith("Checking Show S1E1") && it.endsWith(" · 2 more after it") }); assertEquals(0, now().damaged)
        // All of them stopped.
        engine.allowed = false; OfflineDownloads.choices(e(1)).last().choose(); OfflineDownloads.choices(e(3)).last().choose(); assertTrue((1..3).none { e(it).repair })
    }

    /** One part of it is wrong whoever sends it: it's here all the same, and says so; and later it can be repaired. */
    @Test fun nobodyHasItRight() {
        begin("nobody", 36 * mb); always = setOf(500); add()
        until("it's here") { now().status == DownloadStatus.COMPLETED }
        assertEquals(1, now().damaged); assertEquals("Part of it is damaged", DownloadStatusText.damage(now())); assertTrue("damaged" in DownloadStatusText.detail(now()))
        always = emptySet(); OfflineDownloads.repair("d"); until("repaired") { !now().repair }; isRight(); assertEquals("1 damaged part repaired", DownloadStatusText.damage(now()))
        assertNull("not for good", DownloadStatusText.damage(now(), System.currentTimeMillis() + 8 * 24 * 3600_000L))
    }
}

package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Place
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Folders, drives and files that are in use, on a real Windows (see "Build", started by hand with windows_tests). */
class WindowsPlacesTest {
    private class Engine : DownloadEngine() {
        override fun networkAllowed() = true
        override fun onIdle() = true
        override fun onActive(active: List<DownloadItem>) {}
        override fun onFinished(item: DownloadItem) {}
    }
    private val engine = Engine()
    /** The places as Windows sees them, the rest as in other tests. */
    private inner class Pc(name: String) : TestPlatform(name) {
        val real = DesktopPlatform("test")
        val usual = File(filesDir.parentFile, "Videos").apply { mkdirs() }
        var at = usual
        override val downloadsDir get() = at
        override fun downloadPlaces() = listOf(usual, at).distinct().map(::placeAt)
        override fun placeAt(dir: File) = real.placeAt(dir)
        override fun isThere(dir: File) = real.isThere(dir)
        override fun keepDownloadsIn(dir: File) { at = dir }
        override fun startDownloads() = engine.ensureRunning()
    }
    private lateinit var pc: Pc

    @Before fun setUp() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        pc = Pc("windows"); Core.init(pc); OfflineDownloads.init()
    }
    @After fun tearDown() = runBlocking { engine.standDown() }

    private fun finished(id: String): File {
        val f = File(pc.at, "$id/Film.mkv").apply { parentFile.mkdirs(); writeBytes(ByteArray(3_000_000) { it.toByte() }) }
        OfflineDownloads.store.add(DownloadItem(id, "Film", "", null, "movie", "tt$id", "tt$id", "http://127.0.0.1:9/$id", null, null, "Film.mkv", status = DownloadStatus.COMPLETED, filePath = f.path, bytesDone = 3_000_000, bytesTotal = 3_000_000, folder = pc.at.path))
        return f
    }
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what (${OfflineDownloads.store.items.value})"); Thread.sleep(50) }
    }

    @Test fun drives() {
        val real = DesktopPlatform("test"); val home = File(System.getProperty("user.home"))
        assertTrue(real.isThere(home)); assertTrue("the folder needn't be there yet", real.isThere(File(home, "no/such/folder")))
        val none = ('Q'..'Z').map { File("$it:\\") }.first { !it.exists() }
        assertFalse(real.isThere(File(none, "Films")))
        println("RESULT ${home.path}: ${real.placeAt(File(home, "Films"))}")
        assertFalse(real.placeAt(File(home, "Films")).card); assertEquals(Long.MAX_VALUE, real.placeAt(File(home, "Films")).mostPerFile)
        assertFalse("nothing can be saved there", OfflineDownloads.keepIn(File(none, "Films")))
        // The chosen drive isn't connected: the usual folder, until it is.
        real.prefs("desktop").edit().putString("downloads_dir", File(none, "Films").path).apply()
        try { assertEquals(File(none, "Films"), real.awayDownloadsDir()); assertTrue(real.downloadsDir.path, real.downloadsDir.path.endsWith("Videos\\Kinostash")) }
        finally { real.prefs("desktop").edit().remove("downloads_dir").apply() }
    }

    /** Windows doesn't delete a file that a player has open: it goes once the player lets go of it. */
    @Test fun deletedWhileItPlays() {
        val f = finished("a"); val player = Any()
        RandomAccessFile(f, "r").use {
            OfflineDownloads.setWatching(player, "a"); OfflineDownloads.delete("a"); Thread.sleep(1_500)
            assertTrue("(or this isn't what Windows does)", f.exists()); assertTrue(OfflineDownloads.store.items.value.isEmpty())
        }
        OfflineDownloads.setWatching(player, null)
        until("it's gone") { !f.parentFile.exists() }
    }

    /** Another program has it open: the copy in the new place counts, and the old one goes later. */
    @Test fun movedWhileSomethingHasItOpen() {
        val f = finished("b"); val to = File(pc.usual.parentFile, "Films"); assertTrue(OfflineDownloads.keepIn(to))
        RandomAccessFile(f, "r").use {
            OfflineDownloads.move(OfflineDownloads.elsewhere(to), to)
            until("it's in the new place") { OfflineDownloads.store.get("b")!!.folder == to.path }
            val now = File(OfflineDownloads.store.get("b")!!.filePath!!); assertTrue(now.path, now.startsWith(to)); assertEquals(3_000_000L, now.length())
        }
        OfflineDownloads.lookForPlaces()
        until("the old one is gone") { !f.parentFile.exists() }
    }

    /** A film of 1.5 GB in four parts: the disk writes it once. (On a file that's reserved first, as up to 1.22.0, Windows fills most of it with nothing before.) */
    @Test fun writtenOnce() {
        val mb = 1024 * 1024; val size = 1_500; val block = ByteArray(mb).also { java.util.Random(1).nextBytes(it) }
        // Every megabyte begins with its number.
        fun piece(i: Int) = block.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(i) }
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
            createContext("/") { ex ->
                val range = ex.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split('-'); val from = range[0].toLong(); val to = range[1].toLongOrNull() ?: (size.toLong() * mb - 1)
                ex.responseHeaders.add("Content-Range", "bytes $from-$to/${size.toLong() * mb}"); ex.sendResponseHeaders(206, to - from + 1)
                runCatching { ex.responseBody.use { o -> var at = from; while (at <= to) { val i = (at / mb).toInt(); val off = (at % mb).toInt(); val n = minOf((mb - off).toLong(), to + 1 - at).toInt(); o.write(piece(i), off, n); at += n } } }
            }
            start()
        }
        fun ask(command: String): String {
            val p = ProcessBuilder("powershell", "-NoProfile", "-EncodedCommand", java.util.Base64.getEncoder().encodeToString(command.toByteArray(Charsets.UTF_16LE))).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            return p.inputStream.bufferedReader().readText().trim().also { p.waitFor() }
        }
        // (Without what's still only in memory.)
        fun written() = ask("Write-VolumeCache ${pc.usual.absolutePath.take(1)}; (Get-CimInstance Win32_PerfRawData_PerfDisk_PhysicalDisk -Filter \"Name='_Total'\").DiskWriteBytesPersec").toLong() / mb
        fun fetch(id: String, reserved: Boolean): Long {
            val dir = File(pc.usual, id).apply { mkdirs() }; val part = File(dir, "download.part")
            if (reserved) { RandomAccessFile(part, "rw").use { it.setLength(size.toLong() * mb) }; app.kinostash.android.downloads.Segments.plan(size.toLong() * mb).save(File(dir, "download.segments")) }
            val before = written(); val began = System.currentTimeMillis(); var first = 0L; var sparse = ""
            OfflineDownloads.store.add(DownloadItem(id, "Film", "", null, "movie", "tt$id", "tt$id", "http://127.0.0.1:${server.address.port}/$id", null, null, "Film.mkv", folder = pc.usual.path)); engine.ensureRunning()
            val end = began + 240_000
            while (OfflineDownloads.store.get(id)!!.status != DownloadStatus.COMPLETED) {
                assertTrue("${OfflineDownloads.store.get(id)}", System.currentTimeMillis() < end)
                if (first == 0L && OfflineDownloads.store.get(id)!!.bytesDone > 100L * mb) { first = System.currentTimeMillis() - began; sparse = ask("fsutil sparse queryflag '${part.path}'") }
                Thread.sleep(50)
            }
            val took = System.currentTimeMillis() - began; val wrote = written() - before
            val f = File(OfflineDownloads.store.get(id)!!.filePath!!); assertEquals(size.toLong() * mb, f.length())
            RandomAccessFile(f, "r").use { r -> for (i in 0 until size) { r.seek(i.toLong() * mb); assertEquals(i, r.readInt()) } }
            println("RESULT ${if (reserved) "reserved first, as up to 1.22.0" else "now"}: $size MB in $took ms, the first 100 MB after $first ms, $wrote MB written to the disk. $sparse")
            OfflineDownloads.delete(id); until("it's deleted") { !dir.exists() }
            return wrote
        }
        try {
            fetch("warmup", reserved = false); val old = fetch("old", reserved = true); val now = fetch("new", reserved = false)
            assertTrue("$now MB written, for $size MB ($old before)", now < size * 1.4)
        } finally { server.stop(0) }
    }

    /** A USB stick (FAT32), pulled out and plugged in again. */
    @Test fun aStick() {
        val stick = System.getenv("KS_STICK")?.let(::File); assumeTrue(stick?.exists() == true)
        val films = File(stick, "Films"); val place = pc.placeAt(films); println("RESULT $place")
        assertTrue(place.card); assertEquals(Place.FAT32_MOST, place.mostPerFile)
        val f = finished("c"); assertTrue(OfflineDownloads.keepIn(films)); OfflineDownloads.move(OfflineDownloads.elsewhere(films), films)
        until("it's on the stick") { OfflineDownloads.store.get("c")!!.folder == films.path && !f.parentFile.exists() }
        fun disk(what: String) { val s = File.createTempFile("stick", ".txt").apply { writeText("select vdisk file=\"${System.getenv("KS_STICK_FILE")}\"\n$what\n") }; println("RESULT $what: ${ProcessBuilder("diskpart", "/s", s.path).start().waitFor()}") }
        disk("detach vdisk"); OfflineDownloads.lookForPlaces()
        assertTrue(OfflineDownloads.isAway(OfflineDownloads.store.get("c")!!)); println("RESULT ${OfflineDownloads.missing(OfflineDownloads.store.get("c")!!)}")
        disk("attach vdisk"); until("it's back") { OfflineDownloads.lookForPlaces(); OfflineDownloads.missing(OfflineDownloads.store.get("c")!!) == null }
        OfflineDownloads.delete("c"); until("it's gone from the stick") { films.list()!!.isEmpty() }
    }
}

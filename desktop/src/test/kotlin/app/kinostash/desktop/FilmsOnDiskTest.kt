package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.server.Keeping
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.server.Window
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** How each torrent is kept: on the disk where there's room, in memory where there isn't; and what's left is cleared away. */
class FilmsOnDiskTest {
    private val gb = 1L shl 30
    private val a = "a".repeat(40); private val b = "b".repeat(40)
    private val folder: File = Files.createTempDirectory("stremio-cache").toFile()
    private var free = 100 * gb
    private var now = 1_000_000L
    private val did = ArrayList<String>()
    private val there = LinkedHashSet<String>()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())

    private val server = object : FilmsOnDisk.Local {
        override suspend fun there(): Set<String> = there.toSet()
        override suspend fun remove(hash: String) { did += "remove ${hash.take(1)}"; there -= hash }
        override suspend fun start(hash: String, trackers: List<String>, window: Window?) { did += "start ${hash.take(1)} ${window?.let { "${it.ahead shr 20} of ${it.size shr 20}" } ?: "own way"}"; there += hash }
        override suspend fun limit(bytes: Long) { did += "limit ${bytes / gb}" }
    }
    private val films = FilmsOnDisk(server, folder, scope, { free }, { now })
    /** What happened since the last look. */
    private fun done() = did.toList().also { did.clear() }
    /** As when a title's best copy is got ready, or a download begins. */
    private fun begins(hash: String, size: Long?, download: Boolean = false): Window? = runBlocking { films.windowFor(hash, size, download).also { if (hash !in there) { there += hash } } }
    private fun opens(hash: String, size: Long?, file: Int? = null) = runBlocking { films.open(hash, emptyList(), size, file) }
    private fun file(hash: String, size: Long, at: Long = now, n: Int = 0): File = File(folder, "$hash/$n").also { it.parentFile.mkdirs(); RandomAccessFile(it, "rw").use { f -> f.setLength(size) }; it.setLastModified(at) }

    @Before fun setUp() { Core.init(TestPlatform("filmsondisk")); OfflineDownloads.init(); OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) } }
    @After fun tearDown() { OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) }; folder.deleteRecursively() }

    @Test fun onTheDiskWithRoomForIt() {
        assertNull("the server's own way", begins(a, 20 * gb))
        opens(a, 20 * gb)
        assertEquals(listOf("limit 2"), done())
        opens(a, 20 * gb); assertEquals("again: as it is", emptyList<String>(), done())
        // One that wasn't got ready before is there before the player reads.
        opens(b, 4 * gb); assertEquals(listOf("start b own way"), done())
    }

    @Test fun inMemoryWithoutRoom() {
        free = 25 * gb
        assertEquals("16 GB would leave 9", Keeping.IN_MEMORY, begins(a, 16 * gb))
        opens(a, 16 * gb)
        assertEquals("the server isn't to get all of it at once", listOf("limit 0"), done())
        assertNull("15 GB leave 10", begins(b, 15 * gb))
        // Nobody says how big: 8 GB are counted.
        free = 17 * gb; there.clear(); now += Keeping.SOON_MS + 1
        assertEquals(Keeping.IN_MEMORY, begins(a, null)); assertNull(begins(b, 7 * gb))
        // What's there of it already needs no more room. (And what's no use any more goes.)
        there.clear(); now += Keeping.SOON_MS + 1; val f = file(a, 6 * gb)
        assertNull(begins(a, 12 * gb)); assertTrue(f.exists())
        there.clear(); now += Keeping.SOON_MS + 1; free = 9 * gb
        assertEquals(Keeping.IN_MEMORY, begins(a, 12 * gb)); assertFalse(f.exists())
    }

    /** Got ready to be played, and then the drive fills up before you press Play: its files go, too. */
    @Test fun startedAfreshWhenTheRoomIsGone() {
        begins(a, 20 * gb); val f = file(a, 1 * gb); there -= a; now += Keeping.SOON_MS + 1
        free = 12 * gb
        opens(a, 20 * gb)
        assertEquals(listOf("limit 0", "start a 165 of 256"), done()); assertFalse(f.exists())
        // It goes on like that, also with more room again.
        free = 100 * gb; opens(a, 20 * gb); assertEquals(emptyList<String>(), done())
    }

    /** One episode after the other from the same torrent: those you've watched make room for the next. */
    @Test fun episodesOfAPack() {
        free = 20 * gb; opens(a, 3 * gb, 1); file(a, 3 * gb, n = 1); free -= 3 * gb; done()
        opens(a, 3 * gb, 2); assertEquals("fits", emptyList<String>(), done()); val two = file(a, 3 * gb, n = 2); free -= 3 * gb
        opens(a, 3 * gb, 2); assertEquals("it's there already", emptyList<String>(), done())
        // 14 GB free, and 5 more to come. (Its files count once they're gone.)
        val watched = object { var on = true }
        val films = FilmsOnDisk(server, folder, scope, { if (watched.on && !two.exists()) { watched.on = false; free += 6 * gb }; free }, { now })
        runBlocking { films.open(a, emptyList(), 5 * gb, 3) }
        assertEquals("on the disk again", listOf("remove a", "limit 2", "start a own way"), done()); assertFalse(two.exists())
        // Not even that is enough for a big one.
        free = 12 * gb; runBlocking { films.open(a, emptyList(), 5 * gb, 4) }
        assertEquals(listOf("remove a", "limit 0", "start a 165 of 256"), done())
    }

    @Test fun itFillsUpWhileItPlays() {
        begins(a, null); opens(a, null); val f = file(a, 30 * gb); films.playing(this, a); done()
        free = 1 * gb
        runBlocking { films.toMemory(a, listOf("t")) }
        assertEquals(listOf("limit 0", "remove a", "start a 165 of 256"), done()); assertFalse("room again", f.exists())
        runBlocking { films.toMemory(a, listOf("t")) }; assertEquals("once is enough", emptyList<String>(), done())
    }

    /** A title's page gets its best copy ready; then you download it. */
    @Test fun aDownloadThatWasGotReadyToBePlayed() {
        assertNull(begins(a, 20 * gb))
        assertNull("plenty of room, also for the server's copy: watching it meanwhile begins at once", begins(a, 20 * gb, download = true))
        assertEquals(emptyList<String>(), done())
        free = 45 * gb
        assertEquals("not for both", Window.DOWNLOAD, begins(a, 20 * gb, download = true))
        assertEquals(listOf("remove a"), done())
        assertEquals(Window.DOWNLOAD, begins(a, 20 * gb, download = true)); assertEquals(emptyList<String>(), done())
        // You watch it while it downloads: VLC needs more ahead than that.
        opens(a, 20 * gb); assertEquals(listOf("remove a", "limit 2", "start a own way"), done())
        // The download that goes on in between leaves the film alone.
        films.playing(this, a)
        begins(a, 20 * gb, download = true); assertEquals(emptyList<String>(), done())
        films.playing(this, null)
        begins(a, 20 * gb, download = true); assertEquals(listOf("remove a"), done())
    }

    @Test fun clearedAwayWhenYoureDone() {
        begins(a, 5 * gb); opens(a, 5 * gb); films.playing(this, a); done()
        runBlocking { films.left(a) }; assertEquals("it still plays", listOf("limit 2"), done())
        films.playing(this, null)
        val d = OfflineDownloads.enqueue(StreamItem("A", "x", "", a, 0, null, emptyList(), null), DownloadMeta("F", null, "movie", "tt1", "tt1", "F"))!!
        runBlocking { films.left(a) }; assertEquals("it's being downloaded", listOf("limit 2"), done())
        OfflineDownloads.store.remove(d.id)
        runBlocking { films.left(a) }; assertEquals("told again, the server looks what's too much", listOf("remove a", "limit 2"), done())
        free = 6 * gb; runBlocking { films.left(b) }; assertEquals("nothing stays when there's little room", listOf("limit 0"), done())
        runBlocking { films.started() }; assertEquals(listOf("limit 0"), done())
    }

    @Test fun whatStaysOnTheDisk() {
        fun left() = folder.list().orEmpty().map { it[0] }.sorted().joinToString("")
        fun h(c: Char) = "$c".repeat(40)
        file(h('1'), 25 * gb, 9_000_000); file(h('2'), 1 * gb, 8_000_000); file(h('3'), gb / 2, 7_000_000); file(h('4'), 1 * gb, 6_000_000); file(h('5'), gb / 4, 5_000_000)
        File(folder, "something else").mkdirs()
        films.trim(); assertEquals("the latest that fit into 2 GB, and nothing that isn't a torrent's", "235s", left())
        free = 3 * gb; films.trim(); assertEquals("s", left())
    }

    /** The name of a torrent comes from an addon. */
    @Test fun nothingElseIsEverDeleted() {
        val mine = File(folder.parentFile, "mine-${System.nanoTime()}").apply { mkdirs(); File(this, "x").writeText("x") }
        free = 1 * gb
        for (evil in listOf("../${mine.name}", mine.path, "..", "", "a".repeat(39) + "/")) { opens(evil, 5 * gb); runBlocking { films.toMemory(evil, emptyList()) } }
        assertTrue(File(mine, "x").exists() && folder.exists()); mine.deleteRecursively()
    }

    /** On the phone: the server has 45 MB in any case, and a download needs to look less far ahead of each of its four places. */
    @Test fun onThePhone() {
        val keeping = object : Keeping(server, { now }) { var plays = false; override fun isPlayed(hash: String) = plays }
        fun w(download: Boolean) = runBlocking { keeping.windowFor(a, 5 * gb, download).also { there += a } }
        assertNull(w(false)); assertNull(w(false)); assertEquals(emptyList<String>(), done())
        assertEquals(Window.DOWNLOAD, w(true)); assertEquals("started afresh", listOf("remove a"), done())
        assertEquals("to be played, it's fine as it is", Window.DOWNLOAD, w(false)); assertEquals(Window.DOWNLOAD, w(true)); assertEquals(emptyList<String>(), done())
        // Gone by itself (nobody read from it), and started again by a player.
        there.clear(); now += Keeping.SOON_MS + 1; assertNull(w(false))
        keeping.plays = true; assertNull("not under the player's feet", w(true)); assertEquals(emptyList<String>(), done())
    }

    @Test fun saidWhenItsStarted() {
        val body = JSONObject(ServerUrls.createBody(a, emptyList(), window = Window.DOWNLOAD))
        assertEquals("memory", body.getJSONObject("circularBuffer").getString("type")); assertEquals(45L shl 20, body.getJSONObject("circularBuffer").getLong("size")); assertEquals(8L shl 20, body.getLong("buffer"))
        assertTrue("four of them fit in, with something to spare", 4 * Window.DOWNLOAD.ahead <= Window.DOWNLOAD.size * 3 / 4)
        assertFalse("circularBuffer" in ServerUrls.createBody(a, emptyList()))
        fun size(subtitle: String) = DownloadStatusText.size(DownloadItem("x", "T", subtitle, null, "movie", "tt1", "tt1", "http://x", null, null, null))
        assertEquals((1.4 * gb).toLong(), size("1080P · 1.4 GB · Torrentio")); assertEquals(700L shl 20, size("700 MB · A")); assertNull(size("1080P · Torrentio"))
    }
}

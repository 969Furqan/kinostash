package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.ui.HomeRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class EmptyRowsTest {
    private fun row(k: String) = HomeRows.Row("t-$k", HomeRows.Kind.CATALOG, "movie", k, "x")
    private fun shown(rows: List<HomeRows.Row>, tab: String = "", now: Long) = HomeRows.shown(rows, tab, now).map { it.key }

    @Before fun setUp() { Core.init(TestPlatform("rows")); app.kinostash.android.downloads.OfflineDownloads.init() }

    @Test fun emptyRowsLeaveHomeUntilRetryOrRefresh() {
        val rows = listOf(row("a"), row("b"), row("c"))
        HomeRows.markEmpty("", row("b"), now = 1_000)
        assertEquals(listOf("t-a", "t-c"), shown(rows, now = 2_000))
        // Only on that tab.
        assertEquals(3, HomeRows.shown(rows, "movie", now = 2_000).size)
        // Asked again after a while.
        val later = 1_000L + 10 * 60_000
        assertEquals(3, shown(rows, now = later).size)
        HomeRows.markEmpty("", row("b"), now = later) // still nothing: out again
        assertEquals(listOf("t-a", "t-c"), shown(rows, now = later + 1_000))
        HomeRows.markFilled("", row("b"))
        assertEquals(3, shown(rows, now = 2_000).size)
    }

    /** Rows of your own things don't wait: there may be something as soon as you've watched or added something. */
    @Test fun yourOwnRowsComeBackAtOnce() {
        val upNext = HomeRows.Row("up_next", HomeRows.Kind.UP_NEXT, "series", "Up next", "")
        val because = HomeRows.Row("because:series", HomeRows.Kind.BECAUSE, "series", "Because you watched…", "")
        val library = HomeRows.Row("library:movie", HomeRows.Kind.LIBRARY, "movie", "Unwatched in your library", "")
        val rows = listOf(upNext, because, library)
        rows.forEach { HomeRows.markEmpty("own", it, now = 1_000) }
        assertEquals(emptyList<String>(), shown(rows, "own", 2_000))
        Core.library.add(LibraryItem("tt900001", "movie", "Added now", null, 1_000))
        assertEquals(listOf("library:movie"), shown(rows, "own", 2_000))
        Core.history.update(WatchEntry("tt900002:1:1", "tt900002", "series", "Show", null, "S1E1", 1_795_000, 1_800_000, 1_500), force = true)
        assertEquals(rows.map { it.key }, shown(rows, "own", 2_000))
        rows.forEach { HomeRows.markEmpty("own", it, now = 2_500) } // (the only episode there is)
        assertEquals(emptyList<String>(), shown(rows, "own", 3_000))
    }

    /** Refreshing while a row loads calls that load off: that isn't the answer "nothing here", which hid the row for ten minutes. */
    @Test fun aLoadCalledOffIsNoAnswer() = FakeAddons().use { addons ->
        val a = addons.addon("Slow", """{"resources":["catalog"],"catalogs":[{"type":"movie","id":"calledoff","name":"Slow row"}]}""")
        a.answer("/catalog/movie/calledoff.json", """{"metas":[{"id":"tt900003","type":"movie","name":"There all along"}]}""", afterMs = 700)
        addons.install()
        val slow = HomeRows.forTab(Core.addons.addons.value, "").single { "calledoff" in it.key }
        runBlocking {
            var answer: HomeRows.Loaded? = null
            val first = launch(Dispatchers.IO) { answer = HomeRows.load(slow) }
            delay(200); first.cancelAndJoin()
            assertNull(answer)
            assertEquals(listOf("There all along"), HomeRows.load(slow).items.map { it.name })
        }
    }

    /** Just opened, and an addon that takes its time: its row is there with what it had the last time (on the TV you can go to it, too). */
    @Test fun aRowIsThereBeforeItsAddonAnswers() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { x ->
                if (asked.incrementAndGet() > 1) Thread.sleep(1_200)
                val b = """{"metas":[{"id":"tt900004","type":"movie","name":"Answer ${asked.get()}"}]}""".toByteArray()
                x.responseHeaders.add("Cache-Control", "max-age=0"); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
            }
            executor = java.util.concurrent.Executors.newCachedThreadPool(); start()
        }
        try {
            val manifest = org.json.JSONObject("""{"id":"kept","name":"Kept","version":"1","types":["movie"],"resources":["catalog"],"catalogs":[{"type":"movie","id":"kept","name":"Kept row"}]}""")
            val addon = app.kinostash.android.data.AddonClient.parseManifest("http://127.0.0.1:${server.address.port}/manifest.json", manifest)
            val row = HomeRows.forTab(listOf(addon), "").single { it.addon != null }
            fun names(l: HomeRows.Loaded?) = l?.items?.map { it.name }
            runBlocking {
                assertEquals(listOf("Answer 1"), names(HomeRows.load(row)))
                // (Opened anew: nothing in memory.)
                (app.kinostash.android.ui.HomeTabs::class.java.getDeclaredField("rows").apply { isAccessible = true }.get(app.kinostash.android.ui.HomeTabs) as MutableMap<*, *>).clear()
                assertNull(HomeRows.initial(row))
                assertEquals(listOf("Answer 1"), names(HomeRows.lastKnown(row)))
                val loading = launch(Dispatchers.IO) { assertEquals(listOf("Answer 2"), names(HomeRows.load(row))) }
                delay(300)
                assertEquals("while it loads", listOf("Answer 1"), names(HomeRows.initial(row)))
                loading.join()
                assertEquals(listOf("Answer 2"), names(HomeRows.initial(row)))
            }
        } finally { server.stop(0) }
    }
}

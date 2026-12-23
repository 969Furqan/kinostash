package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.GoOn
import app.kinostash.android.data.GoingOn
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** What you could go on watching, for places outside the app: what's in it, when it changes, and what Windows makes of it. */
class GoingOnTest {
    private val shown = CopyOnWriteArrayList<List<GoOn>>()
    private val now = System.currentTimeMillis(); private val hour = 3_600_000L

    @Before fun setUp() {
        Core.init(object : TestPlatform("going-on-${System.nanoTime()}") { override suspend fun goingOn(list: List<GoOn>) { shown += list } }); OfflineDownloads.init()
    }
    @After fun tearDown() { GoingOn.on = true }

    private fun saw(id: String, video: String, name: String, label: String?, minutes: Int, of: Int, hoursAgo: Int) =
        Core.history.update(WatchEntry(video, id, if (label == null) "movie" else "series", name, null, label, minutes * 60_000L, of * 60_000L, now - hoursAgo * hour), force = true)
    private fun show(id: String, name: String, parts: Int, out: Int = parts) = MetaCache.put(MetaDetail(
        id, "series", name, null, null, null, null, null, null, emptyList(), null,
        (1..parts).map { Video("$id:1:$it", "Part $it", 1, it, if (it <= out) "2020-01-0${it}T00:00:00.000Z" else "2099-01-01T00:00:00.000Z", null) },
    ))
    private fun list() = runBlocking { GoingOn.list() }

    @Test fun whatThereIsToGoOnWith() {
        saw("tt901", "tt901", "A film", null, 40, 120, hoursAgo = 5)
        saw("tt902", "tt902:2:3", "Halfway", "S2E3 · The one", 10, 45, hoursAgo = 2)
        show("tt903", "Next one's out", 3); saw("tt903", "tt903:1:1", "Next one's out", "S1E1 · Part 1", 44, 45, hoursAgo = 1)
        show("tt904", "All seen", 1); saw("tt904", "tt904:1:1", "All seen", "S1E1", 44, 45, hoursAgo = 3)
        show("tt905", "Next week", 2, out = 1); saw("tt905", "tt905:1:1", "Next week", "S1E1", 44, 45, hoursAgo = 4)
        saw("tt906", "tt906", "Seen to its end", null, 119, 120, hoursAgo = 6)
        val l = list()
        assertEquals(listOf("series|tt903|tt903:1:2", "series|tt902|tt902:2:3", "movie|tt901|tt901"), l.map { it.link })
        assertEquals(listOf("S1E2", "S2E3", null), l.map { it.number }); assertEquals(listOf("Part 2", "The one", null), l.map { it.part })
        assertEquals(listOf(true, false, false), l.map { it.isNext }); assertEquals(40 * 60_000L, l.last().positionMs)
        assertEquals(Triple("series", "tt903", "tt903:1:2"), GoOn.read(l.first().link)); assertNull(GoOn.read("series|tt903")); assertNull(GoOn.read("a||b"))
        // Taken off Continue watching in the app: it's off here, too.
        Core.history.dismissContinue("tt902"); assertEquals(listOf("tt903", "tt901"), list().map { it.metaId })
    }

    /** The next episodes come from the addons: without internet they stay what they were, as long as that makes sense. */
    @Test fun withoutInternet() {
        File(Core.platform.profileDir, "going_on.json").writeText("""[{"id":"tt911","video":"tt911:1:2","name":"Known show","poster":null,"s":1,"e":2,"part":"Two"}]""")
        saw("tt911", "tt911:1:1", "Known show", "S1E1", 44, 45, hoursAgo = 1)
        list().single().let { assertEquals("series|tt911|tt911:1:2", it.link); assertEquals("Two", it.part); assertEquals(now - hour, it.at) }
        assertEquals("and still the next time", 1, list().size)
        saw("tt911", "tt911:1:2", "Known show", "S1E2", 44, 45, hoursAgo = 0)
        assertEquals(emptyList<GoOn>(), list())
    }

    @Test fun itIsToldWhenItChanges() {
        val job = GoingOn.start()
        fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!ok()) { assertTrue("Never: $what ($shown)", System.currentTimeMillis() < end); Thread.sleep(50) } }
        try {
            // A few seconds of it are nothing to go on with yet; the rest of its first minute is.
            fun at(seconds: Int) = Core.history.update(WatchEntry("tt921", "tt921", "movie", "A film", null, null, seconds * 1_000L, 120 * 60_000L, now - hour), force = true)
            at(5); until("it was looked at") { shown.isNotEmpty() }; Thread.sleep(2_500); assertEquals(emptyList<GoOn>(), shown.last())
            at(50); until("the film is there") { shown.last().map { it.metaId } == listOf("tt921") }
            saw("tt921", "tt921", "A film", null, 40, 120, hoursAgo = 1)
            until("where you are now") { shown.last().singleOrNull()?.positionMs == 40 * 60_000L }
            val told = shown.size
            // It plays: every few seconds its place is written down, which is no news.
            repeat(10) { Core.history.update(WatchEntry("tt921", "tt921", "movie", "A film", null, null, 40 * 60_000L + it * 1_000, 120 * 60_000L, now - hour)); Thread.sleep(50) }
            Thread.sleep(2_800); assertEquals(told, shown.size)
            GoingOn.on = false; until("it's switched off") { shown.last().isEmpty() }
            GoingOn.on = true; until("and on") { shown.last().size == 1 }
        } finally { job.cancel() }
    }

    /** The list was made a while ago, and you've gone on elsewhere: it plays what's up now. */
    @Test fun whatIsUpByNow() {
        val addons = FakeAddons(); val played = CopyOnWriteArrayList<String>()
        Core.player = object : PlayerLauncher { override fun play(req: PlayRequest) { played += req.videoId }; override fun playDownload(d: DownloadItem) {} }
        try {
            show("tt931", "Show", 5); addons.streams("Quick").apply { (1..5).forEach { has("series", "tt931:1:$it", "Show S01E0$it 1080p" to 50) } }; addons.install()
            fun goOn(video: String): String { played.clear(); assertNull(runBlocking { TitleActions.goOn("series", "tt931", video) }); return played.single() }
            assertEquals("tt931:1:2", goOn("tt931:1:2"))
            saw("tt931", "tt931:1:1", "Show", "S1E1", 44, 45, 3); saw("tt931", "tt931:1:2", "Show", "S1E2", 44, 45, 2)
            assertEquals("the next one", "tt931:1:3", goOn("tt931:1:2"))
            saw("tt931", "tt931:1:4", "Show", "S1E4", 20, 45, 1)
            assertEquals("the one you're in the middle of", "tt931:1:4", goOn("tt931:1:2"))
        } finally { addons.close() }
    }

    @Test fun theListOnWindowsTaskbar() {
        val list = listOf(
            GoOn("series", "tt1", "tt1:1:3", "Zoë's Show", null, 1, 3), GoOn("movie", "tt2", "tt2", "Big Film", null, positionMs = 1),
            GoOn("movie", "file:C:\\Films\\a b.mkv", "file:C:\\Films\\a b.mkv", "a b", null, positionMs = 1), GoOn("movie", "url:https://x/y.mkv?k=1", "url:https://x/y.mkv?k=1", "y", null, positionMs = 1),
        )
        val lines = JumpList.lines(list)
        assertEquals(listOf("Zoë's Show · S1E3", "Big Film", "a b", "y"), lines.map { it.title })
        assertEquals(listOf("goon:series|tt1|tt1:1:3", "goon:movie|tt2|tt2", "C:\\Films\\a b.mkv", "https://x/y.mkv?k=1"), lines.map { it.argument })
        assumeTrue("the rest needs Windows itself", System.getProperty("os.name").startsWith("Windows"))
        val kept = File(System.getenv("APPDATA"), "Microsoft\\Windows\\Recent\\CustomDestinations"); val before = kept.list().orEmpty().toSet()
        val whose = "Kinostash.Test.${System.nanoTime()}"; val exe = "C:\\Windows\\notepad.exe"
        fun file() = kept.listFiles().orEmpty().filter { it.name !in before }
        fun has(text: String) = file().any { f -> f.readBytes().toString(Charsets.ISO_8859_1).contains(text.toByteArray(Charsets.UTF_16LE).toString(Charsets.ISO_8859_1)) }
        assertTrue(JumpList.show(lines, exe, whose))
        println("RESULT Windows keeps the list in ${file().map { "${it.name} (${it.length()} bytes)" }}")
        lines.forEach { assertTrue("${it.title} in it", has(it.title)); assertTrue("${it.argument} in it", has("\"${it.argument}\"")) }
        assertTrue(has("Continue watching"))
        assertTrue(JumpList.show(lines.drop(1), exe, whose)); assertTrue(!has("Zoë's Show") && has("Big Film"))
        assertTrue(JumpList.show(emptyList(), exe, whose)); assertTrue("${file()}", !has("Big Film"))
    }
}

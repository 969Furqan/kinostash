package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Notice
import app.kinostash.android.data.Video
import app.kinostash.android.data.WaitingList
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** "Tell me when it's there": what there are no copies of is looked for now and then, and told about once when there are. */
class WaitingListTest {
    private val addons = FakeAddons()
    private val quick = addons.streams("Quick")
    private val platform = TestPlatform("waiting")
    private val hour = 3600_000L; private val t0 = 1_800_000_000_000L
    private fun video(n: Int) = Video("tt9:1:$n", "Part $n", 1, n, null, null)
    private val show = MetaDetail("tt9", "series", "A Show", null, null, null, null, "2026-", null, emptyList(), null, (1..5).map(::video))
    private val film = MetaDetail("tt8", "movie", "A Film", null, null, null, null, "2027", null, emptyList(), null, emptyList())
    private val list get() = Core.waiting
    private fun look(at: Long) = runBlocking { list.look(at) }

    @Before fun setUp() {
        Core.init(platform); OfflineDownloads.init(); addons.install()
        for (v in listOf("movie/tt8", "series/tt9:1:1", "series/tt9:1:2", "series/tt9:1:3")) quick.answer("/stream/$v.json", """{"streams":[]}""")
    }
    @After fun tearDown() = addons.close()

    @Test fun toldOnceItsThere() {
        list.add(film, null, t0); list.add(film, null, t0); assertEquals(1, list.entries.value.size)
        assertEquals("not again right away", emptyList<Notice>(), look(t0 + hour)); assertEquals(0, quick.asked.count { "/stream/" in it })
        assertEquals(emptyList<Notice>(), look(t0 + 6 * hour)); assertEquals(1, quick.asked.count { "/stream/" in it }); assertEquals(t0 + 6 * hour, list.entries.value.single().lookedAt)
        // Closed and opened again, it's still waited for.
        assertEquals(list.entries.value, WaitingList(platform).entries.value)
        quick.has("movie", "tt8", "A Film 1080p" to 40)
        val n = look(t0 + 12 * hour).single()
        assertEquals(listOf(Notice.Kind.AVAILABLE, "Now available: A Film", "You can watch it now", "movie", "tt8", Notice.Watch("tt8", null), listOf("tt8")), listOf(n.kind, n.title, n.text, n.metaType, n.metaId, n.watch, n.download))
        assertTrue(list.entries.value.isEmpty()); assertEquals(emptyList<Notice>(), look(t0 + 24 * hour)); assertTrue(WaitingList(platform).entries.value.isEmpty())
    }

    @Test fun episodesOfAShowTogether() {
        for (n in 1..3) list.add(show, video(n), t0)
        for (n in 1..2) quick.has("series", "tt9:1:$n", "A Show 1080p $n" to 9)
        val n = look(t0 + 6 * hour).single()
        assertEquals(listOf("Now available: A Show", "S1E1, S1E2", Notice.Watch("tt9:1:1", "S1E1"), listOf("tt9:1:1", "tt9:1:2")), listOf(n.title, n.text, n.watch, n.download))
        assertEquals(listOf("tt9:1:3"), list.entries.value.map { it.videoId })
        quick.has("series", "tt9:1:3", "A Show 1080p 3" to 9); assertEquals("S1E3 · Part 3", look(t0 + 12 * hour).single().text)
    }

    @Test fun whatIsNoReasonToTell() {
        // A recording from a cinema, only a page elsewhere, or no answer at all: it's still waited for.
        list.add(film, null, t0)
        quick.answer("/stream/movie/tt8.json", """{"streams":[{"name":"A Film CAM","title":"A.Film.2027.HDCAM.x264.mkv\n👤 900","infoHash":"${"a".repeat(40)}"},{"name":"Netflix","externalUrl":"https://www.netflix.com/title/1"}]}""")
        assertEquals(emptyList<Notice>(), look(t0 + 6 * hour)); assertEquals(1, list.entries.value.size)
        quick.down = true; assertEquals(emptyList<Notice>(), look(t0 + 12 * hour)); assertEquals("so it's looked for the next time", t0 + 6 * hour, list.entries.value.single().lookedAt); quick.down = false
        // Seen meanwhile, or half a year gone by: no longer.
        list.add(show, video(1), t0); quick.has("series", "tt9:1:1", "A Show 1080p" to 9); Core.history.setWatched(listOf(app.kinostash.android.data.WatchEntry("tt9:1:1", "tt9", "series", "A Show", null, null, 1, 1, t0)), true)
        assertEquals(emptyList<Notice>(), look(t0 + 20 * hour)); assertEquals(listOf("tt8"), list.entries.value.map { it.videoId })
        look(t0 + 210 * 24 * hour); assertTrue(list.entries.value.isEmpty())
    }
}

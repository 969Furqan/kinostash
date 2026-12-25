package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Notice
import app.kinostash.android.data.Video
import app.kinostash.android.data.WaitingList
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.TellMe
import app.kinostash.android.ui.TitleActions
import app.kinostash.android.ui.Undo
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** "Tell me when it's there": what there are no copies of is looked for now and then, and told about once when there are. */
class WaitingListTest {
    private val addons = FakeAddons()
    private val quick = addons.streams("Quick")
    private class Phone : TestPlatform("waiting") { var may = true; override fun mayNotify() = may }
    private val platform = Phone()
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

    /** The system doesn't let the app say so: then it's said in the app, once, also after it was closed. */
    @Test fun saidInTheAppInstead() {
        platform.may = false; list.add(film, null, t0); list.add(show, video(1), t0); list.add(show, video(2), t0)
        quick.has("movie", "tt8", "A Film 1080p" to 40); for (n in 1..2) quick.has("series", "tt9:1:$n", "A Show 1080p $n" to 9)
        assertEquals(emptyList<Notice>(), look(t0 + 6 * hour)); assertEquals(3, list.entries.value.count { it.there })
        val again = WaitingList(platform); assertEquals("Now available: A Film", again.untold()!!.title); assertEquals("S1E1, S1E2", again.untold()!!.text); assertNull(again.untold()); assertTrue(WaitingList(platform).entries.value.isEmpty())
        TellMe.here(Notice.available(listOf(WaitingList.Entry("series", "tt9", "tt9:1:1", "A Show", "S1E1 · Part 1", 0)))); assertEquals("Now available: A Show · S1E1 · Part 1" to "Open", Undo.pending.value!!.let { it.message to it.button })
        Undo.undo(); assertEquals("tt9", app.kinostash.android.ui.Incoming.item?.title?.item?.id); app.kinostash.android.ui.Incoming.done()
        TellMe.here(Notice.available(listOf(WaitingList.Entry("movie", "tt8", "tt8", "A Film", null, 0)))); assertEquals("Now available: A Film", Undo.pending.value!!.message); Undo.expire(Undo.pending.value!!)
    }

    /** Play on a title's page finds nothing: the bar says so, and has the button for it. */
    @Test fun playOffersIt() = runBlocking {
        app.kinostash.android.data.Connectivity.ask = { true }
        TitleActions.playOrTell(film, null)
        val offer = Undo.pending.value!!; assertEquals("No streams found" to "Tell me when it's there", offer.message to offer.button); assertTrue(list.entries.value.isEmpty())
        Undo.undo(); assertEquals(listOf("tt8"), list.entries.value.map { it.videoId }); assertNull(Undo.pending.value)
        TitleActions.playOrTell(film, null); assertNull("it's waited for already", Undo.pending.value)
        // It's to be had elsewhere, or somebody hasn't answered: that's no reason to wait for it.
        quick.answer("/stream/series/tt9:1:1.json", """{"streams":[{"name":"Netflix","externalUrl":"https://www.netflix.com/title/1"}]}"""); TitleActions.playOrTell(show, video(1)); assertNull(Undo.pending.value)
        quick.down = true; TitleActions.playOrTell(show, video(2)); assertNull(Undo.pending.value)
        assertEquals(listOf("tt8"), list.entries.value.map { it.videoId })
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

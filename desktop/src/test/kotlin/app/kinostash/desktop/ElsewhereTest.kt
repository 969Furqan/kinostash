package app.kinostash.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.FakeServer
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.Video
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.Elsewhere
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.StreamsScreen
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Nothing to play here: where it can be watched instead, why there's nothing, and a link of your own for it. */
class ElsewhereTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private val opened = java.util.Collections.synchronizedList(ArrayList<String>())
    private val server = FakeServer()
    private val hub = addons.addon("Hub", """{"resources":[{"name":"stream","types":["movie","series"],"idPrefixes":["tt"]}],"catalogs":[]}""")
    private val pages = addons.addon("Pages", """{"resources":[{"name":"meta","types":["movie","series"],"idPrefixes":["tmdb:"]}],"catalogs":[]}""")
    private val show = "tmdb:323839"

    @Before fun setUp() {
        Core.init(object : TestPlatform("elsewhere") { override fun openUrl(url: String) { opened += url } }); app.kinostash.android.downloads.OfflineDownloads.init(); Core.server = server; addons.install()
        pages.answer("/meta/series/$show.json", JSONObject().put("meta", JSONObject().put("id", show).put("type", "series").put("name", "Oriental Martial Academy").put("country", "China").put("genres", JSONArray(listOf("Animation")))
            .put("videos", JSONArray((1..25).map { FakeAddons.episode(show, 1, it, released = "2026-07-16T00:00:00.000Z") }))).toString())
    }
    @After fun tearDown() = addons.close()

    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(what: String, ok: () -> Boolean) = try { rule.waitUntil(8_000) { ok() } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    private fun picture(name: String) = System.getenv("KS_SHOTS")?.let { File(it, "$name.png").writeBytes(Image.makeFromBitmap(rule.onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes) }

    @Test fun pagesAndAppsComeAlong() = runBlocking {
        hub.answer("/stream/movie/tt1375666.json", """{"streams":[
            {"name":"Netflix","title":"Subscription","externalUrl":"https://www.netflix.com/title/1","androidTvUrl":"intent://www.netflix.com/watch/1#Intent;package=com.netflix.ninja;scheme=https;end"},
            {"name":"Netflix","title":"Subscription","externalUrl":"https://www.netflix.com/title/1"},
            {"name":"YouTube","ytId":"abc"},{"name":"Bad","externalUrl":"file:///etc/passwd"},{"name":"Bad","externalUrl":"intent://x#Intent;end"},
            {"name":"Film 1080p","infoHash":"${"a".repeat(40)}","externalUrl":"https://example.org/"},{"name":"Nothing"}]}""")
        val l = Core.addons.streams("movie", "tt1375666")
        assertEquals(listOf("Film 1080p", "Netflix", "YouTube"), l.map { it.name }); assertEquals(listOf(true, false, false), l.map { it.isPlayable })
        assertEquals(listOf(null, "https://www.netflix.com/title/1", "https://www.youtube.com/watch?v=abc"), l.map { it.page }); assertTrue(l[1].tvPage!!.startsWith("intent:")); assertNull(l[2].tvPage)
        assertEquals("Subscription  ·  Hub", Elsewhere.about(l[1])); Elsewhere.open(l[1]); assertEquals(listOf("https://www.netflix.com/title/1"), opened)
        // Play doesn't take one of them, but says where it is.
        hub.answer("/stream/movie/tt2.json", """{"streams":[{"name":"Netflix","externalUrl":"https://www.netflix.com/title/2"}]}""")
        assertEquals("Nothing to play here, but it's on Netflix: see its streams", TitleActions.playBest(MetaDetail("tt2", "movie", "Film", null, null, null, null, null, null, emptyList(), null, emptyList()), null))
    }

    @Test fun playSaysItToo() = runBlocking {
        val m = Core.addons.meta("series", show)!!
        assertEquals("Your addons don't know this show yet. Its list of streams has other ways to watch it.", TitleActions.playBest(m, m.videos[0]))
    }

    @Test fun whatToLookFor() {
        fun words(country: String, s: Int?, e: Int?, year: String? = "2026-") = Elsewhere.words(MetaDetail("x", "series", "A Show", null, null, null, null, year, null, emptyList(), null, emptyList(), countries = listOf(country)), e?.let { Video("v", "t", s, it, null, null) })
        assertEquals("A Show EP01", words("China", 1, 1)); assertEquals("A Show Season 2 EP12", words("China", 2, 12)); assertEquals("A Show S01E05", words("United States", 1, 5)); assertEquals("A Show 2026", words("China", null, null)); assertEquals("A Show", words("China", null, null, null))
    }

    /** As in the user's own case: a new Chinese show from a TMDB catalog. */
    @Test fun aShowNobodyCanBeAskedFor() {
        rule.setContent { KinostashTheme { Box(Modifier.fillMaxSize().background(Bg)) { StreamsScreen("series", show, "$show:1:1", {}, {}) } } }
        until("why") { there("Your addons don't know this show") && there("no entry on IMDb or Kitsu") && there("Publishers of Chinese shows") }; picture("unlisted")
        rule.onAllNodesWithText("Look on YouTube").onFirst().performClick(); assertEquals(listOf("https://www.youtube.com/results?search_query=Oriental+Martial+Academy+EP01"), opened)
        // To be told once it's there; and not any more.
        rule.onAllNodesWithText("Tell me when it's there").onFirst().performClick(); until("it's waited for") { there("You'll be told") }; assertEquals(listOf("$show:1:1" to "S1E1 · Episode 1"), Core.waiting.entries.value.map { it.videoId to it.label }); picture("waiting")
        rule.onAllNodesWithText("You'll be told · Stop").onFirst().performClick(); until("no longer") { there("Tell me when it's there") }; assertTrue(Core.waiting.entries.value.isEmpty())
        runBlocking { Core.addons.meta("series", show)!! }.let { Core.waiting.add(it, it.videos[0]) }
        // A link of your own. First something that isn't one.
        rule.onAllNodesWithText("Add a link").onFirst().performClick(); until("the dialog") { there("A magnet link, or the address of a video") }
        rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("hello"); rule.onAllNodesWithText("Add").onLast().performClick(); until("what's wrong") { there("That's no link to a video") }; picture("no-link")
        rule.onAllNodes(hasSetTextAction()).onLast().performTextInput(" magnet:?xt=urn:btih:${"b".repeat(40)}&dn=Oriental.Martial.Academy.S01E01.1080p.mkv")
        rule.onAllNodesWithText("Add").onLast().performClick(); until("it's in the list") { there("Your link") && !there("Your addons don't know") }; picture("added")
        assertEquals(1, Core.links.streams("$show:1:1").size); until("nothing to wait for") { Core.waiting.entries.value.isEmpty() }
    }

    /** All that's waited for, in one place: a press opens it, the X lets it go. */
    @Test fun whatYoureWaitingFor() {
        val at = ArrayList<String>(); fun film(id: String, name: String) = MetaDetail(id, "movie", name, null, null, null, null, null, null, emptyList(), null, emptyList())
        rule.setContent { KinostashTheme { Box(Modifier.fillMaxSize().background(Bg)) { app.kinostash.android.ui.WaitingFor { type, id -> at += "$type $id" } } } }
        assertTrue(!there("You'll be told"))
        Core.waiting.add(film("tt91", "First Film"), null); Core.waiting.add(film("tt92", "Second Film"), null); until("both") { there("First Film") && there("Second Film") && there("You'll be told when it's there") }; picture("waiting-for")
        rule.onAllNodesWithText("First Film").onFirst().performClick(); assertEquals(listOf("movie tt91"), at)
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("No longer wait for First Film")).onFirst().performClick(); until("only one") { !there("First Film") && there("Second Film") }
        assertEquals(listOf("tt92"), Core.waiting.entries.value.map { it.videoId })
    }

    @Test fun elsewhereUnderTheList() {
        hub.answer("/stream/movie/tt5.json", """{"streams":[{"name":"Film 1080p","title":"Film.1080p.mkv\n👤 20 💾 2 GB","infoHash":"${"c".repeat(40)}"},{"name":"Netflix","title":"Subscription","externalUrl":"https://www.netflix.com/title/5"}]}""")
        rule.setContent { KinostashTheme { Box(Modifier.fillMaxSize().background(Bg)) { StreamsScreen("movie", "tt5", "tt5", {}, {}) } } }
        until("both") { there("Watch it elsewhere") && there("Netflix") && there("1080p") }; picture("elsewhere")
        rule.onAllNodesWithText("Netflix").onFirst().performClick(); assertEquals(listOf("https://www.netflix.com/title/5"), opened)
        // With nothing else there, it points to that, and doesn't tell you to get another addon.
        assertEquals("Nothing to play in Kinostash", app.kinostash.android.ui.StreamsNotice.empty(emptyList(), elsewhere = true).first); assertTrue("Torrentio" !in app.kinostash.android.ui.StreamsNotice.empty(emptyList(), elsewhere = true).second)
    }

    @Test fun whichEpisodesALinkIsFor() = runBlocking {
        val item = MetaPreview(show, "series", "Oriental Martial Academy", null, "2026-"); val hash = { c: Char -> "$c".repeat(40) }
        fun magnet(c: Char, name: String?) = "magnet:?xt=urn:btih:${hash(c)}" + (name?.let { "&dn=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
        fun at(n: Int) = Core.links.streams("$show:1:$n")
        // It says which one it is, whatever it was added to.
        assertEquals("$show:1:23", (TitleFinder.add(magnet('1', "[GM-Team][国漫][东大高武学院][Oriental Martial Academy][2026][23][GB][4K HEVC 10Bit]"), item, "$show:1:1") as TitleFinder.Title).videoId); assertEquals(1, at(23).size); assertEquals(0, at(1).size)
        // A season's: each file with its episode, and on with the one it was added to.
        server.has(hash('2'), "Pack", *(1..9).map { "Pack/[GM-Team][国漫][东大高武学院][Oriental Martial Academy][2026][0$it][GB][4K HEVC 10Bit].mp4" }.toTypedArray())
        assertEquals("$show:1:4", (TitleFinder.add(magnet('2', "[GM-Team][国漫][东大高武学院][Oriental Martial Academy][2026][01-09][GB]"), item, "$show:1:4") as TitleFinder.Title).videoId); assertEquals(3, at(4).single().fileIdx); assertEquals(8, at(9).single().fileIdx)
        // Files that don't say it: in their order. A single one, or a video's address: the episode it was added to.
        server.has(hash('3'), "Something", "a.mkv", "b.mkv")
        TitleFinder.add(magnet('3', null), item, "$show:1:2"); assertEquals(1, at(2).first().fileIdx)
        assertEquals("$show:1:7", (TitleFinder.add(magnet('4', null), item, "$show:1:7") as TitleFinder.Title).videoId)
        assertEquals("$show:1:8", (TitleFinder.add("https://127.0.0.1:1/video.mp4", item, "$show:1:8") as TitleFinder.Title).videoId); assertEquals("https://127.0.0.1:1/video.mp4", at(8).first().url)
        // Neither.
        for (s in listOf("", "Oriental Martial Academy", "https://www.imdb.com/title/tt1375666/")) assertEquals(s, TitleFinder.Why.NO_COPY, (TitleFinder.add(s, item, "$show:1:1") as TitleFinder.None).why)
    }
}

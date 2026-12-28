package app.kinostash.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.data.AnimeCatalogs
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.ui.Browse
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.LocalPageScroll
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.SettingsPage
import app.kinostash.android.ui.SettingsPageContent
import app.kinostash.desktop.ui.DesktopNav
import app.kinostash.desktop.ui.DetailPage
import app.kinostash.desktop.ui.DiscoverPage
import app.kinostash.desktop.ui.Page
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.InetSocketAddress
import java.time.LocalDate

/** "See all" and Discover, the seasons of a series, and installing an addon: that you're where you were, and get what you picked. */
class BrowseTest {
    @get:Rule val rule = createComposeRule()
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var down = false
    /** Like Cinemeta: "Popular" with genres, and "New", which has nothing without a year. 30 on a page, 3 pages. */
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path; asked += path
            val said = when {
                path.endsWith("/manifest.json") -> """{"id":"t${path.length}","name":"Test","version":"1","resources":["catalog","meta"],"types":["movie","series"],"catalogs":[
                    {"type":"movie","id":"top","name":"Popular","extra":[{"name":"genre","options":["Comedy","Animation"]},{"name":"skip"}]},
                    {"type":"movie","id":"year","name":"New","extra":[{"name":"genre","options":["2026","2025"],"isRequired":true},{"name":"skip"}]}]}"""
                else -> {
                    val skip = Regex("skip=(\\d+)").find(path)?.groupValues?.get(1)?.toInt() ?: 0; val g = Regex("genre=(\\w+)").find(path)?.groupValues?.get(1)
                    val list = if (skip >= 90 || "/year" in path && g == null) emptyList() else (skip until skip + 30).toList()
                    """{"metas":[${list.joinToString { """{"id":"tt${(g ?: "all").hashCode().mod(900) + 100}${"%04d".format(it)}","type":"movie","name":"${g ?: "Any"} $it"}""" }}]}"""
                }
            }
            x.responseHeaders.add("Cache-Control", "no-store"); x.sendResponseHeaders(if (down) 500 else 200, said.toByteArray().size.toLong()); x.responseBody.use { it.write(said.toByteArray()) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    @Before fun setUp() { Core.init(TestPlatform("browse")); app.kinostash.android.downloads.OfflineDownloads.init(); if (!runCatching { Core.server }.isSuccess) Core.server = app.kinostash.android.FakeServer(); runBlocking { Core.addons.addons.value.forEach { Core.addons.remove(it) }; Core.addons.install("$base/manifest.json") } }
    @After fun tearDown() { server.stop(0); AnimeCatalogs.today = { LocalDate.now() } }
    private val addons get() = Core.addons.addons.value

    @Test fun whatThereIsToPick() {
        AnimeCatalogs.today = { LocalDate.of(2026, 12, 28) }
        assertEquals(listOf("movie", "anime"), Browse.kinds(addons))
        val (popular, new) = Browse.sources(addons, "movie")
        assertEquals(listOf("Popular", "New"), listOf(popular.name, new.name))
        assertEquals(listOf(null, "Comedy", "Animation"), popular.options); assertEquals("Comedy", popular.valid("Comedy")); assertNull(popular.valid("2026"))
        // (There's no "all" where the addon needs a year, and a genre isn't one.)
        assertEquals(listOf("2026", "2025"), new.options); assertEquals("2026", new.valid(null)); assertEquals("2026", new.valid("Comedy")); assertEquals("2025", new.valid("2025"))
        // Anime with an addon that doesn't know any: this season's come first.
        val anime = Browse.sources(addons, "anime"); assertEquals(listOf("New", "Popular", "Anime movies · Test"), anime.map { it.name })
        assertEquals("Fall 2026", anime[0].first); assertEquals(listOf("Fall 2026", "Summer 2026", "Spring 2026", "Winter 2026", "Fall 2025"), anime[0].options.take(5))
        assertEquals("Animation", anime[2].valid("Action")); assertTrue(anime[2].options.isEmpty())
        val s = Browse.start(addons, "$base/manifest.json|movie|top#anime"); assertEquals("anime", s.kind); assertEquals(anime[2].key, s.key)
    }

    @Test fun aSeasonOfAnime() {
        AnimeCatalogs.today = { LocalDate.of(2027, 1, 4) } // (hardly anything of the new one has been on yet)
        assertEquals("Fall 2026", AnimeCatalogs.newest); assertEquals("Winter 2027", AnimeCatalogs.seasons.genres.first())
        AnimeCatalogs.today = { LocalDate.of(2027, 1, 20) }; assertEquals("Winter 2027", AnimeCatalogs.newest)
        val q = java.net.URLDecoder.decode(AnimeCatalogs.question(AnimeCatalogs.seasons, 20, "Winter 2027"), "UTF-8")
        for (part in listOf("filter[season]=winter", "filter[seasonYear]=2027", "page[offset]=20")) assertTrue(q, part in q)
    }

    /** On the Anime tab, too: the card with the button stays until it's out of sight. */
    @Test fun theCardStaysOnceItsInstalled() {
        val tab = app.kinostash.android.ui.HomeTabs.ANIME
        assertTrue(app.kinostash.android.ui.AnimePrompt.shows(tab, addons)); assertFalse(app.kinostash.android.ui.AnimePrompt.shows("movie", addons))
        val kitsu = addons.first().let { a -> a.copy(catalogs = a.catalogs + app.kinostash.android.data.CatalogDef("anime", "x", "X", false, false)) }
        assertFalse(app.kinostash.android.ui.AnimePrompt.shows(tab, listOf(kitsu)))
        app.kinostash.android.ui.AnimePrompt.keep.value = true
        try { assertTrue(app.kinostash.android.ui.AnimePrompt.shows(tab, listOf(kitsu))) } finally { app.kinostash.android.ui.AnimePrompt.keep.value = false }
        // And there's something in the banner and to pick from without any anime addon.
        assertEquals("seasons", app.kinostash.android.ui.HomeTabs.featured(addons, tab)!!.second.id); assertEquals("popular", app.kinostash.android.ui.HomeTabs.chipCatalog(addons, tab)!!.second.id)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.exists() = runCatching { assertExists() }.isSuccess
    private fun pager(name: String, option: String?) = Browse.Pager(Browse.sources(addons, "movie").first { it.name == name }, option)
    @Test fun pageByPage() = runBlocking {
        val p = pager("Popular", "Comedy"); repeat(6) { p.more() }
        assertEquals(90, p.items.size); assertTrue(p.end); assertFalse(p.loading)
        // Without a connection that's said, and it goes on where it was.
        val q = pager("Popular", "Animation"); q.more(); down = true; q.more(); assertTrue(q.failed); assertFalse(q.end); assertFalse(q.loading)
        down = false; q.more(); assertEquals(60, q.items.size); assertFalse(q.failed)
    }

    /** After another genre is picked, it goes on loading as you scroll; and coming back from a title, it's all as it was. */
    @Test fun discoverKeepsItsPlace() {
        var away by mutableStateOf(false); val nav = DesktopNav()
        rule.setContent { KinostashTheme { val h = rememberSaveableStateHolder(); if (!away) h.SaveableStateProvider("d") { DiscoverPage(nav, Page(Page.Kind.DISCOVER, "movie", "$base/manifest.json|movie|top#movie", "Comedy")) } } }
        rule.until("comedies") { rule.onNodeWithText("Comedy  ▾").exists() && asked.any { "genre=Comedy" in it } }
        rule.onNodeWithText("Comedy  ▾").performClick(); rule.onNodeWithText("Animation").performClick()
        rule.until("the second page, too") { asked.any { "genre=Animation" in it && "skip=30" in it } }
        rule.onNodeWithText("Popular  ▾").performClick(); rule.onNodeWithText("New").performClick()
        rule.until("this year's") { asked.any { "/year/genre=2026" in it } }
        away = true; rule.waitForIdle(); away = false; rule.waitForIdle()
        rule.onNodeWithText("New  ▾").assertExists(); rule.onNodeWithText("2026  ▾").assertExists()
    }

    private fun show(id: String, seasons: Int) = MetaDetail(id = id, type = "series", name = "A show", description = null, poster = null, background = null, logo = null, releaseInfo = null, runtime = null, genres = emptyList(), imdbRating = null, cast = emptyList(),
        videos = (1..seasons).flatMap { s -> (1..3).map { e -> Video("$id:$s:$e", "Part $s-$e", s, e, "2013-0$s-0${e}T00:00:00.000Z", null) } })

    @Test fun seasonsFirstAndBackToTheSameOne() {
        MetaCache.put(show("tt7000001", 4)); val nav = DesktopNav()
        rule.setContent { KinostashTheme { DetailPage(nav, "series", "tt7000001") } }
        rule.onNodeWithText("Seasons").assertExists(); rule.onNodeWithText("3. Part 3-3", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Season 3").performClick(); rule.until("its episodes") { rule.onNodeWithText("Part 3-2", substring = true).exists() }
        rule.onNodeWithText("Part 3-2", substring = true).performClick(); rule.until("its streams") { rule.onNodeWithContentDescription("Episodes").exists() }
        rule.onNodeWithContentDescription("Episodes").performClick()
        rule.until("season 3 again") { rule.onNodeWithText("Part 3-1", substring = true).exists() }
        rule.onNodeWithContentDescription("All seasons").performClick(); rule.onNodeWithText("Season 4").assertExists(); rule.onNodeWithText("Seasons").assertExists()
    }

    @Test fun onlyOneSeasonOpensByItself() {
        MetaCache.put(show("tt7000002", 1)); rule.setContent { KinostashTheme { DetailPage(DesktopNav(), "series", "tt7000002") } }
        rule.onNodeWithText("Part 1-1", substring = true).assertExists(); rule.onNodeWithContentDescription("All seasons").assertDoesNotExist()
    }

    @Test fun installingDoesntMoveThePage() {
        val scroll = ScrollState(0)
        rule.setContent { KinostashTheme { CompositionLocalProvider(LocalPageScroll provides scroll) { Column(Modifier.requiredHeight(500.dp).verticalScroll(scroll)) { SettingsPageContent(SettingsPage.ADDONS); Spacer(Modifier.height(900.dp)) } } } }
        val button = rule.onNodeWithText("Recommended catalogs"); rule.runOnIdle { runBlocking { scroll.scrollTo(900) } }; rule.waitForIdle()
        fun top() = button.fetchSemanticsNode().positionInRoot.y
        val before = top(); app.kinostash.android.ui.PageScroll.installingBelow = true; runBlocking { Core.addons.install("$base/another/manifest.json") }; rule.waitForIdle()
        assertTrue("the list has grown", scroll.value > 900); assertEquals(before, top(), 1.5f)
    }

    /** The phone, too: a season that was picked is there again after looking at an episode's copies. */
    @Test fun thePhoneKeepsTheSeason() {
        MetaCache.put(show("tt7000003", 3)); var away by mutableStateOf(false)
        rule.setContent { KinostashTheme { val h = rememberSaveableStateHolder(); if (!away) h.SaveableStateProvider("d") { Column(Modifier.requiredHeight(1600.dp)) { app.kinostash.android.ui.DetailScreen("series", "tt7000003", {}, {}) } } } }
        rule.onNodeWithText("Season 2").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); rule.until("its episodes") { rule.onNodeWithText("Part 2-1", substring = true).exists() }
        away = true; rule.waitForIdle(); away = false; rule.waitForIdle()
        rule.onNodeWithText("Part 2-1", substring = true).assertExists()
    }
}

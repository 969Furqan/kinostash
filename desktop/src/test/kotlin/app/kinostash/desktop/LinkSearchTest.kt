package app.kinostash.desktop

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.FakeServer
import app.kinostash.android.data.AddonClient
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.desktop.ui.DesktopNav
import app.kinostash.desktop.ui.DesktopShortcuts
import app.kinostash.desktop.ui.DetailPage
import app.kinostash.desktop.ui.Page
import app.kinostash.desktop.ui.SearchPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Links in the Windows app's search box: Enter opens their title, or searches for the name they have. */
class LinkSearchTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private val a = addons.catalogs("Cine", "movie/films", "series/shows")
    private lateinit var nav: DesktopNav
    /** Titles' own pages show too. */
    private var titles = false

    @Before fun setUp() {
        Core.init(TestPlatform("linksearch"))
        app.kinostash.android.downloads.OfflineDownloads.init()
        Core.searches.clear()
        addons.install()
        AddonClient.health.reset(a.url.removeSuffix("/manifest.json"))
        nav = DesktopNav()
        rule.setContent {
            KinostashTheme { nav.current.let { p -> if (p.kind == Page.Kind.SEARCH) SearchPage(nav, p.query, p.type) else if (p.kind == Page.Kind.DETAIL && titles) DetailPage(nav, p.type, p.id, p.video) } }
        }
    }
    @After fun tearDown() { addons.close() }

    private fun until(what: String, ok: () -> Boolean) = rule.until(what, ok)
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aLinkOpensItsTitle() {
        a.film("tt0116282", "Fargo", "1996", afterMs = 400)
        rule.runOnIdle { nav.search(" https://www.imdb.com/title/tt0116282/ ") }
        until("that it's looked up") { there("Finding the title…") }
        until("its page") { nav.current == Page(Page.Kind.DETAIL, "movie", "tt0116282") }
        // Back goes to where you were, not to the link, and the title is the search to come back to.
        assertEquals(listOf(Page.Kind.HOME, Page.Kind.DETAIL), nav.stack.map { it.kind })
        assertEquals(listOf("Fargo"), Core.searches.items.value)
        // The link of the page you're on: you stay on it.
        rule.runOnIdle { nav.search("https://m.imdb.com/title/tt0116282/") }
        until("its page again") { nav.current == Page(Page.Kind.DETAIL, "movie", "tt0116282") }
        assertEquals(listOf(Page.Kind.HOME, Page.Kind.DETAIL), nav.stack.map { it.kind })
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun aMagnetOpensAtItsEpisodeWithItsCopyFirst() {
        titles = true
        val server = FakeServer().also { Core.server = it }
        a.finds("series/shows", "Severance", Triple("tt7740001", "Severance", "2022-"))
        a.details("series", "tt7740001", "Severance", videos = listOf(FakeAddons.episode("tt7740001", 2, 2), FakeAddons.episode("tt7740001", 2, 3)))
        addons.streams("Quick").has("series", "tt7740001:2:3", "Quick 2160p" to 500); addons.install()
        rule.runOnIdle { nav.search("magnet:?xt=urn:btih:${"c".repeat(40)}&dn=Severance.S02E03.1080p.WEB.h264") }
        until("its page") { nav.current == Page(Page.Kind.DETAIL, "series", "tt7740001", video = "tt7740001:2:3") }
        until("the episode's copies") { there("Your link") && there("Quick 2160p") }
        assertEquals("c".repeat(40), app.kinostash.android.data.StreamPicker.pick(kotlinx.coroutines.runBlocking { Core.addons.streams("series", "tt7740001:2:3") }, Core.settings.quality)?.infoHash)
        assertEquals(emptyList<String>(), server.asked)
        rule.onAllNodesWithText("Your link", substring = true).onFirst().performMouseInput { rightClick() }
        until("its menu") { there("Copy magnet link") }
        rule.onNodeWithText("Forget this link").performClick()
        until("that it's gone") { !there("Your link") && there("Quick 2160p") }
        // Unknown: a page of its own, once somebody has said what's in it.
        server.has("d".repeat(40), "Calculus.Course", "Calculus/Lecture 1 Limits.mp4", "Calculus/Lecture 2 Continuity.mp4"); server.afterMs = 1_000
        rule.runOnIdle { nav.search("d".repeat(40)) }
        until("why it takes a while") { there("Asking others who have this torrent") }
        until("its files") { there("Lecture 1 Limits") && there("Lecture 2 Continuity") }
    }

    @Test fun aLinkWithOnlyANameIsASearch() {
        a.finds("movie/films", "spartan", Triple("tt65", "Spartan", "2004"))
        rule.runOnIdle { nav.search("https://www.justwatch.com/us/movie/spartan", type = "series") }
        until("the results") { nav.current.query == "spartan" && there("2004 · Movie") }
        assertEquals(2, nav.stack.size)
        assertEquals(listOf("spartan"), Core.searches.items.value)
    }

    @Test fun whatWentWrongIsSaid() {
        a.film("tt0116285", "Ronin", "1998"); a.answer("/meta/series/tt0116285.json", "{}")
        a.down = true
        rule.runOnIdle { nav.search("https://www.imdb.com/title/tt0116285/") }
        until("the message") { there("Couldn't look that up") }
        // Gone elsewhere meanwhile: it doesn't take you away from there.
        a.down = false
        AddonClient.health.reset(a.url.removeSuffix("/manifest.json"))
        rule.onNodeWithText("Try again").performClick()
        until("its page") { nav.current == Page(Page.Kind.DETAIL, "movie", "tt0116285") }
        a.film("tt0116286", "Heat", "1995", afterMs = 600)
        rule.runOnIdle { nav.search("https://www.imdb.com/title/tt0116286/") }
        until("that it's looked up") { there("Finding the title…") }
        rule.runOnIdle { nav.go(Page.Kind.LIBRARY) }
        Thread.sleep(1_200); rule.waitForIdle()
        assertEquals(listOf(Page(Page.Kind.LIBRARY)), nav.stack)
    }

    @Test fun ordinaryWordsAreSearchedForAsBefore() {
        a.finds("movie/films", "heat", Triple("tt30", "Heat", "1995"))
        rule.runOnIdle { nav.search("heat", type = "movie") }
        until("the results") { there("Results for “heat”") && there("1995 · Movie") }
        assertTrue(nav.current == Page(Page.Kind.SEARCH, type = "movie", query = "heat"))
        assertEquals(listOf("heat"), Core.searches.items.value)
    }

    @Test fun onlyACopiedLinkIsOpened() {
        a.film("tt0116289", "Brazil", "1985"); a.answer("/meta/series/tt0116289.json", "{}")
        DesktopShortcuts.nav = nav
        // Something else that happens to have a link in it stays where it is.
        for (t in listOf(null, "", "heat", "Have you seen this? https://www.imdb.com/title/tt0116289/", "id,name\ntt0116289,Brazil\n")) assertTrue("$t", !rule.runOnIdle { DesktopShortcuts.openCopied(t) })
        assertEquals(listOf(Page(Page.Kind.HOME)), nav.stack)
        assertTrue(rule.runOnIdle { DesktopShortcuts.openCopied("https://www.imdb.com/title/tt0116289/\n") })
        until("its page") { nav.current == Page(Page.Kind.DETAIL, "movie", "tt0116289") }
    }

    @Test fun aLinkChangedByALetterIsStillAskedFor() {
        // Enter means it's all there, however little it differs from the one before.
        a.finds("movie/films", "heat 2", Triple("tt66", "Heat 2", "2027"))
        rule.runOnIdle { nav.search("https://www.justwatch.com/us/movie/heat") }
        until("the results") { nav.current.query == "heat" }
        rule.runOnIdle { nav.search("https://www.justwatch.com/us/movie/heat-1") }
        until("the results") { nav.current.query == "heat 1" }
        rule.runOnIdle { nav.search("https://www.justwatch.com/us/movie/heat-2") }
        until("the results") { nav.current.query == "heat 2" && there("2027 · Movie") }
    }
}

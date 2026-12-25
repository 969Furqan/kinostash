package app.kinostash.android

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.kinostash.android.data.Connectivity
import app.kinostash.android.ui.HomeTabs
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.Root
import app.kinostash.android.ui.StreamsScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The phone's search and stream list, against addons that answer in their own time, or not at all. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SearchScreenTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule(order = 0) val screen = EmptyScreen()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val addons = FakeAddons()

    /** The internet is there, or not: for the app's own checks too (Robolectric's network never counts as working). */
    @Suppress("UNCHECKED_CAST")
    private fun online(on: Boolean) {
        val cm = rule.activity.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        if (on) shadowOf(caps).run { addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        assertEquals(on, Core.device.isOnline())
        (Connectivity::class.java.getDeclaredField("_online").apply { isAccessible = true }.get(Connectivity) as MutableStateFlow<Boolean>).value = on
    }

    @Before fun setUp() {
        HomeTabs.current = ""
        Core.searches.clear()
        online(true)
    }

    @After fun tearDown() { addons.close() }

    private fun install() = addons.install()
    private fun film(id: String, name: String, year: String) = Triple(id, name, year)

    private fun until(what: String, ms: Long = 15_000, ok: () -> Boolean) {
        try { rule.waitUntil(ms) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun first(text: String): SemanticsNodeInteraction = rule.onAllNodesWithText(text, substring = true).onFirst()
    /** The search page's own list (it scrolls down; the rows in it scroll sideways). */
    private fun list() = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
    private fun type(text: String) = rule.onNode(hasSetTextAction()).performTextReplacement(text)
    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun showApp() = rule.setContent { KinostashTheme { Root() } }

    @Test fun aLateBestMatchComesIntoView() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows", "movie/more")
        a.finds("movie/films", "lost", film("tt1", "The Lost City", "2022"), film("tt2", "The Lost River", "2014"))
        a.finds("series/shows", "lost", film("tt3", "Lost", "2004"), afterMs = 900)
        a.finds("movie/more", "lost", film("tt4", "Lost Highway", "1997"), afterMs = 4_000)
        install()
        showApp()
        type("lost")
        until("the films") { there("The Lost City") }
        until("the series") { there("Top result") }
        first("Top result").assertIsDisplayed()
        first("2004 · Series").assertIsDisplayed()
    }

    @Test fun ofAFilmAndASeriesTheMoreWatchedGoesFirst() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows")
        a.finds("movie/films", "fargo", film("tt11", "Fargo", "1996"))
        a.finds("series/shows", "fargo", film("tt12", "Fargo", "2014"), afterMs = 100)
        a.details("movie", "tt11", "Fargo", 15)
        a.details("series", "tt12", "Fargo", 175, afterMs = 400)
        a.finds("movie/films", "joker", film("tt13", "Joker", "2019"))
        a.finds("series/shows", "joker", film("tt14", "Joker", "2021"))
        a.details("movie", "tt13", "Joker", 52)
        a.details("series", "tt14", "Joker", 0)
        install()
        showApp()
        type("fargo")
        // Never the film first and then the series: the card waits until it's known.
        until("the top result") { check(!there("1996 · Movie")); there("2014 · Series") }
        first("2014 · Series").assertIsDisplayed()
        type("joker")
        until("the top result") { there("2019 · Movie") }
        first("2019 · Movie").assertIsDisplayed()
    }

    @Test fun comingBackFromATitleFindsYourPlace() {
        val names = (1..9).map { "movie/list$it" }.toTypedArray()
        val a = addons.catalogs("Cine", *names)
        for (i in 1..9) a.finds("movie/list$i", "star", film("tt10$i", "Film number $i", "200$i"))
        a.details("movie", "tt109", "Film number 9", 1)
        install()
        showApp()
        type("star")
        until("all the results") { there("Film number 1") && Core.addons.cachedSearch("star") != null }
        list().performScrollToNode(hasText("Film number 9"))
        first("Film number 9").performClick()
        until("the title's page") { there("Add to library") }
        back()
        until("the results again") { there("Film number 9") }
        first("Film number 9").assertIsDisplayed()
        // Opening it kept the search, though it was opened at once.
        assertEquals(listOf("star"), Core.searches.items.value)
        // Another search starts at the top again.
        a.finds("movie/list1", "starry", film("tt120", "Starry Night", "1999"))
        type("starry")
        until("the new results") { there("Starry Night") }
        first("Starry Night").assertIsDisplayed()
    }

    @Test fun yourPlaceIsKeptWhileAnAddonIsStillToAnswer() {
        val names = (1..9).map { "movie/late$it" }.toTypedArray()
        val a = addons.catalogs("Cine", *names)
        for (i in 1..9) a.finds("movie/late$i", "moon", film("tt21$i", "Moon number $i", "200$i"))
        a.details("movie", "tt217", "Moon number 7", 1)
        addons.catalogs("Sleepy", "movie/zzz").finds("movie/zzz", "moon", film("tt220", "Moon at last", "1990"), afterMs = 60_000)
        install()
        showApp()
        type("moon")
        until("the results") { there("late1 · Movies") }
        until("the last of them") { runCatching { list().performScrollToNode(hasText("late9 · Movies", substring = true)) }.isSuccess }
        list().performScrollToNode(hasText("late6 · Movies", substring = true)) // (not at the very end: the bar at the bottom isn't there at first)
        until("the one after it") { there("late7 · Movies") } // (on a slow computer it's drawn a moment later)
        fun at() = first("late7 · Movies").fetchSemanticsNode().positionInRoot.y
        val before = at()
        first("Moon number 7").performClick()
        until("the title's page") { there("Add to library") }
        rule.onNodeWithText("Add to library").performClick()
        until("it's in the library") { Core.library.items.value.any { it.id == "tt217" } }
        back()
        // Its name is a search to go back to now, and there's an "In your library" on top: the results are where they were.
        until("the results again") { there("late7 · Movies") }
        assertEquals(before, at(), 1f)
        assertEquals("the slow addon answered: this proves nothing", null, Core.addons.cachedSearch("moon"))
        list().performScrollToNode(hasText("In your library"))
        assertTrue(Core.searches.items.value.contains("Moon number 7"))
    }

    @Test fun backClearsTheSearchBeforeLeaving() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", film("tt30", "Heat", "1995"))
        install()
        showApp()
        type("heat")
        until("the results") { there("1995 · Movie") }
        back()
        rule.waitForIdle()
        assertTrue("left the app", !rule.activity.isFinishing)
        rule.onNode(hasSetTextAction()).assertExists()
        until("Home") { !there("1995 · Movie") }
    }

    @Test fun aSearchFromTheLibrarysHistoryRunsOnHome() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", film("tt30", "Heat", "1995"))
        a.finds("movie/films", "ronin", film("tt31", "Ronin", "1998"))
        install()
        Core.searches.add("heat")
        showApp()
        until("Home") { there("heat") }
        type("ronin")
        until("the results") { there("1998 · Movie") }
        rule.onAllNodesWithText("Library").onLast().performClick()
        until("the library") { there("History") }
        first("History").performClick()
        until("the searches") { there("heat") }
        first("heat").performClick()
        until("the search from before") { there("1995 · Movie") }
        assertTrue(!there("1998 · Movie"))
    }

    @Test fun aPastedLinkBringsUpItsTitle() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows")
        a.film("tt0116282", "Fargo", "1996", afterMs = 300)
        a.finds("movie/films", "heat", film("tt30", "Heat", "1995"))
        install()
        showApp()
        type("https://www.imdb.com/title/tt0116282/?ref_=ext_shr_lnk")
        until("its place") { there("Top result") }
        assertTrue("it's no search", !there("Nothing found") && !there("No results"))
        until("the title") { there("1996 · Movie") }
        first("Open").performClick()
        until("its page") { there("Add to library") }
        // The search to come back to is the title's name.
        assertEquals(listOf("Fargo"), Core.searches.items.value)
        back()
        until("the title again") { there("1996 · Movie") }
        // Words are searched for as always.
        type("heat")
        until("the results") { there("1995 · Movie") && !there("1996 · Movie") }
        assertTrue("the link was searched for", a.asked.none { "imdb.com" in it })
    }

    @Test fun aLinkThatOnlyHasANameIsSearchedFor() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "spartan", film("tt65", "Spartan", "2004"))
        install()
        showApp()
        type("https://www.justwatch.com/us/movie/spartan")
        until("the results") { there("2004 · Movie") }
        rule.onNode(hasSetTextAction() and hasText("spartan")).assertExists()
    }

    @Test fun aLinkThatLeadsNowhereSaysWhy() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows")
        a.answer("/meta/movie/tt0116283.json", "{}"); a.answer("/meta/series/tt0116283.json", "{}")
        install()
        showApp()
        type("tt0116283")
        until("the message") { there("That title isn't known here") }
        // Nobody answers: it can be asked again.
        a.film("tt0116284", "Ronin", "1998")
        a.answer("/meta/series/tt0116284.json", "{}")
        a.down = true
        type("https://m.imdb.com/title/tt0116284/")
        until("the message") { there("Couldn't look that up") }
        a.down = false
        app.kinostash.android.data.AddonClient.health.reset(a.url.removeSuffix("/manifest.json"))
        rule.onNodeWithText("Try again").performClick()
        until("the title") { there("1998 · Movie") }
        type("https://example.org/some/manifest.json")
        until("the addon") { there("That's an addon") && there("Add it") }
    }

    @Test fun anAddonThatDoesntAnswerIsNamedAndAskedAgain() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", film("tt30", "Heat", "1995"))
        install()
        a.down = true
        showApp()
        type("heat")
        until("the message") { there("Couldn't reach Cine") }
        rule.onAllNodesWithText("Check the spelling", substring = true).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        a.down = false
        rule.onNodeWithText("Try again").performClick()
        until("the results") { there("1995 · Movie") }
        // With another addon's titles there, it's a line under them.
        val b = addons.catalogs("Other", "movie/more")
        b.finds("movie/more", "ronin", film("tt31", "Ronin", "1998"))
        a.down = true
        install()
        type("ronin")
        until("the results") { there("1998 · Movie") }
        until("the note") { there("Cine didn't answer, so some titles may be missing.") }
        // No internet: it says so, and searches by itself once it's back.
        b.down = true
        online(false)
        type("heat")
        until("offline") { there("Search needs the internet") }
        a.down = false; b.down = false
        online(true)
        until("the results by themselves") { there("1995 · Movie") }
    }

    @Test fun aNewAddonsTitlesShowInTheSearchDoneJustBefore() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", film("tt30", "Heat", "1995"))
        install()
        showApp()
        type("heat")
        until("the results") { there("1995 · Movie") }
        addons.catalogs("Other", "movie/more").finds("movie/more", "heat", film("tt32", "Heat Wave", "2009"))
        runBlocking { Core.addons.install(addons["Other"].url) }
        until("the new addon's") { there("Heat Wave") }
    }

    @Test fun askingAgainKeepsTheCopiesAlreadyThere() {
        val quick = addons.streams("Quick"); val slow = addons.streams("Slow")
        quick.has("movie", "tt41", "Quick 480p A" to 9, "Quick 480p B" to 3)
        slow.down = true
        install()
        var copies: app.kinostash.android.ui.Copies? = null
        rule.setContent { copies = app.kinostash.android.ui.rememberCopies("movie", "tt41") }
        fun names() = copies!!.list.map { it.name }
        until("the first copies, and who didn't answer") { !copies!!.loading && copies!!.failed == listOf("Slow") }
        assertEquals(listOf("Quick 480p A", "Quick 480p B"), names())
        // Again: the slow one is up now, and the quick one answers late.
        slow.down = false
        slow.has("movie", "tt41", "Slow 1080p" to 500)
        quick.has("movie", "tt41", "Quick 480p A" to 9, "Quick 480p B" to 3, afterMs = 500)
        rule.runOnIdle { copies!!.again() }
        val seen = HashSet<Int>()
        until("all of them") { seen += names().size; !copies!!.loading && names().size == 3 }
        assertEquals("the list never got shorter", setOf(2, 3), seen)
        assertEquals("Slow 1080p", names().first())
        // Nobody answers any more: what's there stays, with a note.
        quick.down = true; slow.down = true
        rule.runOnIdle { copies!!.again() }
        until("who didn't answer") { !copies!!.loading && copies!!.failed.size == 2 }
        assertEquals(3, names().size)
    }

    @Test fun betterCopiesComeInAtTheTopOfTheList() {
        addons.streams("Quick").has("movie", "tt40", *Array(12) { "Quick 480p $it" to 3 })
        addons.streams("Slow").has("movie", "tt40", "Slow 1080p A" to 500, "Slow 1080p B" to 400, afterMs = 900)
        install()
        rule.setContent { KinostashTheme { StreamsScreen("movie", "tt40", "tt40", {}, {}) } }
        until("the quick addon's") { there("Quick 480p") }
        until("the slow addon's") { there("★ Best pick") && there("Slow 1080p") }
        first("Slow 1080p").assertIsDisplayed()
        first("★ Best pick").assertIsDisplayed()
    }

    @Test fun aLinkTypedByHandIsLeftAloneUntilItsAllThere() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "the spartan", film("tt67", "The Spartan", "2004"))
        a.finds("movie/films", "ronin", film("tt68", "Ronin", "1998"))
        install()
        showApp()
        val box = rule.onNode(hasSetTextAction())
        val half = "justwatch.com/us/movie/the"
        for (c in half) box.performTextInput("$c")
        until("what it may be for") { there("“the”") }
        rule.onNode(hasSetTextAction() and hasText(half)).assertExists()
        for (c in "-spartan") box.performTextInput("$c")
        until("its name") { there("“the spartan”") }
        rule.onNode(hasSetTextAction() and hasText("$half-spartan")).assertExists()
        rule.onNodeWithText("Search for it").performClick()
        until("the results") { there("2004 · Movie") }
        rule.onNode(hasSetTextAction() and hasText("the spartan")).assertExists()
        // The keyboard's Search key does the same, even before it has been looked up.
        type("")
        for (c in "justwatch.com/us/movie/ronin") box.performTextInput("$c")
        box.performImeAction()
        until("the results") { there("1998 · Movie") }
        rule.onNode(hasSetTextAction() and hasText("ronin")).assertExists()
    }
}

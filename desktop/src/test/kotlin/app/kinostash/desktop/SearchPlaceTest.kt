package app.kinostash.desktop

import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.desktop.ui.DesktopNav
import app.kinostash.desktop.ui.Page
import app.kinostash.desktop.ui.SearchPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Back from a title, the Windows app's search is as you left it. */
class SearchPlaceTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private lateinit var nav: DesktopNav

    @Before fun setUp() {
        Core.init(TestPlatform("searchplace"))
        app.kinostash.android.downloads.OfflineDownloads.init()
        nav = DesktopNav()
    }
    @After fun tearDown() { addons.close() }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(15_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun comingBackFromATitleFindsYourPlace() {
        val a = addons.catalogs("Cine", *(1..9).map { "movie/row$it" }.toTypedArray(), "series/shows")
        for (i in 1..9) a.finds("movie/row$i", "tide", Triple("tt23$i", "Tide number $i", "200$i"))
        a.finds("series/shows", "tide", Triple("tt240", "Tidelands", "2018"))
        // One addon takes its time, so the search is still going on when you come back.
        addons.catalogs("Sleepy", "movie/zzz").finds("movie/zzz", "tide", Triple("tt241", "Tide at last", "1990"), afterMs = 60_000)
        addons.install()
        rule.setContent {
            KinostashTheme {
                val pages = rememberSaveableStateHolder()
                nav.current.let { p -> pages.SaveableStateProvider(p.toString()) { if (p.kind == Page.Kind.SEARCH) SearchPage(nav, p.query, p.type) } }
            }
        }
        rule.runOnIdle { nav.search("tide") }
        until("the results") { there("row1 · Movies") }
        rule.onNodeWithText("Movies").performClick()
        val list = { rule.onAllNodes(hasScrollToIndexAction()).onFirst() }
        until("the last of them") { runCatching { list().performScrollToNode(hasText("row9 · Movies", substring = true)) }.isSuccess }
        fun at() = rule.onNodeWithText("row8 · Movies", substring = true).fetchSemanticsNode().positionInRoot.y
        val before = at()
        rule.runOnIdle { nav.openTitle("movie", "tt238") }
        until("the title's page") { !there("row8") }
        Core.library.add(LibraryItem("tt238", "movie", "Tide number 8", null, 1L))
        rule.runOnIdle { nav.back() }
        until("the results again") { there("row8 · Movies") }
        assertEquals(before, at(), 1f)
        assertNull("the slow addon answered: this proves nothing", Core.addons.cachedSearch("tide", "movie"))
        // Still only movies, and the title is in the row of your own.
        list().performScrollToNode(hasText("In your library"))
        rule.onNodeWithText("In your library").assertIsDisplayed()
        assertEquals(false, runCatching { list().performScrollToNode(hasText("shows · Series", substring = true)) }.isSuccess)
    }
}

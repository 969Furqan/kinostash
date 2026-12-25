package app.kinostash.android.tv

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.shown
import app.kinostash.android.data.Connectivity
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.Settled
import kotlinx.coroutines.flow.MutableStateFlow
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

/** The TV's search and "Other copies" with only the remote, against addons that answer in their own time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(ExperimentalTestApi::class)
class TvSearchTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val addons = FakeAddons()
    private val played = ArrayList<PlayRequest>()
    private val nav = TvNav()

    /** The internet is there: for the app's own checks too (Robolectric's network never counts as working). */
    @Suppress("UNCHECKED_CAST")
    private fun online(on: Boolean = true) {
        val cm = rule.activity.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        if (on) shadowOf(caps).run { addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET); addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        (Connectivity::class.java.getDeclaredField("_online").apply { isAccessible = true }.get(Connectivity) as MutableStateFlow<Boolean>).value = on
    }

    @Before fun setUp() {
        online()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Core.searches.clear()
        Core.player = object : PlayerLauncher {
            override fun play(req: PlayRequest) { played += req }
            override fun playDownload(d: DownloadItem) {}
        }
    }

    @After fun tearDown() { addons.close() }

    private fun until(what: String, ms: Long = 15_000, ok: () -> Boolean) {
        try { rule.waitUntil(ms) { runCatching(ok).getOrDefault(false) } } catch (e: Throwable) {
            throw AssertionError("Never: $what. It said last: ${org.robolectric.shadows.ShadowToast.getTextOfLatestToast()}; being prepared: ${app.kinostash.android.ui.TitleActions.preparing.value}; on the screen: ${rule.shown()}", e)
        }
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    /** The card, row or button with this text (or a poster of this name) has focus. */
    private fun focused(text: String) = rule.onAllNodes(isFocused() and (hasText(text, substring = true) or hasContentDescription(text, substring = true))).fetchSemanticsNodes().isNotEmpty()
    private fun first(text: String) = rule.onAllNodesWithText(text, substring = true).onFirst()
    private fun press(key: Key) { rule.onRoot().performKeyInput { pressKey(key) }; rule.waitForIdle() }
    private fun film(id: String, name: String, year: String) = Triple(id, name, year)

    @Test fun copiesThatComeInLateCanBePicked() {
        addons.catalogs("Cine", "movie/films").details("movie", "tt50", "Heat")
        addons.streams("Quick").has("movie", "tt50", "Quick 480p" to 3, afterMs = 700)
        addons.streams("Slow").has("movie", "tt50", "Slow 1080p" to 500, afterMs = 1_500)
        addons.install()
        rule.setContent { KinostashTheme { TvDetail(TitleRef("movie", "tt50"), nav) } }
        until("the page") { there("Other copies") }
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.DirectionCenter)
        until("the panel") { there("Copies") }
        until("the first copy") { there("480p") }
        until("the better copy") { there("1080p") }
        until("everything") { !there("still coming in") }
        // The best is on top and has focus, though it came in last: OK plays it.
        first("1080p").assertIsDisplayed()
        press(Key.DirectionCenter)
        until("playing") { played.isNotEmpty() }
        assertEquals("Slow 1080p", played.single().stream!!.name)
    }

    @Test fun aCopyYouMovedToKeepsFocus() {
        addons.catalogs("Cine", "movie/films").details("movie", "tt51", "Heat")
        addons.streams("Quick").has("movie", "tt51", "Quick 480p A" to 9, "Quick 480p B" to 3)
        addons.streams("Slow").has("movie", "tt51", "Slow 1080p" to 500, afterMs = 1_500)
        addons.install()
        rule.setContent { KinostashTheme { TvDetail(TitleRef("movie", "tt51"), nav) } }
        until("the page") { there("Other copies") }
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.DirectionCenter)
        until("the first copies") { focused("Quick 480p A") }
        press(Key.DirectionDown)
        assertTrue(focused("Quick 480p B"))
        until("the better copy") { !there("still coming in") && there("1080p") }
        press(Key.DirectionCenter)
        until("playing") { played.isNotEmpty() }
        assertEquals("Quick 480p B", played.single().stream!!.name)
    }

    @Test fun searchKeepsWhatsThereWhileTypingAndPutsTheBestMatchFirst() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows")
        a.finds("movie/films", "farg", film("tt60", "Fargo", "1996"))
        a.finds("series/shows", "farg", film("tt61", "Fargo", "2014"))
        a.finds("movie/films", "fargo", film("tt60", "Fargo", "1996"), afterMs = 700)
        a.finds("series/shows", "fargo", film("tt61", "Fargo", "2014"), afterMs = 700)
        a.details("movie", "tt60", "Fargo", 15)
        a.details("series", "tt61", "Fargo", 175)
        addons.install()
        rule.setContent { KinostashTheme { TvSearch(nav) } }
        val box = rule.onNode(hasSetTextAction())
        box.requestFocus()
        box.performTextReplacement("farg")
        until("the results") { there("Movies · Cine") }
        box.performTextReplacement("fargo")
        repeat(30) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle(); assertTrue("went blank", there("1996") || there("2014")); Thread.sleep(15) }
        until("the best match") { there("Top result") && there("2014 · Series") }
        // Search on the TV's keyboard goes to it, and OK opens it.
        box.performImeAction()
        until("focus on the best match") { focused("Fargo") }
        press(Key.DirectionCenter)
        assertEquals(listOf("series" to "tt61"), nav.stack.map { it.type to it.id })
        assertEquals(listOf("Fargo"), Core.searches.items.value)
    }

    @Test fun searchSaysWhoDidntAnswer() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", film("tt62", "Heat", "1995"))
        addons.install()
        a.down = true
        rule.setContent { KinostashTheme { TvSearch(nav) } }
        rule.onNode(hasSetTextAction()).run { requestFocus(); performTextReplacement("heat") }
        until("the message") { there("Couldn't reach Cine") }
        a.down = false
        press(Key.DirectionDown)
        first("Try again").assertIsFocused()
        press(Key.DirectionCenter)
        until("the results, with focus on the first") { focused("Heat") }
    }

    @Test fun aLinkBringsUpItsTitle() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows")
        a.film("tt0116282", "Fargo", "1996", afterMs = 300)
        a.finds("movie/films", "spartan", film("tt66", "Spartan", "2004"))
        addons.install()
        rule.setContent { KinostashTheme { TvSearch(nav) } }
        val box = rule.onNode(hasSetTextAction())
        box.requestFocus()
        box.performTextReplacement("https://www.imdb.com/title/tt0116282/")
        box.performImeAction()
        until("focus on the title") { focused("Fargo") }
        assertTrue(!there("Nothing found"))
        rule.onAllNodesWithText("1996 · Movie").onFirst().assertIsDisplayed()
        press(Key.DirectionCenter)
        assertEquals(listOf("movie" to "tt0116282"), nav.stack.map { it.type to it.id })
        assertEquals(listOf("Fargo"), Core.searches.items.value)
        // One that only has a name is a search for it.
        box.requestFocus()
        box.performTextReplacement("https://www.justwatch.com/us/movie/spartan")
        box.performImeAction()
        until("focus on the result") { focused("Spartan") }
        // One that can't be looked up can be tried again.
        a.down = true
        box.requestFocus()
        box.performTextReplacement("https://www.imdb.com/title/tt0116285/")
        until("the message") { there("Couldn't look that up") }
        a.down = false
        app.kinostash.android.data.AddonClient.health.reset(a.url.removeSuffix("/manifest.json"))
        a.film("tt0116285", "Ronin", "1998"); a.answer("/meta/series/tt0116285.json", "{}")
        press(Key.DirectionDown)
        first("Try again").assertIsFocused()
        press(Key.DirectionCenter)
        until("focus on the title") { focused("Ronin") }
    }

    @Test fun aMagnetIsPlayedOnItsEpisodesPage() {
        val a = addons.catalogs("Cine", "movie/films", "series/shows")
        a.finds("series/shows", "Severance", film("tt7730001", "Severance", "2022-"))
        a.details("series", "tt7730001", "Severance", videos = listOf(FakeAddons.episode("tt7730001", 1, 1), FakeAddons.episode("tt7730001", 2, 3)))
        addons.streams("Quick").has("series", "tt7730001:2:3", "Quick 2160p" to 500)
        addons.install()
        val before = Core.server
        Core.server = app.kinostash.android.FakeServer()
        try {
            rule.setContent { KinostashTheme { nav.stack.lastOrNull()?.let { TvDetail(it, nav) } ?: TvSearch(nav) } }
            rule.onNode(hasSetTextAction()).run { requestFocus(); performTextReplacement("magnet:?xt=urn:btih:${"b".repeat(40)}&dn=Severance.S02E03.1080p.WEB.h264"); performImeAction() }
            until("focus on the title") { focused("Severance") }
            press(Key.DirectionCenter)
            until("its page, at that episode") { focused("S2 E3") }
            press(Key.DirectionCenter)
            until("playing") { played.isNotEmpty() }
            assertEquals("b".repeat(40) to "tt7730001:2:3", played.single().stream!!.infoHash to played.single().videoId)
        } finally { Core.server = before }
    }

    @Test fun aRecentSearchGoesStraightToItsResults() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", film("tt63", "Heat", "1995"), afterMs = 600)
        addons.install()
        Core.searches.add("heat")
        rule.setContent { KinostashTheme { TvSearch(nav) } }
        rule.onNode(hasSetTextAction()).requestFocus()
        press(Key.DirectionDown)
        assertTrue(focused("heat"))
        press(Key.DirectionCenter)
        until("focus on the result") { focused("Heat") }
        // Up is the search box again, and what comes in later doesn't take focus from it.
        press(Key.DirectionUp)
        rule.onNode(hasSetTextAction()).assertIsFocused()
    }

    /** The whole TV app, on its Search page. */
    private fun app() {
        nav.tab = TvTab.SEARCH
        nav.startFocusDone = true
        rule.setContent { KinostashTheme { TvRoot({}, nav) } }
        rule.waitForIdle()
    }
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }

    @Test fun aTitleThatsSlowToLoadOpensOnce() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "ronin", film("tt64", "Ronin", "1998"))
        a.details("movie", "tt64", "Ronin", afterMs = 1_500)
        addons.streams("Quick").has("movie", "tt64", "Quick 720p" to 30)
        addons.install()
        app()
        rule.onNode(hasSetTextAction()).run { requestFocus(); performTextReplacement("ronin") }
        until("the result") { there("1998 · Movie") }
        rule.onNode(hasSetTextAction()).performImeAction()
        until("focus on it") { focused("Ronin") }
        repeat(3) { press(Key.DirectionCenter) } // nothing seems to happen: OK again
        assertEquals(1, nav.stack.size)
        until("Play") { focused("Play") }
        assertTrue(played.isEmpty())
        // The copies panel goes back to the button it was opened from, the page to the poster.
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.DirectionCenter)
        until("the panel") { focused("720p") }
        back()
        until("focus on the button") { focused("Other copies") }
        back()
        until("focus on the poster") { focused("Ronin") }
        assertEquals(0, nav.stack.size)
    }

    @Test fun aTitleThatDidntLoadCanBeTriedAgain() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "spartan", film("tt65", "Spartan", "2004"))
        a.details("movie", "tt65", "Spartan")
        addons.install()
        app()
        rule.onNode(hasSetTextAction()).run { requestFocus(); performTextReplacement("spartan"); performImeAction() }
        until("focus on the result") { focused("Spartan") }
        a.down = true
        press(Key.DirectionCenter)
        until("the message") { there("Couldn't load Spartan") }
        a.down = false
        until("the button") { focused("Try again") }
        press(Key.DirectionCenter)
        until("the page") { focused("Play") }
    }

    @Test fun changingASettingKeepsYourPlace() {
        addons.catalogs("Cine", "movie/films")
        addons.install()
        val resume = Core.settings.autoResume
        rule.setContent { KinostashTheme { TvSettings() } }
        press(Key.DirectionDown)
        for (i in 0 until 20) { if (focused("Resume where you stopped")) break; press(Key.DirectionDown) }
        assertTrue(focused("Resume where you stopped"))
        press(Key.DirectionCenter)
        assertEquals(!resume, Core.settings.autoResume)
        assertTrue(focused(if (resume) "Off" else "On") && focused("Resume where you stopped"))
        press(Key.DirectionCenter)
        assertEquals(resume, Core.settings.autoResume)
        // A panel: choosing in it, or Back, goes back to its row.
        for (i in 0 until 5) { if (focused("Preferred quality")) break; press(Key.DirectionUp) }
        assertTrue(focused("Preferred quality"))
        val quality = Core.settings.quality
        press(Key.DirectionCenter)
        until("the panel") { focused(app.kinostash.android.data.QualityPref.entries.first().label) }
        press(Key.DirectionDown); press(Key.DirectionCenter)
        until("the row again") { focused("Preferred quality") }
        assertEquals(app.kinostash.android.data.QualityPref.entries[1], Core.settings.quality)
        assertTrue(focused(app.kinostash.android.data.QualityPref.entries[1].label))
        Core.settings.quality = quality
        // One panel opened from another goes back to the row the first was opened from.
        for (i in 0 until 20) { if (focused("Your addons")) break; press(Key.DirectionDown) }
        press(Key.DirectionCenter)
        until("the addons") { focused("Add an addon") }
        press(Key.DirectionCenter)
        until("the other panel") { there("Addon link") }
        rule.waitForIdle()
        back()
        until("the row again") { focused("Your addons") }
    }

    @Test fun aLinkTypedWithTheRemoteIsLeftAloneUntilItsAllThere() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "the spartan", film("tt67", "The Spartan", "2004"))
        a.finds("movie/films", "ronin", film("tt68", "Ronin", "1998"))
        addons.install()
        rule.setContent { KinostashTheme { TvSearch(nav) } }
        val box = rule.onNode(hasSetTextAction())
        box.requestFocus()
        val half = "justwatch.com/us/movie/the"
        for (c in half) box.performTextInput("$c")
        until("what it may be for") { there("“the”") }
        rule.onNode(hasSetTextAction() and hasText(half)).assertExists()
        for (c in "-spartan") box.performTextInput("$c")
        until("its name") { there("“the spartan”") }
        press(Key.DirectionDown)
        first("Search for it").assertIsFocused()
        press(Key.DirectionCenter)
        until("focus on the result") { focused("The Spartan") }
        // The keyboard's Search key does the same.
        box.requestFocus()
        box.performTextReplacement("")
        for (c in "justwatch.com/us/movie/ronin") box.performTextInput("$c")
        box.performImeAction()
        until("focus on the result") { focused("Ronin") }
    }

    @Test fun homeWithoutAddonsSaysWhatToDo() {
        val a = addons.catalogs("Cine", "movie/films")
        addons.firstLaunch(a)
        a.down = true
        kotlinx.coroutines.runBlocking { Core.addons.installFirst() }
        online(false)
        rule.setContent { KinostashTheme { TvRoot(onExit = {}, nav) } }
        until("that it's offline") { there("You're offline") }
        online()
        until("why there's nothing") { there("Couldn't get the first addons") }
        // With the remote alone: the button is where you are already.
        until("focus on the button") { focused("Try again") }
        a.down = false
        app.kinostash.android.data.AddonClient.health.reset(a.url.removeSuffix("/manifest.json"))
        press(Key.DirectionCenter)
        until("the addon") { Core.addons.addons.value.map { it.name } == listOf("Cine") && !there("Couldn't get the first addons") }
    }
}

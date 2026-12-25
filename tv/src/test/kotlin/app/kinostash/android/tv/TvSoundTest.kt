package app.kinostash.android.tv

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.Settled
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.ui.KinostashTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On the TV: which language films are in (the setting, and the list of copies), and how much they may take on a phone's hotspot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(ExperimentalTestApi::class)
class TvSoundTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val addons = FakeAddons()

    @Before fun setUp() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        app.kinostash.android.data.Connectivity.ask = { true }
    }
    @After fun tearDown() { Core.settings.soundLanguage = ""; addons.close() }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(15_000) { runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    }
    private fun press(key: Key) { rule.onRoot().performKeyInput { pressKey(key) }; rule.waitForIdle() }
    private fun focused(text: String) = rule.onAllNodes(isFocused() and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun top(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().minOf { it.positionInRoot.y }

    @Test fun otherLanguagesComeLast() {
        addons.streams("Quick").has("movie", "tt88", "Film 2001 Castellano 4K" to 500, "Film 2001 1080p" to 60)
        addons.install()
        val film = MetaDetail("tt88", "movie", "Film", null, null, null, null, null, null, emptyList(), null, emptyList(), countries = listOf("United States"))
        rule.setContent { KinostashTheme { SourcesPanel(film, null) {} } }
        until("the one in English first") { focused("1080p") }
        assertTrue(top("1080p") < top("In other languages") && top("In other languages") < top("Spanish"))
        press(Key.DirectionDown)
        assertTrue("and the other one is a press away", focused("4K"))
    }

    /** Nothing to play: why, a look on YouTube, and where else it is. The remote gets to all of it. */
    @Test fun nothingButElsewhere() {
        addons.addon("Hub", """{"resources":["stream"],"catalogs":[]}""").answer("/stream/movie/tt89.json", """{"streams":[{"name":"Netflix","title":"Subscription","externalUrl":"https://www.netflix.com/title/89","androidTvUrl":"intent://www.netflix.com/watch/89#Intent;package=com.netflix.ninja;scheme=https;end"}]}""")
        addons.install()
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>(); val apps = org.robolectric.Shadows.shadowOf(app)
        org.robolectric.Shadows.shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        val film = MetaDetail("tt89", "movie", "Film", null, null, null, null, "2001", null, emptyList(), null, emptyList(), countries = listOf("United States"))
        rule.setContent { KinostashTheme { SourcesPanel(film, null) {} } }
        until("what can be done") { focused("Try again") && rule.onAllNodesWithText("Netflix").fetchSemanticsNodes().isNotEmpty() }
        press(Key.DirectionDown); assertTrue(focused("Look on YouTube")); press(Key.DirectionCenter); var i: android.content.Intent? = null
        until("YouTube") { org.robolectric.shadows.ShadowLooper.idleMainLooper(); i = apps.nextStartedActivity ?: i; i?.dataString == "https://www.youtube.com/results?search_query=Film+2001" }
        press(Key.DirectionDown); assertTrue(focused("Netflix")); press(Key.DirectionCenter)
        until("its app") { org.robolectric.shadows.ShadowLooper.idleMainLooper(); i = apps.nextStartedActivity ?: i; i?.`package` == "com.netflix.ninja" }
        assertEquals("https://www.netflix.com/watch/89", i!!.dataString); assertTrue(i!!.categories.contains(android.content.Intent.CATEGORY_BROWSABLE))
    }

    @Test fun howMuchAHotspotMayTake() {
        Core.settings.mobileData = null
        rule.setContent { KinostashTheme { TvSettings() } }
        until("the settings") { rule.onAllNodesWithText("Preferred quality").fetchSemanticsNodes().isNotEmpty() || runCatching { press(Key.DirectionDown) }.isFailure }
        repeat(20) { if (!focused("On a phone's hotspot")) press(Key.DirectionDown) }
        assertTrue(focused("On a phone's hotspot"))
        press(Key.DirectionCenter)
        until("the choices") { rule.onAllNodesWithText("As little as possible").fetchSemanticsNodes().isNotEmpty() }
        repeat(4) { if (!focused("Up to 1 GB an hour")) press(Key.DirectionDown) }
        press(Key.DirectionCenter)
        assertEquals(app.kinostash.android.data.DataUse.GB_1, Core.settings.mobileData)
        until("back on it") { focused("On a phone's hotspot") && focused("Up to 1 GB an hour") }
        Core.settings.mobileData = null
    }

    @Test fun theSetting() {
        rule.setContent { KinostashTheme { TvSettings() } }
        until("the settings") { rule.onAllNodesWithText("Preferred quality").fetchSemanticsNodes().isNotEmpty() || runCatching { press(Key.DirectionDown) }.isFailure }
        repeat(20) { if (!focused("The way") && !focused("Sound")) press(Key.DirectionDown) }
        assertTrue(focused("Sound"))
        press(Key.DirectionCenter)
        until("the choices") { focused("Original") || rule.onAllNodesWithText("The way it was made").fetchSemanticsNodes().isNotEmpty() }
        repeat(30) { if (!focused("German")) press(Key.DirectionDown) }
        press(Key.DirectionCenter)
        assertEquals("de", Core.settings.soundLanguage)
        until("back on it") { rule.onAllNodesWithText("German").fetchSemanticsNodes().isNotEmpty() }
    }
}

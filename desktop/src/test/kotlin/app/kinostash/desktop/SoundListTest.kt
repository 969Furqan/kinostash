package app.kinostash.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.FakeServer
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.GeneralSettings
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.StreamsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The list of copies: those that sound as you want on top, the others below them, each saying its language. */
@OptIn(ExperimentalTestApi::class)
class SoundListTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    @After fun tearDown() = addons.close()

    private fun top(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().minOf { it.positionInRoot.y }

    @Test fun otherLanguagesComeLast() {
        Core.init(TestPlatform("list")); OfflineDownloads.init(); Core.server = FakeServer()
        addons.streams("Quick").has("movie", "tt8601", "Film 2001 Castellano 1080p" to 500, "Film 2001 1080p" to 60, "Film 2001 ENG ITA 720p" to 30)
        addons.install()
        rule.setContent { KinostashTheme { StreamsScreen("movie", "tt8601", "tt8601", {}, {}) } }
        rule.until("the list") { rule.onAllNodesWithText("Film 2001 Castellano 1080p", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("In other languages").assertExists()
        assertTrue(top("Best pick") < top("Film 2001 ENG ITA 720p") && top("Film 2001 ENG ITA 720p") < top("In other languages") && top("In other languages") < top("Film 2001 Castellano 1080p"))
        assertEquals(1, rule.onAllNodes(hasText("Spanish")).fetchSemanticsNodes().size)
    }

    /** A donghua: the copies you can read first, then those you can't, and at last another season's that the addon mixed in. Each says what it has. */
    @Test fun whatYouCanRead() {
        Core.init(TestPlatform("readlist")); OfflineDownloads.init(); Core.server = FakeServer(); app.kinostash.android.player.TrackMemory.rememberOriginal("tt8602", listOf("zho"), 100)
        addons.streams("Quick").has("series", "tt8602:1:5", "Звезда / Star Show S01E05 1080p [RUS(int) CHI+Sub]" to 90, "Star.Show.S07E05.1080p.EngSubs" to 80, "Star.Show.S01E05.1080p.WEB" to 30, "Star.Show.S01E05.1080p.English.HardSubs" to 20)
        addons.install()
        rule.setContent { KinostashTheme { StreamsScreen("series", "tt8602", "tt8602:1:5", {}, {}) } }
        rule.until("the list") { rule.onAllNodesWithText("Star.Show.S07E05", substring = true).fetchSemanticsNodes().isNotEmpty() }
        val order = listOf("Best pick", "English subtitles", "Star.Show.S01E05.1080p.WEB", "With subtitles in other languages, or none", "Russian subtitles", "By their names, these are other episodes", "Star.Show.S07E05")
        assertEquals(order, order.sortedBy(::top)); rule.onNodeWithText("S7E5").assertExists()
        System.getenv("KS_SHOTS")?.let { to -> java.io.File(to).mkdirs(); javax.imageio.ImageIO.write(rule.onRoot().captureToImage().toAwtImage(), "png", java.io.File(to, "read-list.png")) }
    }

    /** The line in the player. */
    @Test fun nothingToRead() {
        Core.init(TestPlatform("readline")); val n = app.kinostash.android.player.NothingToRead(); val taken = ArrayList<String>()
        val copy = app.kinostash.android.data.StreamItem("A", "A", "Show EngSubs", "aa", 0, null, emptyList(), null)
        rule.setContent { KinostashTheme { androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) { app.kinostash.android.player.NothingToReadLine(n, Modifier.align(androidx.compose.ui.Alignment.BottomStart).padding(24.dp)) { taken += it.description } } } }
        fun offered() = rule.onAllNodesWithText("Take that one").fetchSemanticsNodes().isNotEmpty()
        /** (The clock stands still: it would run on until the line's gone again.) */
        fun pass(ms: Long) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); repeat((ms / 48).toInt()) { rule.mainClock.advanceTimeBy(48) } } // (whole frames)
        assertTrue(!offered()); rule.mainClock.autoAdvance = false
        n.offer.value = copy; pass(1_000); rule.onNodeWithText("Another copy has them", substring = true).assertExists()
        System.getenv("KS_SHOTS")?.let { to -> javax.imageio.ImageIO.write(rule.onRoot().captureToImage().toAwtImage(), "png", java.io.File(to, "read-line.png")) }
        rule.onNodeWithText("Take that one").performClick(); pass(1_000); assertEquals(listOf("Show EngSubs"), taken); assertTrue("gone once it's taken", !offered())
        // For the next copy again; by itself it goes after a while.
        n.clear(); pass(500); n.offer.value = copy.copy(infoHash = "bb"); pass(1_000); assertTrue("for another one", offered())
        pass(18_000); assertTrue("still there", offered()); pass(3_000); assertTrue("gone by itself", !offered()); assertEquals(1, taken.size)
    }

    @Test fun theSetting() {
        Core.init(TestPlatform("setting")); OfflineDownloads.init()
        rule.setContent { KinostashTheme { Column(Modifier.verticalScroll(rememberScrollState())) { GeneralSettings() } } }
        rule.onNodeWithText("Original").performScrollTo()
        rule.onNodeWithText("German").performScrollTo().performClick()
        assertEquals("de", Core.settings.soundLanguage)
        rule.onNodeWithText("Original").performScrollTo().performClick()
        assertEquals("", Core.settings.soundLanguage)
    }
}

package app.kinostash.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

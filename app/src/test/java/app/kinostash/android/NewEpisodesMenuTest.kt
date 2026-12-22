package app.kinostash.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.SmartDownloads
import app.kinostash.android.ui.DetailScreen
import app.kinostash.android.ui.KinostashTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A show's page: its new episodes download by themselves once that's asked for in the download menu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewEpisodesMenuTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule(order = 0) val screen = EmptyScreen()
    @get:Rule(order = 1) val pictures = PicturesReady()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()
    private val addons = FakeAddons()
    @After fun tearDown() = addons.close()

    private fun until(what: String, ok: () -> Boolean) =
        try { rule.waitUntil(15_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }

    private fun open(id: String, status: String) {
        addons.catalogs("Details").answer("/meta/series/$id.json", JSONObject().put("meta", JSONObject().put("id", id).put("type", "series").put("name", "Show").put("status", status)
            .put("videos", JSONArray((1..3).map { FakeAddons.episode(id, 1, it) }))).toString())
        addons.install()
        rule.setContent { KinostashTheme { DetailScreen("series", id, onBack = {}, onPickVideo = {}) } }
        until("the episodes") { rule.onAllNodesWithContentDescription("Download episodes").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun menu() { rule.onNodeWithContentDescription("Download episodes").performClick(); until("the menu") { rule.onAllNodesWithText("Select episodes…").fetchSemanticsNodes().isNotEmpty() } }

    @Test fun onAndOffAgain() {
        Core.history.setWatched(listOf(WatchEntry("tt901:1:2", "tt901", "series", "Show", null, null, 1, 1, 1)), true, notify = false)
        open("tt901", "Continuing")
        menu(); rule.onNodeWithText("New episodes automatically").performClick()
        val s = SmartDownloads.followed["tt901"]!!
        assertTrue(SmartDownloads.looksAfter(s)); assertEquals("from where you are", "tt901:1:2", s.lastVideoId)
        menu(); until("ticked") { rule.onAllNodesWithContentDescription("On").fetchSemanticsNodes().size == 1 }
        rule.onNodeWithText("New episodes automatically").performClick()
        assertFalse(SmartDownloads.looksAfter(SmartDownloads.followed["tt901"]))
    }

    @Test fun notForAShowThatsOver() {
        open("tt902", "Ended")
        menu(); assertTrue(rule.onAllNodesWithText("New episodes automatically").fetchSemanticsNodes().isEmpty())
    }
}

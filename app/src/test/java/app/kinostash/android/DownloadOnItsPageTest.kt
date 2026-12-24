package app.kinostash.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.DetailScreen
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.StreamsScreen
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A download on its title's page and in the list of copies: what it's doing, and a tap that pauses it, or goes on with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadOnItsPageTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule(order = 0) val screen = EmptyScreen()
    @get:Rule(order = 1) val pictures = PicturesReady()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()
    private val addons = FakeAddons()
    private val all get() = OfflineDownloads.store.items.value

    @Before fun none() = all.forEach { OfflineDownloads.store.remove(it.id) }
    @After fun tearDown() { none(); addons.close() }

    private fun until(what: String, ok: () -> Boolean) =
        try { rule.waitUntil(15_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    private fun there(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun button(what: String) = rule.onAllNodesWithContentDescription(what).fetchSemanticsNodes().size
    private fun be(status: DownloadStatus, done: Long, error: String? = null) = OfflineDownloads.store.update(all.single().id) { it.copy(status = status, bytesDone = done, bytesTotal = 100, error = error) }
    private fun copies(type: String, id: String, vararg names: String) = addons.streams("Copies").answer("/stream/$type/$id.json", JSONObject().put("streams", JSONArray(names.mapIndexed { i, n ->
        JSONObject().put("name", "A").put("title", "$n\n👤 ${90 - i}").put("infoHash", "${"ab"[i]}7".repeat(20)).put("fileIdx", 0)
    })).toString())

    @Test fun aFilm() {
        addons.catalogs("Details").answer("/meta/movie/tt9701.json", JSONObject().put("meta", JSONObject().put("id", "tt9701").put("type", "movie").put("name", "Film")).toString())
        copies("movie", "tt9701", "First 1080p"); addons.install()
        rule.setContent { KinostashTheme { DetailScreen("movie", "tt9701", onBack = {}, onPickVideo = {}) } }
        until("its button") { button("Download best quality") == 1 }
        rule.onNodeWithContentDescription("Download best quality").performClick()
        until("queued") { there("Download queued · tap to watch now") && button("Pause download") == 1 }
        be(DownloadStatus.WAITING_FOR_WIFI, 12)
        until("what it waits for") { there("Download waiting for Wi‑Fi · 12% · tap to watch now") }
        rule.onNodeWithContentDescription("Pause download").performClick()
        until("paused") { there("Download paused · 12% · tap to watch now") }
        assertEquals(DownloadStatus.PAUSED, all.single().status)
        rule.onNodeWithContentDescription("Resume download").performClick()
        until("on again") { there("Download queued · 12% · tap to watch now") }
        assertEquals("the same one", DownloadStatus.QUEUED, all.single().status)
    }

    @Test fun anEpisodesMenu() {
        val id = "tt9702"
        addons.catalogs("Details").answer("/meta/series/$id.json", JSONObject().put("meta", JSONObject().put("id", id).put("type", "series").put("name", "Show")
            .put("videos", JSONArray((1..2).map { FakeAddons.episode(id, 1, it) }))).toString())
        addons.install()
        OfflineDownloads.enqueue(StreamItem("A", "Pack 1080p", "", "c7".repeat(20), 0, null, emptyList(), null), DownloadMeta("Show · S1E2", null, "series", id, "$id:1:2", "Show", 1, 2))
        be(DownloadStatus.PAUSED, 40)
        rule.setContent { KinostashTheme { DetailScreen("series", id, onBack = {}, onPickVideo = {}) } }
        until("its row") { there("Download paused · 40% · tap to watch now") }
        rule.onNodeWithText("Download paused · 40% · tap to watch now").performTouchInput { longClick() }
        until("the menu") { there("Resume download") && there("Delete download") }
        rule.onNodeWithText("Resume download").performClick()
        until("on again") { there("Download queued · 40% · tap to watch now") }
        be(DownloadStatus.DOWNLOADING, 41)
        rule.onNodeWithText("Downloading 41% · tap to watch now").performTouchInput { longClick() }
        until("the menu again") { there("Pause download") }
        rule.onNodeWithText("Delete download").performClick()
        until("no trace of it") { !there("Downloading 41% · tap to watch now") && all.isEmpty() }
    }

    @Test fun theListOfCopies() {
        copies("movie", "tt9703", "First 1080p", "Second 1080p"); addons.install()
        rule.setContent { KinostashTheme { StreamsScreen("movie", "tt9703", "tt9703", onBack = {}, onOpenDownloads = {}) } }
        until("a button for each, and one for the best") { button("Download") == 3 }
        rule.onNodeWithText("Download").performClick()
        until("that it's queued, there and on its copy") { rule.onAllNodesWithText("Download queued").fetchSemanticsNodes().size == 2 && button("Download") == 1 }
        be(DownloadStatus.FAILED, 41, "HTTP 503")
        until("that it failed") { rule.onAllNodesWithText("Download failed").fetchSemanticsNodes().size == 2 }
        rule.onAllNodesWithContentDescription("Retry download")[0].performClick()
        until("another try, with how far it was on the button") { there("Download queued · 41%") && there("Download queued") }
        assertEquals(1, all.size)
    }
}

package app.kinostash.android.tv

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The TV player when a copy doesn't play: the remote keeps working through the problem, the copies and a retry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(ExperimentalTestApi::class)
class TvPlayerFocusTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val addons = FakeAddons()
    private val server = MockWebServer()
    @Volatile private var broken = true

    @After fun tearDown() { addons.close(); server.shutdown() }

    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun focused(text: String) = rule.onAllNodes(isFocused() and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun press(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle() }
    private fun until(what: String, ms: Long = 15_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!runCatching(ok).getOrDefault(false)) {
            assertTrue("Never: $what", System.currentTimeMillis() < end)
            // The app's time and the player's own thread both have to move on.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); rule.mainClock.advanceTimeBy(100); rule.waitForIdle(); Thread.sleep(10)
        }
    }

    @Test fun aCopyThatFails() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val video = javaClass.getResourceAsStream("/player/own-subtitles.mkv")!!.readBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (broken) return MockResponse().setResponseCode(404)
                val from = Regex("bytes=(\\d+)-").find(request.getHeader("Range").orEmpty())?.groupValues?.get(1)?.toInt() ?: 0
                return MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(okio.Buffer().write(video, from, video.size - from))
                    .addHeader("Accept-Ranges", "bytes").apply { if (from > 0) addHeader("Content-Range", "bytes $from-${video.size - 1}/${video.size}") }
            }
        }
        server.start()
        addons.streams("Quick").has("movie", "tt80", "Quick 480p" to 3, afterMs = 300)
        addons.streams("Down").down = true
        addons.install()
        app.kinostash.android.Core.settings.autoSwitchSource = false
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "1080p", "👤 50", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Film", "movie", "tt80", "tt80", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        var activity: TvPlayerActivity? = null
        scenario.onActivity { activity = it }
        until("the problem", 60_000) { focused("Try again") }
        // Another copy: the panel fills as addons answer, says who didn't, and Back is where you were.
        press(Key.DirectionRight); press(Key.DirectionCenter)
        until("a copy") { focused("480p") }
        until("who didn't answer") { there("Down didn't answer") }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        until("the button again") { focused("Choose another copy") }
        // It works now: the next press of the remote is for the player, not for finding focus.
        broken = false
        press(Key.DirectionLeft); press(Key.DirectionCenter)
        until("playing") { activity!!.error.value == null && !there("Choose another copy") }
        until("the picture's loading") { activity!!.durationMs.longValue > 0 }
        press(Key.DirectionUp)
        until("the controls") { there("Audio & subtitles") }
        scenario.close()
    }
}

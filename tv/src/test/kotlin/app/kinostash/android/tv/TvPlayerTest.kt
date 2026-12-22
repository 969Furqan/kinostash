package app.kinostash.android.tv

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.Settled
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The TV player's remote controls: controls appear, the audio & subtitles and copies panels open, Back closes them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(ExperimentalTestApi::class)
class TvPlayerTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule
    val rule = createEmptyComposeRule()

    private fun settle(ms: Long = 1_000) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(250); rule.waitForIdle(); Thread.sleep(100) }
    }

    @Test
    fun remoteControls() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        // A "stream" that accepts the connection and never answers: the player stays loading.
        val server = ServerSocket(0)
        val held = mutableListOf<java.net.Socket>()
        thread(isDaemon = true) { runCatching { while (true) held += server.accept() } }
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val stream = StreamItem("Test", "1080p", "👤 50", null, null, "http://127.0.0.1:${server.localPort}/movie.mp4", emptyList(), "movie.mp4")
        runCatching { PlayerActivity.start(ctx, PlayRequest(stream, "Test Movie", "movie", "tt0000001", "tt0000001", "Test Movie", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        var activity: TvPlayerActivity? = null
        scenario.onActivity { activity = it }
        fun press(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; settle(500) }
        fun back() { scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle(700) }
        fun shot(name: String) {
            val dir = System.getenv("KS_TV_SHOTS") ?: return
            scenario.onActivity { a ->
                val v = a.window.decorView
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
                File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        settle(3_000)
        shot("p1-loading")
        rule.onAllNodesWithText("Test Movie").onFirst().assertExists()
        press(Key.DirectionUp); settle(500)
        shot("p2-controls")
        rule.onAllNodesWithText("Audio & subtitles").onFirst().assertExists()
        // Play is focused; right three times reaches Audio & subtitles.
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.DirectionRight); press(Key.DirectionCenter); settle(800)
        shot("p3-tracks")
        rule.onAllNodesWithText("SUBTITLES").onFirst().assertExists()
        back()
        press(Key.DirectionRight); press(Key.DirectionCenter); settle(3_000)
        shot("p4-copies")
        back()
        back() // hides the controls
        shot("p5-hidden")
        check(activity?.isFinishing == false) { "Back with controls showing should only hide them" }
        server.close()
        scenario.close()
    }
}

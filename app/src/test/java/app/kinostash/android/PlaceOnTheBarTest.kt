package app.kinostash.android

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.player.own.Native
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Dragging along the phone's seek bar, or across the picture: what the film shows there, before it goes there. (With KS_DECODERS, see [OwnDecodersTest].) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h360dp-land-xhdpi")
class PlaceOnTheBarTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createEmptyComposeRule()
    private val lib = System.getenv("KS_DECODERS")
    private val server = MockWebServer()

    // (A copy of its own: tests with real graphics have another class loader than those without, and a library belongs to one.)
    @Before fun setUp() {
        assumeTrue(lib != null)
        System.setProperty("kinostash.decoders", File.createTempFile("decoders", ".so").apply { deleteOnExit(); File(lib!!).copyTo(this, overwrite = true) }.path); assertTrue(Native.there)
    }
    // (What the player's own thread writes is passed on by hand: whoever does that in the app may have gone with a test before this one, and the rule would wait for it forever.)
    @Volatile private var over = false
    @Before fun passOn() { kotlin.concurrent.thread(isDaemon = true) { while (!over) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); Thread.sleep(20) } } }
    @After fun tearDown() { over = true; server.shutdown() }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); rule.mainClock.advanceTimeBy(50); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); rule.waitForIdle(); Thread.sleep(5) }
    }

    @Test fun whatsThere() {
        val f = File(System.getProperty("java.io.tmpdir"), "ks-bar.mkv")
        if (!f.exists()) check(ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24", "-f", "lavfi", "-i", "sine=sample_rate=16000", "-t", "120", "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "32k", f.path).inheritIO().start().waitFor() == 0)
        val bytes = f.readBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val from = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                return MockResponse().setResponseCode(206).setBody(Buffer().write(bytes, from, bytes.size - from)).addHeader("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
            }
        }
        server.start()
        val copy = StreamItem("Test", "film", "", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ApplicationProvider.getApplicationContext<android.app.Application>(), PlayRequest(copy, "Film", "movie", "tt91", "tt91", "Film", null, null)) }
        ActivityScenario.launch(PlayerActivity::class.java).use { s ->
            lateinit var a: PlayerActivity; s.onActivity { a = it }
            fun picture(name: String) { rule.mainClock.advanceTimeBy(100); rule.waitForIdle(); s.onActivity { val v = it.window.decorView; Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { b -> v.draw(android.graphics.Canvas(b)) }.let { b -> File(System.getProperty("java.io.tmpdir"), "ks-$name.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) } } } }
            until("playing") { a.isPlaying.value && a.positionMs.longValue > 200 && a.durationMs.longValue > 100_000 }
            a.firstFrame.value = true; s.onActivity { it.pause() }
            fun controls() = rule.onAllNodesWithContentDescription("Speed").fetchSemanticsNodes().isNotEmpty() || rule.onAllNodesWithContentDescription("More").fetchSemanticsNodes().isNotEmpty()
            rule.waitForIdle(); if (!controls()) rule.onRoot().performTouchInput { click(center) }
            until("the controls") { controls() }
            val time = rule.onAllNodesWithText("2:00", substring = true).fetchSemanticsNodes().first().boundsInRoot
            val was = a.player!!.currentPosition

            // Along the bar.
            rule.onRoot().performTouchInput { down(Offset(width * 0.3f, time.center.y)); moveBy(Offset(40f, 0f)); repeat(20) { moveBy(Offset(20f, 0f)); advanceEventTime(16) } }
            until("what's there") { a.glances.now.value != null }
            val first = a.glances.now.value!!.ms
            assertTrue("somewhere in the middle: $first", first in 40_000..90_000); assertEquals("the film stays", was, a.player!!.currentPosition)
            picture("bar")
            rule.onRoot().performTouchInput { repeat(20) { moveBy(Offset(20f, 0f)); advanceEventTime(16) } }
            until("the next one") { (a.glances.now.value?.ms ?: 0) > first }
            rule.onRoot().performTouchInput { up() }; until("there it goes") { a.player!!.currentPosition > first }
            assertNull(a.glances.now.value); assertTrue("the bar is there at once", a.positionMs.longValue > first)

            // Across the picture.
            val here = a.player!!.currentPosition
            rule.onRoot().performTouchInput { down(Offset(width * 0.7f, height * 0.4f)); repeat(24) { moveBy(Offset(-16f, 0f)); advanceEventTime(16) } }
            until("what's there") { a.glances.now.value != null }
            assertTrue(a.glances.now.value!!.ms < here); picture("swipe")
            rule.onRoot().performTouchInput { up() }; until("back it goes") { a.player!!.currentPosition < here - 2_000 }
            assertNull(a.glances.now.value)
        }
    }
}

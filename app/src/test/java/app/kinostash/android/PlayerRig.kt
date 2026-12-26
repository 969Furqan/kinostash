package app.kinostash.android

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The phone's player with real files, from a server inside the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
abstract class PlayerRig {
    protected val server = MockWebServer()
    protected var controller: ActivityController<PlayerActivity>? = null
    protected val player get() = controller!!.get()
    protected val base get() = server.url("").toString().trimEnd('/')
    protected val app: Application get() = ApplicationProvider.getApplicationContext()
    /** Times the video was loaded again after it started (each load starts a new timeline). */
    protected var reloads = 0
    /** Each test plays its own title: what you pick is remembered per title. */
    protected val title = "tt${System.nanoTime()}"

    /** Anything on the server but the videos. */
    protected open fun answer(path: String): MockResponse? = null
    /** A video under /video/, or trouble with it. */
    protected open fun film(file: String, range: String?): MockResponse = video(file, range)

    @Before fun startServer() {
        // Frames come with the clock; otherwise a spinning loader draws them forever.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.startsWith("/video/")) film(path.substringAfterLast('/'), request.getHeader("Range"))
                else answer(path) ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After fun closePlayer() {
        controller?.takeIf { !it.get().isDestroyed }?.pause()?.stop()?.destroy()
        // What Compose still had planned happens now: it's dropped between tests, and the next test's screen would wait for it forever.
        pass(300)
        server.shutdown()
    }

    protected fun copy(file: String) = StreamItem("Test", file, "", null, null, "$base/video/$file", emptyList(), file)
    protected fun request(file: String, id: String = title) = PlayRequest(copy(file), "Film", "movie", id, id, "Film", null, null)

    /** What the app hands to the player it opens. */
    protected fun hand(r: PlayRequest) { runCatching { PlayerActivity.start(app, r) } }

    protected fun play(file: String) { hand(request(file)); open(null) }

    protected fun open(saved: Bundle?) {
        controller = Robolectric.buildActivity(PlayerActivity::class.java).let { if (saved == null) it.setup() else it.setup(saved) }
        player.player!!.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !timeline.isEmpty) reloads++
            }
        })
    }

    /** Let [ms] of the app's time pass (the network and the player's own thread run for real). */
    protected fun pass(ms: Long) = repeat((ms / 50).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10) }

    protected fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { assertTrue("Never: $what (showing ${shown()}, ${player.status.value}, ${player.error.value})", System.currentTimeMillis() < end); pass(50) }
    }

    protected fun shown() = player.cues.value.map { it.text.toString() }

    protected fun reply(text: String) = MockResponse().setBody(text)

    protected fun video(name: String, range: String?) = part(PlayerRig::class.java.getResourceAsStream("/player/$name")!!.use { it.readBytes() }, range)

    protected fun part(b: ByteArray, range: String?): MockResponse {
        val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
            ?: return MockResponse().setBody(okio.Buffer().write(b)).addHeader("Accept-Ranges", "bytes")
        val to = range.substringAfterLast('-').toIntOrNull()?.coerceAtMost(b.size - 1) ?: (b.size - 1)
        return MockResponse().setResponseCode(206).setBody(okio.Buffer().write(b, from, to + 1 - from)).addHeader("Content-Range", "bytes $from-$to/${b.size}")
    }
}

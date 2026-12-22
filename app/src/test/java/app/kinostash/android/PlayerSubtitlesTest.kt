package app.kinostash.android

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.player.TrackMemory
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * The phone's player with real files: which subtitles come on, that choosing an addon's never
 * reloads the video, and what carries over to another copy. The two test videos have Spanish
 * subtitles on by default; one has English ones too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerSubtitlesTest {
    private val server = MockWebServer()
    private var controller: ActivityController<PlayerActivity>? = null
    private val player get() = controller!!.get()
    private val base get() = server.url("").toString().trimEnd('/')
    /** Times the video was loaded again after it started (each load starts a new timeline). */
    private var reloads = 0
    /** Each test plays its own title: what you pick is remembered per title. */
    private val title = "tt${System.nanoTime()}"

    @Before fun setUp() {
        // Frames come with the clock; otherwise a spinning loader draws them forever.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/manifest.json" -> reply("""{"id":"test.subs","name":"Subs","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""")
                    path.startsWith("/subtitles/") -> reply("""{"subtitles":[{"id":"1","url":"$base/broken.srt","lang":"eng"},{"id":"2","url":"$base/en.srt","lang":"eng"},{"id":"3","url":"$base/fr.srt","lang":"fre"}]}""")
                    path == "/broken.srt" -> reply("<html>Busy</html>")
                    path == "/en.srt" -> reply("1\n00:00:00,000 --> 00:03:00,000\nADDON ENGLISH\n")
                    path == "/fr.srt" -> reply("1\n00:00:00,000 --> 00:03:00,000\nADDON FRENCH\n")
                    path.startsWith("/video/") -> video(path.substringAfterLast('/'), request.getHeader("Range"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        runBlocking { Core.addons.install("$base/manifest.json") }
        Core.settings.subtitleLanguage = "en"
    }

    @After fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        // What Compose still had planned happens now: it's dropped between tests, and the next test's screen would wait for it forever.
        pass(300)
        server.shutdown()
    }

    private fun copy(file: String) = StreamItem("Test", file, "", null, null, "$base/video/$file", emptyList(), file)

    private fun play(file: String) {
        runCatching { PlayerActivity.start(ApplicationProvider.getApplicationContext(), PlayRequest(copy(file), "Film", "movie", title, title, "Film", null, null)) }
        controller = Robolectric.buildActivity(PlayerActivity::class.java).setup()
        player.player!!.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !timeline.isEmpty) reloads++
            }
        })
    }

    /** Let [ms] of the app's time pass (the network and the player's own thread run for real). */
    private fun pass(ms: Long) = repeat((ms / 50).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10) }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { assertTrue("Never: $what (showing ${shown()}, ${player.error.value})", System.currentTimeMillis() < end); pass(50) }
    }

    private fun shown() = player.cues.value.map { it.text.toString() }
    private fun texts() = player.tracks(C.TRACK_TYPE_TEXT)

    @Test fun addonSubtitlesTakeTheFilesPlaceWhenItLacksYourLanguage() {
        play("spanish-only.mkv")
        until("the addon's English lines") { shown() == listOf("ADDON ENGLISH") }
        pass(1_000)
        assertEquals(listOf("ADDON ENGLISH"), shown()) // not the file's Spanish ones on top
        assertEquals("English · addon", texts().single { it.selected }.label) // the broken one isn't listed
        assertEquals(2, texts().size)
    }

    @Test fun theFilesOwnComeFirst() {
        play("own-subtitles.mkv")
        until("the file's English lines") { shown() == listOf("OWN ENGLISH") }
        pass(2_000)
        assertEquals(listOf("OWN ENGLISH"), shown())
        assertTrue(texts().none { it.addon != null }) // no need to load any
    }

    @Test fun offMeansOff() {
        Core.settings.subtitleLanguage = ""
        play("spanish-only.mkv")
        until("playing") { player.positionMs.longValue > 1_000 }
        assertEquals(emptyList<String>(), shown())
        assertTrue(texts().none { it.selected })
    }

    @Test fun choosingAnAddonSubtitleDoesntTouchTheVideo() {
        play("own-subtitles.mkv")
        until("the file's English lines") { shown() == listOf("OWN ENGLISH") }
        until("the addons' list") { player.availableSubs.value.size == 3 }
        val before = player.player!!.currentPosition
        player.loadAddonSubtitle("fre")
        until("the French lines") { shown() == listOf("ADDON FRENCH") }
        assertTrue(player.player!!.currentPosition >= before)
        assertEquals("fre", TrackMemory.subtitles(title))
        // Its delay follows at once: three minutes later there's nothing to show yet.
        repeat(6) { player.changeSubtitleDelay(30_000) }
        until("nothing yet") { shown().isEmpty() }
        repeat(6) { player.changeSubtitleDelay(-30_000) }
        until("the French lines again") { shown() == listOf("ADDON FRENCH") }
        // One of the file's own, then off.
        player.selectTrack(C.TRACK_TYPE_TEXT, texts().first { it.label == "Spanish" })
        until("the file's Spanish lines") { shown() == listOf("PROPIO") }
        pass(1_000)
        assertEquals(listOf("PROPIO"), shown())
        player.selectTrack(C.TRACK_TYPE_TEXT, null)
        until("nothing") { shown().isEmpty() }
        pass(1_000)
        assertEquals(emptyList<String>(), shown())
        assertEquals(0, reloads)
    }

    @Test fun anotherCopyKeepsYourSubtitles() {
        play("own-subtitles.mkv")
        until("the addons' list") { player.availableSubs.value.size == 3 && texts().size == 2 }
        player.loadAddonSubtitle("fre")
        until("the French lines") { shown() == listOf("ADDON FRENCH") }
        player.switchSource(copy("spanish-only.mkv"))
        until("the other copy") { reloads == 1 && player.isPlaying.value && texts().count { it.addon == null } == 1 }
        pass(1_000)
        assertEquals(listOf("ADDON FRENCH"), shown())
        assertEquals("French · addon", texts().single { it.selected }.label)
        assertFalse(player.player!!.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT))
    }

    @Test fun anotherCopyWithoutYourLanguageGetsAnAddons() {
        play("own-subtitles.mkv")
        until("the file's English lines") { shown() == listOf("OWN ENGLISH") }
        player.selectTrack(C.TRACK_TYPE_TEXT, texts().first { it.label == "English" })
        until("the addons' list") { player.availableSubs.value.size == 3 }
        player.switchSource(copy("spanish-only.mkv"))
        until("the addon's English lines") { shown() == listOf("ADDON ENGLISH") }
    }

    private fun reply(text: String) = MockResponse().setBody(text)

    private fun video(name: String, range: String?): MockResponse {
        val b = javaClass.getResourceAsStream("/player/$name")!!.use { it.readBytes() }
        val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
            ?: return MockResponse().setBody(okio.Buffer().write(b)).addHeader("Accept-Ranges", "bytes")
        return MockResponse().setResponseCode(206).setBody(okio.Buffer().write(b, from, b.size - from)).addHeader("Content-Range", "bytes $from-${b.size - 1}/${b.size}")
    }
}

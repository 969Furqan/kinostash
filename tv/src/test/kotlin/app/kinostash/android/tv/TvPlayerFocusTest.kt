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
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.Settled
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createEmptyComposeRule()
    private val addons = FakeAddons()
    private val server = MockWebServer()
    @Volatile private var broken = true
    @Volatile private var internet = true
    /** The torrents' others have been found. */
    @Volatile private var ready = true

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

    private fun serve(film: String = "own-subtitles.mkv") {
        val video = javaClass.getResourceAsStream("/player/$film")!!.readBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!internet) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                if (broken) return MockResponse().setResponseCode(404)
                while (!ready && request.path!!.startsWith("/torrents")) Thread.sleep(20)
                val from = Regex("bytes=(\\d+)-").find(request.getHeader("Range").orEmpty())?.groupValues?.get(1)?.toInt() ?: 0
                return MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(okio.Buffer().write(video, from, video.size - from))
                    .addHeader("Accept-Ranges", "bytes").apply { if (from > 0) addHeader("Content-Range", "bytes $from-${video.size - 1}/${video.size}") }
            }
        }
        server.start()
    }

    /** The remote's own play, pause and stop keys, a call or the assistant taking the sound, and the internet dropping out. */
    @Test fun keysSoundAndInternet() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false
        serve()
        app.kinostash.android.data.Connectivity.ask = { internet }
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun copy(name: String) = StreamItem("Test", name, "", null, null, server.url("/$name").toString(), emptyList(), name)
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy("film.mkv"), "Film", "movie", "tt81", "tt81", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 500 }
        a.firstFrame.value = true // (there's no screen here to show one)
        press(Key.MediaPlay); assertTrue("Play doesn't pause", a.wantsPlay.value)
        press(Key.MediaPause); assertTrue(!a.wantsPlay.value)
        until("where it is") { there("Audio & subtitles") }
        press(Key.MediaPause); assertTrue("Pause doesn't play", !a.wantsPlay.value)
        press(Key.MediaPlayPause); assertTrue(a.wantsPlay.value)
        until("playing again") { a.isPlaying.value }

        val audio = shadowOf(ctx.applicationContext.getSystemService(android.media.AudioManager::class.java))
        audio.lastAudioFocusRequest.listener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        until("why it waits") { !a.isPlaying.value && there("On hold while another app uses the sound") }
        audio.lastAudioFocusRequest.listener.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        until("it goes on") { a.isPlaying.value && !there("On hold") }

        internet = false
        scenario.onActivity { a.switchSource(copy("other.mkv")) }
        until("no internet, in words") { there("No internet. It carries on by itself") }
        internet = true
        until("it carries on") { a.isPlaying.value && !there("No internet") }
        press(Key.MediaStop); assertTrue("Stop closes the player", a.isFinishing)
        scenario.close()
    }

    /** The remote's Back as Android passes it on: to what has the focus first, and only then to whoever waits for it. */
    private fun backKey(a: android.app.Activity) {
        for (down in listOf(true, false)) a.runOnUiThread { a.dispatchKeyEvent(android.view.KeyEvent(if (down) android.view.KeyEvent.ACTION_DOWN else android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)) }
        shadowOf(Looper.getMainLooper()).idle(); rule.waitForIdle()
    }

    /** Back takes the buttons away with the first press, a panel too, and the remote goes on working after each. */
    @Test fun backWithTheRemote() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false
        serve()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "film", "", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Film", "movie", "tt87", "tt87", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 200 }
        a.firstFrame.value = true
        press(Key.MediaPause); until("the buttons") { there("Audio & subtitles") && rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        backKey(a); until("gone with one press") { !there("Audio & subtitles") }
        val at = a.player!!.currentPosition
        press(Key.DirectionRight); assertEquals("the remote works", at + 10_000, a.player!!.currentPosition)
        // From a button further along, and out of a panel.
        press(Key.DirectionUp); until("the buttons") { there("Audio & subtitles") }; until("one of them has the focus") { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        repeat(8) { if (!focused("Audio & subtitles")) press(Key.DirectionRight) }
        press(Key.DirectionCenter); until("the panel") { there("SUBTITLES") }
        press(Key.DirectionDown); press(Key.DirectionDown)
        backKey(a); until("the panel is gone with one press") { !there("SUBTITLES") }
        assertTrue("the buttons are still there", there("Audio & subtitles")); until("where it was") { focused("Audio & subtitles") }
        backKey(a); until("the buttons, too") { !there("Audio & subtitles") }; assertTrue(!a.isFinishing)
        backKey(a); until("and then the player") { a.isFinishing }
        scenario.close()
    }

    /** In a language you don't speak, with no subtitles you can read: it says so, and the remote finds the copy that has some. OK still only pauses. */
    @Test fun aCopyYouCanRead() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false; serve("no-subtitles.mkv")
        addons.streams("Quick").has("movie", "tt84", "Show 2026 1080p" to 300, "Show 2026 1080p EngSubs" to 40); addons.install(); app.kinostash.android.Core.settings.subtitleLanguage = "en"
        TrackMemory.rememberOriginal("tt84", listOf("zho"), 100)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "film", "Show 2026 1080p", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Show", "movie", "tt84", "tt84", "Show", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 200 }
        a.firstFrame.value = true
        until("the hint") { there("No English subtitles? Another copy has them") }
        press(Key.DirectionCenter); assertFalse("OK pauses", a.wantsPlay.value); until("the buttons") { there("Copy with English subtitles") && rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }; assertFalse(there("Another copy has them"))
        repeat(8) { if (!focused("Copy with English subtitles")) press(Key.DirectionRight) }
        press(Key.DirectionCenter); until("it's the first one") { focused("With English subtitles: 1080p · 40 seeders") }
        press(Key.DirectionCenter); until("it's changed to") { (a.copyChange.next.value ?: a.source.value)?.description?.startsWith("Show 2026 1080p EngSubs") == true }
        scenario.close()
    }

    /** Paused before there's anything to see: with the first picture come the buttons, so it's seen that it's paused, and Back takes only them away. */
    @Test fun pausedBeforeThePicture() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false; serve()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "film", "", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Film", "movie", "tt89", "tt89", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it; it.pause() }
        until("paused") { !a.wantsPlay.value && !a.isPlaying.value }; assertFalse(there("Audio & subtitles"))
        a.firstFrame.value = true; until("the buttons") { there("Audio & subtitles") }
        backKey(a); until("only the picture") { !there("Audio & subtitles") }; assertFalse(a.isFinishing)
        scenario.close()
    }

    /** The film fails while the buttons were up: they can't be seen any more, so Back leaves at once. */
    @Test fun backFromAProblem() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false; serve()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun copy(name: String) = StreamItem("Test", name, "", null, null, server.url("/$name").toString(), emptyList(), name)
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy("film.mkv"), "Film", "movie", "tt88", "tt88", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 200 }
        a.firstFrame.value = true; press(Key.MediaPause); until("the buttons") { there("Audio & subtitles") }
        broken = true; scenario.onActivity { a.switchSource(copy("gone.mkv")) }; until("what's wrong") { there("Try again") && focused("Try again") }
        backKey(a); until("out") { a.isFinishing }
        scenario.close()
    }

    /** ◀ ▶: a press jumps at once, holding looks for a place and the film goes there once, OK goes there sooner, and Back not at all. */
    @Test fun lookingForAPlace() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false
        serve()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "film", "", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Film", "movie", "tt86", "tt86", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 200 && a.durationMs.longValue == 180_064L }
        a.firstFrame.value = true
        press(Key.MediaPause); until("the controls") { there("Audio & subtitles") }
        val jumps = ArrayList<Long>()
        scenario.onActivity { a.player!!.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPositionDiscontinuity(from: androidx.media3.common.Player.PositionInfo, to: androidx.media3.common.Player.PositionInfo, reason: Int) {
                if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) jumps += to.positionMs
            }
        }) }
        fun at() = a.player!!.currentPosition
        fun hold(k: Key, ms: Long) { rule.onRoot().performKeyInput { keyDown(k); advanceEventTime(ms); keyUp(k) }; rule.waitForIdle() }
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; until("the controls gone") { !there("Audio & subtitles") }

        // Once: there it goes, without waiting for more.
        val was = at()
        press(Key.DirectionRight); assertEquals(listOf(was + 10_000), jumps)
        rule.mainClock.advanceTimeBy(2_000); jumps.clear()
        rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        press(Key.DirectionLeft); assertEquals(listOf(was), jumps); jumps.clear()

        // Held for two seconds: the cursor goes on, and the film stays until it's been let go for a moment.
        rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        hold(Key.DirectionRight, 1_500)
        assertEquals("not one jump on the way", emptyList<Long>(), jumps); assertEquals(was, at())
        until("one jump") { jumps.size == 1 }
        assertTrue("far enough: $jumps", jumps[0] in was + 60_000..was + 120_000); jumps.clear()
        rule.mainClock.advanceTimeBy(3_000); rule.waitForIdle(); assertEquals(emptyList<Long>(), jumps)

        // OK: at once. And it's not "pause", nor does it bring the controls.
        val there = at(); rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        hold(Key.DirectionLeft, 1_000); assertEquals(0, jumps.size); press(Key.DirectionCenter)
        assertEquals(1, jumps.size); assertTrue("$jumps", jumps[0] <= there - 40_000); assertTrue(!there("Audio & subtitles")); assertTrue(!a.wantsPlay.value); jumps.clear()

        // Back: nowhere.
        val here = at(); rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        hold(Key.DirectionRight, 1_000); scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle()
        rule.mainClock.advanceTimeBy(3_000); rule.waitForIdle(); assertEquals(emptyList<Long>(), jumps); assertEquals(here, at()); assertTrue(!a.isFinishing)

        // The end is the end, and the start the start.
        rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        hold(Key.DirectionLeft, 4_000); until("the start") { jumps == listOf(0L) }; jumps.clear()
        rule.mainClock.advanceTimeBy(3_000); rule.waitForIdle()
        // The bar with focus does the same.
        press(Key.DirectionUp); until("the controls") { there("Audio & subtitles") && rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        press(Key.DirectionUp); press(Key.DirectionRight); assertEquals(listOf(10_000L), jumps); jumps.clear()
        rule.onRoot().performKeyInput { advanceEventTime(2_000) }
        hold(Key.DirectionRight, 1_200); assertEquals(0, jumps.size); press(Key.DirectionCenter); assertEquals(1, jumps.size); assertTrue(!a.wantsPlay.value)
        scenario.close()
    }

    /** How far a held button gets, by how long the film is. */
    @Test fun holdingGoesFaster() {
        fun held(ms: Long, dur: Long): Long { val s = SeekSteps(); var t = 5_000L; var sum = s.next(t, false, dur); assertTrue(s.single); t += 400; while (t <= 5_000 + ms) { sum += s.next(t, true, dur); t += 50 }; return sum / 1_000 }
        val film = 7_200_000L; val episode = 1_440_000L
        assertTrue("slow at first: ${held(1_500, film)}", held(1_500, film) in 60..120)
        assertTrue("through a film in a quarter of a minute: ${held(18_000, film)}", held(18_000, film) in 5_400..7_600)
        assertTrue("an episode: ${held(3_000, episode)}", held(3_000, episode) in 180..330)
        assertTrue("and its end: ${held(12_000, episode)}", held(12_000, episode) in 1_000..1_500)
        // Pressed quickly instead.
        val s = SeekSteps(); assertEquals(listOf(10L, 10, 10, 10, 20, 20, 20, 20, 30), (0..8).map { s.next(9_000L + it * 200, false, film) / 1_000 })
        assertEquals(10_000L, s.next(20_000, false, film)); assertTrue(s.single)
    }

    /** A film with two English tracks that don't say what sets them apart (the second is often for the hard of hearing). */
    @Test fun twoTracksOfTheSameName() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false
        serve("two-english.mkv")
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "film", "", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Film", "movie", "tt87", "tt87", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 500 }
        a.firstFrame.value = true // (there's no screen here to show one)
        press(Key.DirectionUp)
        until("the controls") { there("Audio & subtitles") }
        repeat(8) { if (!focused("Audio & subtitles")) press(Key.DirectionRight) }
        assertTrue(focused("Audio & subtitles"))
        press(Key.DirectionCenter)
        until("both, told apart") { there("English (2)") && rule.onAllNodesWithText("English").fetchSemanticsNodes().size == 1 }
        scenario.close()
    }

    /** The button says which quality is on, and another one is a few presses away. */
    @Test fun anotherQualityWithTheRemote() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        broken = false
        serve()
        val before = app.kinostash.android.Core.server
        app.kinostash.android.Core.server = app.kinostash.android.FakeServer()
        app.kinostash.android.server.ServerUrls.base = server.url("/torrents").toString()
        addons.streams("Quick").has("movie", "tt82", "Quick 4K" to 40, "Quick 1080p" to 300, "Quick 720p A" to 30, "Quick 720p B" to 200)
        addons.install()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copy = StreamItem("Test", "Test 1080p", "", null, null, server.url("/film.mkv").toString(), emptyList(), "film.mkv")
        runCatching { PlayerActivity.start(ctx, PlayRequest(copy, "Film", "movie", "tt82", "tt82", "Film", null, null)) }
        val scenario = ActivityScenario.launch<TvPlayerActivity>(Intent(ctx, TvPlayerActivity::class.java))
        lateinit var a: TvPlayerActivity
        scenario.onActivity { a = it }
        until("playing") { a.isPlaying.value && a.positionMs.longValue > 500 }
        a.firstFrame.value = true // (there's no screen here to show one)
        press(Key.DirectionUp)
        until("the controls") { there("Quality · 1080p") }
        repeat(5) { if (!focused("Quality · 1080p")) press(Key.DirectionRight) }
        press(Key.DirectionCenter)
        // OK pressed once too often: the film just plays on.
        fun pressAgain() {
            press(Key.DirectionCenter)
            until("the button again") { focused("Quality · 1080p") }
            assertEquals("Test 1080p", a.source.value?.name)
            press(Key.DirectionCenter)
            until("the panel again") { focused("Playing now") }
        }
        until("the one that's on, not the first") { focused("1080p") && focused("Playing now") }
        pressAgain()
        press(Key.DirectionUp); assertTrue("a better one above", focused("4K"))
        press(Key.DirectionDown); press(Key.DirectionDown)
        assertTrue("one copy for each quality", focused("720p"))
        ready = false
        press(Key.DirectionCenter)
        // The film plays on, and it says so, until the best shared 720p is ready.
        until("that it gets ready") { a.copyChange.next.value?.name == "Quick 720p B" && there("720p is getting ready") }
        assertTrue("the panel's gone", !there("All copies"))
        assertEquals("Test 1080p", a.source.value?.name)
        ready = true
        until("the best shared 720p") { a.source.value?.name == "Quick 720p B" && !there("is getting ready") }
        assertEquals(QualityPref.of(VideoQuality.P720), TrackMemory.quality("tt82"))
        scenario.close()
        app.kinostash.android.Core.server = before
        app.kinostash.android.server.ServerUrls.base = app.kinostash.android.server.ServerUrls.BASE_URL
    }

    @Test fun aCopyThatFails() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        serve()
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
        until("who didn't answer") { (there("Down hasn't answered yet") || there("Down didn't answer")) }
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

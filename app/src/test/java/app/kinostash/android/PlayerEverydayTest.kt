package app.kinostash.android

import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Bundle
import android.os.Looper
import android.view.WindowManager
import androidx.media3.common.Player
import app.kinostash.android.data.Connectivity
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.QualityPref
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.MediaButtons
import app.kinostash.android.player.PlaybackRecovery
import app.kinostash.android.player.SleepTimer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * The phone's player in everyday life: calls, other apps' music, headphones and their buttons, leaving
 * and coming back, the screen going off, and the internet dropping out.
 */
class PlayerEverydayTest : PlayerRig() {
    private val audio get() = app.getSystemService(AudioManager::class.java)
    private val film = "spanish-only.mkv"
    @Volatile private var slow = false
    @Volatile private var internet = true

    /** The torrent's others have been found. */
    @Volatile private var started = false

    override fun film(file: String, range: String?): MockResponse = when {
        file.startsWith("0?") -> { while (!started) Thread.sleep(20); video("own-subtitles.mkv", range) } // from the streaming server
        file.startsWith("here-") -> video(file.removePrefix("here-"), range) // as if it was downloaded
        !internet -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
        slow -> video(file, range).setHeadersDelay(1_500, TimeUnit.MILLISECONDS)
        else -> video(file, range)
    }

    @Before fun setUp() { Core.settings.subtitleLanguage = ""; Connectivity.ask = { internet } }
    @After fun tearDown() { audio.mode = AudioManager.MODE_NORMAL; SleepTimer.cancel() }

    private val going get() = player.player!!.playWhenReady
    private fun playing() = until("playing") { player.isPlaying.value && player.positionMs.longValue > 500 }
    /** What Android tells the app about the sound. */
    private fun sound(change: Int) { shadowOf(audio).lastAudioFocusRequest.listener.onAudioFocusChange(change); pass(300) }
    private val screenOn get() = player.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    private fun minutes(n: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(n))

    // --- Sharing the sound -------------------------------------------------------------------

    @Test fun aCallHoldsTheFilmAndItGoesOnAfterwards() {
        play(film); playing()
        assertNotNull("music elsewhere is asked to stop", shadowOf(audio).lastAudioFocusRequest)
        audio.mode = AudioManager.MODE_RINGTONE
        sound(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(going); assertTrue(player.held.value); assertTrue("still meant to play", player.wantsPlay.value)
        assertEquals("On hold for your call", player.heldNote.value)
        val at = player.player!!.currentPosition
        pass(1_000)
        assertEquals(at, player.player!!.currentPosition)
        audio.mode = AudioManager.MODE_NORMAL
        sound(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(going); assertFalse(player.held.value)
        until("it goes on") { player.positionMs.longValue > at + 300 }
    }

    @Test fun pressingPlayDuringACallPlaysAlong() {
        play(film); playing()
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        sound(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(going)
        val asked = shadowOf(audio).lastAudioFocusRequest
        player.togglePlay(); pass(300)
        assertTrue(going); assertFalse(player.held.value)
        assertTrue("the call keeps the sound", asked === shadowOf(audio).lastAudioFocusRequest)
        player.togglePlay(); pass(300)
        assertFalse("and pause pauses", going)
    }

    @Test fun aFilmStartedDuringACallPlays() {
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        play(film); playing()
        assertNull("without taking the sound from the call", shadowOf(audio).lastAudioFocusRequest)
        pass(2_000)
        assertNull(shadowOf(audio).lastAudioFocusRequest)
        // You hang up, and watch on: from now on it waits for others again.
        audio.mode = AudioManager.MODE_NORMAL
        until("it has the sound") { shadowOf(audio).lastAudioFocusRequest != null }
        assertTrue(going)
        audio.mode = AudioManager.MODE_RINGTONE
        sound(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(going); assertTrue(player.held.value)
    }

    @Test fun playingSomethingElsewherePausesTheFilm() {
        play(film); playing()
        sound(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(going); assertFalse(player.wantsPlay.value); assertFalse(player.held.value)
        pass(1_000)
        assertFalse(going)
        player.togglePlay(); pass(300)
        assertTrue("until you play it again", going)
    }

    @Test fun directionsAreHeardOverTheFilm() {
        play(film); playing()
        sound(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(going); assertEquals(0.2f, player.player!!.volume, 0.01f)
        sound(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1f, player.player!!.volume, 0.01f)
    }

    @Test fun headphonesUnpluggedPausesTheFilm() {
        play(film); playing()
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        until("paused") { !going }
        assertFalse("it's a pause like your own", player.wantsPlay.value)
        pass(500)
        assertFalse(going)
        player.togglePlay(); pass(300)
        assertTrue(going)
    }

    @Test fun buttonsOnHeadphones() {
        Core.settings.seekStepSec = 10
        play(film); playing()
        val buttons = ReflectionHelpers.getField<MediaSession.Callback>(ReflectionHelpers.getField<MediaButtons>(player, "buttons"), "buttons")
        buttons.onPause(); pass(300)
        assertFalse(going); assertFalse(player.wantsPlay.value)
        val at = player.player!!.currentPosition
        buttons.onSkipToNext(); pass(300)
        assertEquals(at + 10_000, player.player!!.currentPosition)
        buttons.onSkipToPrevious(); pass(300)
        assertEquals(at, player.player!!.currentPosition)
        buttons.onSeekTo(60_000); pass(300)
        assertEquals(60_000L, player.player!!.currentPosition)
        buttons.onPlay(); pass(300)
        assertTrue(going)
        buttons.onStop(); pass(300)
        assertFalse(going)
    }

    // --- Leaving and coming back -------------------------------------------------------------

    @Test fun leavingWhileItLoadsKeepsItSilent() {
        slow = true
        play(film); pass(200)
        controller!!.pause().stop()
        until("loaded meanwhile") { player.player!!.playbackState == Player.STATE_READY }
        pass(1_000)
        assertFalse("nothing plays while you're elsewhere", going)
        assertEquals(0L, player.player!!.currentPosition)
        controller!!.restart().start().resume()
        playing()
    }

    @Test fun aFilmYouLeftWaitsForYou() {
        play(film); playing()
        assertTrue("downloads make way", OfflineDownloads.streaming.value)
        controller!!.pause().stop(); pass(300)
        assertFalse(going)
        assertNotNull("others can have the sound", shadowOf(audio).lastAbandonedAudioFocusRequest)
        assertFalse("downloads go on", OfflineDownloads.streaming.value)
        controller!!.restart().start().resume(); pass(500)
        assertFalse("paused, as before", going)
        player.togglePlay()
        playing()
        assertTrue(OfflineDownloads.streaming.value)
    }

    @Test fun downloadsStayAsideDuringTheNextEpisodeToo() {
        play(film); playing()
        val last = controller!!
        last.pause()
        hand(request("own-subtitles.mkv", id = "tt1")); open(null) // the next one opens…
        playing()
        last.stop().destroy(); pass(300) // …before the last one's gone
        assertTrue(OfflineDownloads.streaming.value)
        player.finish(); controller!!.pause().stop().destroy(); pass(300)
        assertFalse(OfflineDownloads.streaming.value)
    }

    @Test fun afterAndroidClosedTheAppTheFilmIsStillThere() {
        play(film); playing()
        player.seekTo(90_000); pass(500)
        val saved = Bundle()
        controller!!.pause().stop().saveInstanceState(saved).destroy()
        hand(request("own-subtitles.mkv", id = "tt0")) // (whatever the app opened last)
        open(saved)
        until("loaded") { player.player!!.playbackState == Player.STATE_READY }
        assertEquals(title, player.req.metaId); assertEquals(film, player.req.stream?.name)
        assertTrue("at ${player.player!!.currentPosition}", player.player!!.currentPosition in 89_000..93_000)
        assertFalse("paused", going)
        player.togglePlay()
        until("it plays") { player.positionMs.longValue > 91_000 }
    }

    @Test fun aFilmYouLeftLoadingPlaysUnlessThatWasLongAgo() {
        slow = true
        for ((away, plays) in listOf(2L to true, 11L to false)) {
            play(film); pass(200)
            val saved = Bundle()
            controller!!.pause().stop().saveInstanceState(saved).destroy() // Android closes the app
            minutes(away)
            open(saved)
            until("loaded") { player.player!!.playbackState == Player.STATE_READY }
            pass(500)
            assertEquals("after $away minutes", plays, going)
            controller!!.pause().stop().destroy()
        }
    }

    @Test fun downloadsStayAsideWhileAnotherAppPlaysTheFilm() {
        play(film); playing()
        player.openExternally(); pass(200)
        controller!!.pause().stop(); minutes(5)
        assertFalse(going)
        assertTrue("it's streaming there", OfflineDownloads.streaming.value)
        controller!!.restart().start().resume(); minutes(2)
        assertFalse("you're back, and it's paused", OfflineDownloads.streaming.value)
    }

    @Test fun theScreenMayGoOffAWhileAfterPausing() {
        play(film); playing()
        assertTrue(screenOn)
        player.pause(); minutes(4)
        assertTrue("a short break", screenOn)
        minutes(2)
        assertFalse("a long one", screenOn)
        player.play(); pass(500)
        assertTrue(screenOn)
        SleepTimer.setMinutes(1, now = System.currentTimeMillis() - 60_000) // it runs out now
        pass(500)
        assertFalse("the sleep timer paused it", player.wantsPlay.value)
        assertFalse("you're asleep", screenOn)
    }

    // --- Another copy, and trouble -----------------------------------------------------------

    @Test fun pausedStaysPausedUnlessYouPickTheCopy() {
        play(film); playing()
        player.pause()
        player.switchSource(copy("own-subtitles.mkv"), byHand = false) // as when a copy is replaced by itself
        until("the other copy") { reloads == 1 && player.player!!.playbackState == Player.STATE_READY }
        pass(500)
        assertFalse(going)
        player.switchSource(copy(film))
        until("one you picked plays") { reloads == 2 && player.isPlaying.value }
    }

    @Test fun anotherQualityGoesOnFromTheSameMoment() {
        play(film); playing()
        val at = player.player!!.currentPosition
        player.pickSource(copy("own-subtitles.mkv").copy(name = "Test 720p"))
        until("it plays in 720p") { player.source.value?.quality == "720p" && reloads == 1 && player.isPlaying.value }
        assertTrue("from $at", player.player!!.currentPosition >= at)
        // The show goes on in it, and it's the copy to carry on with another time.
        assertEquals(QualityPref.of(VideoQuality.P720), TrackMemory.quality(title))
        assertEquals(Core.settings.quality, TrackMemory.quality("another film"))
        assertEquals(player.source.value!!.key, Core.lastStreams.byVideo.value[title])
        player.pickSource(player.source.value!!) // it's on already
        pass(500)
        assertEquals(1, reloads)
    }

    /** A torrent needs a while to get going: the film plays on until it has. */
    @Test fun theFilmPlaysOnUntilTheOtherCopyIsReady() {
        val before = Core.server
        Core.server = FakeServer(); ServerUrls.base = "$base/video"
        try {
            play(film); playing()
            player.firstFrame.value = true // (there's no screen here to show one)
            player.pickSource(StreamItem("Test", "Test 720p", "", "ab".repeat(20), 0, null, emptyList(), "film.mkv"))
            assertEquals("Test 720p", player.copyChange.next.value?.name)
            val at = player.player!!.currentPosition
            pass(600)
            assertEquals("still the same copy", 0, reloads)
            assertTrue(player.isPlaying.value && player.player!!.currentPosition > at)
            assertEquals("Getting it ready", "Test 720p", player.copyChange.next.value?.name)
            started = true
            until("it plays in 720p") { player.source.value?.name == "Test 720p" && reloads == 1 && player.isPlaying.value }
            assertTrue(player.player!!.currentPosition > at)
            assertNull(player.copyChange.next.value)
            // Paused while it gets ready: it's still paused afterwards.
            started = false
            player.pickSource(StreamItem("Test", "Test 480p", "", "ef".repeat(20), 0, null, emptyList(), "film.mkv"))
            player.pause(); pass(300)
            started = true
            until("the other copy") { player.source.value?.name == "Test 480p" && reloads == 2 && player.player!!.playbackState == Player.STATE_READY }
            pass(500)
            assertFalse(going)
        } finally { Core.server = before; ServerUrls.base = ServerUrls.BASE_URL }
    }

    @Test fun pausingWhileItLoads() {
        slow = true
        play(film); pass(200)
        player.togglePlay()
        assertFalse("pause, though nothing plays yet", player.wantsPlay.value)
        until("loaded") { player.player!!.playbackState == Player.STATE_READY }
        pass(500)
        assertFalse(going)
        player.togglePlay()
        playing()
    }

    @Test fun withoutInternetItWaitsAndCarriesOnByItself() {
        play(film); playing()
        player.seekTo(60_000); pass(300)
        internet = false
        player.switchSource(copy("own-subtitles.mkv"))
        until("it says so") { player.status.value == PlaybackRecovery.OFFLINE_NOTE }
        pass(20_000)
        assertNull("no error, no other copy", player.error.value)
        assertEquals("own-subtitles.mkv", player.req.stream?.name)
        assertEquals(PlaybackRecovery.OFFLINE_NOTE, player.status.value)
        assertTrue("the bar shows where you are", player.positionMs.longValue in 59_000..62_000 && player.durationMs.longValue in 179_000..181_000)
        internet = true
        until("it carries on") { player.isPlaying.value && player.positionMs.longValue > 60_500 }
        assertTrue(player.positionMs.longValue < 70_000)
        assertNull(player.status.value)
    }

    @Test fun aDownloadedCopyPlaysWithoutTheInternet() {
        play(film); playing()
        internet = false
        player.switchSource(copy("own-subtitles.mkv"))
        until("it says so") { player.status.value == PlaybackRecovery.OFFLINE_NOTE }
        player.switchSource(copy("here-spanish-only.mkv"))
        until("it plays") { player.isPlaying.value }
        repeat(60) {
            pass(100)
            assertNull("nothing about the internet over it", player.status.value); assertFalse(player.isBuffering.value)
        }
    }

    @Test fun pausedWhileItWaitsForTheInternet() {
        play(film); playing()
        internet = false
        player.switchSource(copy("own-subtitles.mkv"))
        until("it says so") { player.status.value == PlaybackRecovery.OFFLINE_NOTE }
        player.pause()
        internet = true
        until("loaded") { player.player!!.playbackState == Player.STATE_READY }
        pass(500)
        assertFalse(going)
    }
}

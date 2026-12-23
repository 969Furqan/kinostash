package app.kinostash.android

import android.os.SystemClock
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.groups.PartyRef
import app.kinostash.android.groups.WatchParties
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.ui.MetaCache
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** The phone's player in a watch party: it says what its person does, and nothing that nobody did. */
class PlayerPartyTest : PlayerRig() {
    private val line = FakeLine { SystemClock.elapsedRealtime() }
    private val film = "spanish-only.mkv"
    @Volatile private var slow = false

    override fun film(file: String, range: String?): MockResponse = video(file, range).apply { if (slow) setHeadersDelay(1_200, TimeUnit.MILLISECONDS) }

    @Before fun setUp() { Core.settings.subtitleLanguage = ""; Connectivity.ask = { true }; WatchParties.line = line }
    @After fun tearDown() { WatchParties.line = null; WatchParties.current = null; WatchParties.currentGroup = null }

    private fun watch(host: String = "me", at: Long = 0, playing: Boolean = true, everyone: Boolean = true) {
        line.begin("p", host, at, playing, everyone)
        hand(request(film).copy(party = PartyRef(FakeLine.GROUP, "p", host == "me"))); open(null)
    }
    private val at get() = player.player!!.currentPosition
    private fun playing() = until("playing") { player.isPlaying.value && at > 300 }

    /** While another copy loads the film is where it was: nobody is taken to 0:00. */
    @Test fun aCopyThatLoadsIsNobodysJump() {
        watch(); playing(); until("it's a bit into the film") { at > 1_500 }
        val before = at; slow = true
        player.switchSource(copy("own-subtitles.mkv"), byHand = false)
        until("the other copy plays") { reloads == 1 && player.isPlaying.value && at > before }
        pass(1_500)
        assertTrue("said ${line.said.map { it.positionMs }}, was at $before", line.said.none { it.positionMs < before - 300 })
        assertTrue("the others wait for it at most", line.said.all { it.auto })
    }

    @Test fun yourJumpsAreSaidAndTheOthersAreFollowed() {
        watch(); playing()
        player.seekTo(4_000)
        until("your jump is said") { line.said.any { !it.auto && it.positionMs in 3_900..4_900 } }
        player.pause(); until("your pause is said") { line.party?.playing == false }
        val mine = line.said.count { !it.auto }
        // A friend plays, and jumps: this player does the same, and says nothing of its own.
        line.friend(playing = true); until("it plays") { player.isPlaying.value }
        line.friend(to = 1_000); until("it's there") { at in 900..3_500 }
        pass(1_500)
        assertEquals("${line.said}", mine, line.said.count { !it.auto })
        assertTrue("$at, the others ${line.party!!.expectedAt(line.relayNow())}", abs(at - line.party!!.expectedAt(line.relayNow())) < 2_000)
    }

    /** The film starts at the speed you watch this show at, but not in a watch party. */
    @Test fun everyoneWatchesAtTheSameSpeed() {
        TrackMemory.rememberSpeed(title, 1.5f)
        watch(); playing()
        assertEquals(1f, player.player!!.playbackParameters.speed, 0.11f) // (a little more or less while it catches up)
        player.setSpeed(2f); pass(600)
        assertEquals(1f, player.player!!.playbackParameters.speed, 0.11f)
        assertEquals("your own is kept for when you're alone", 1.5f, TrackMemory.speed(title))
    }

    /** Only the host may: this player is taken back to the others, and says why. */
    @Test fun whenOnlyTheHostMay() {
        watch(host = "friend", everyone = false); playing()
        line.friendSays("here"); pass(500)
        player.seekTo(5_000); player.pause()
        until("it plays with the others again") { player.isPlaying.value && abs(at - line.party!!.expectedAt(line.relayNow())) < 2_000 }
        assertTrue("${line.said}", line.said.isEmpty())
        assertEquals(listOf("Only friend can play, pause and jump in this watch party"), line.toasts)
    }

    /** At the end of an episode a guest's player stays open until the host's goes on, and then makes room for the next one. */
    @Test fun theNextEpisodeComesWithTheHost() {
        MetaCache.put(MetaDetail(title, "series", "Show", null, null, null, null, null, null, emptyList(), null, (1..2).map { Video("$title:1:$it", "Part $it", 1, it, "2020-01-0${it}T00:00:00.000Z", null) }))
        line.begin("p", "friend", 0)
        hand(request(film).copy(metaType = "series", videoId = "$title:1:1", party = PartyRef(FakeLine.GROUP, "p", false))); open(null)
        playing(); line.friendSays("here"); until("it knows what's next") { player.upNext.next.value != null }
        line.friend(to = player.player!!.duration - 500)
        until("it's over") { player.player!!.playbackState == androidx.media3.common.Player.STATE_ENDED }
        pass(3_000); line.friendSays("here"); pass(1_000)
        assertFalse("it waits for the host", player.isFinishing)
        line.begin("q", "friend", 0, after = "p")
        until("it makes room for the next one") { player.isFinishing }
    }
}

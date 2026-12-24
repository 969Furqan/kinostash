package app.kinostash.desktop

import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.PlaybackRecovery
import app.kinostash.android.player.PlaybackRecovery.Action
import app.kinostash.android.player.PlaybackRecovery.Beside
import app.kinostash.android.player.PlaybackRecovery.Sample
import app.kinostash.android.player.SourceFallback
import app.kinostash.android.player.SourceFallback.Reason
import app.kinostash.android.player.SwarmStats
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {
    private var t = 1_000_000L
    private var auto = true
    private var internet = true
    private var fetches = 0
    /** How long the last search for copies would wait for slow addons, by the copies already in. */
    private var patience: (List<StreamItem>) -> Long? = { 0 }
    private val looked = mutableListOf<Reason>()
    private var copies: List<StreamItem> = emptyList()
    private val r = PlaybackRecovery(
        streams = { waitMs -> fetches++; patience = waitMs; copies },
        autoSwitch = { auto },
        pref = { QualityPref.of(VideoQuality.P1080) },
        looking = { looked += it },
        internet = { url -> internet || url?.let(Connectivity::onOwnNetwork) == true },
        now = { t },
        server = { server },
    )
    private var server: Int? = 1

    private fun torrent(hash: String, q: String, seeds: Int) = StreamItem("A", q, "x 👤 $seeds", hash, 0, null, emptyList(), null)
    private fun link(id: String, q: String) = StreamItem("A", q, "x", null, null, "https://cdn.example/$id.mkv", emptyList(), null)

    private fun begin(s: StreamItem, online: Boolean = true) = runBlocking { r.beginSource(s, online) }

    /** Feed [secs] one-second samples; return the first action that isn't None (or None). [meanwhile]: also that another copy is to get ready. */
    private fun run(
        secs: Int, buffering: Boolean, started: Boolean = true, wantsPlay: Boolean = true,
        speed: Long? = null, peers: Int = 3, meanwhile: Boolean = false, position: () -> Long = { 0L },
    ): Action = runBlocking {
        repeat(secs) {
            t += 1000
            val a = r.tick(Sample(wantsPlay, buffering, started, position(), speed?.let { SwarmStats(peers, it) }))
            if (a != Action.None && (meanwhile || a !is Action.Alongside && a !is Action.Alone)) return@runBlocking a
        }
        Action.None
    }

    /** Plays normally for [secs], the position moving with the clock. */
    private fun play(secs: Int) = run(secs, buffering = false, position = { t - 1_000_000L })

    @Test fun aLinkThatDoesNotStartIsSwappedForTheSameQuality() {
        val a = link("a", "1080p"); copies = listOf(a, torrent("b", "2160p", 900), link("c", "1080p"))
        begin(a)
        assertEquals(Action.None, run(8, buffering = true, started = false, meanwhile = true))
        // The one of the same quality gets ready next to it.
        assertEquals(Action.Alongside(copies[2], own = a), run(1, buffering = true, started = false, meanwhile = true))
        assertEquals(Action.None, run(20, buffering = true, started = false, meanwhile = true))
        val act = run(2, buffering = true, started = false, meanwhile = true)
        assertEquals("(it isn't ready either: played all the same)", Action.Switch(copies[2], Reason.NOT_STARTING), act)
        assertEquals(listOf(Reason.NOT_STARTING), looked)
    }

    private fun done(s: StreamItem, ready: Boolean, started: Boolean = false) = runBlocking { r.besideDone(s, if (ready) Beside.READY else Beside.WONT, started) }

    /** A link that does come in, only slowly (a slow connection, or an anime's fonts before the film): it has its whole wait, as it would by itself. */
    @Test fun aLinkThatsOnlySlowIsLeftInPeace() {
        val a = link("a", "1080p"); val b = link("b", "1080p"); copies = listOf(a, b, link("c", "1080p"))
        begin(a)
        assertEquals(Action.Alongside(b, own = a), run(9, buffering = true, started = false, meanwhile = true))
        assertEquals(Action.None, runBlocking { r.besideDone(b, Beside.NOT_NEEDED, started = false) })
        assertEquals("nothing else next to it", Action.None, run(21, buffering = true, started = false, meanwhile = true))
        assertEquals("but not for ever", Action.Switch(b, Reason.NOT_STARTING), run(1, buffering = true, started = false, meanwhile = true))
        // On a slow connection that it fills, nothing else answers in time either: that's no reason to say there's no internet.
        begin(a); internet = false
        assertEquals(Action.None, run(30, buffering = true, started = false, meanwhile = true))
        assertEquals(Action.Offline(restartSwarm = false), run(1, buffering = true, started = false, meanwhile = true))
    }

    /** A copy you picked yourself, or a link you added: with two people sharing it, it can take a while, so it has the whole wait. */
    @Test fun theOneYouPickedHasTheWholeWait() {
        val a = torrent("a", "1080p", 2); val b = torrent("b", "1080p", 90); copies = listOf(a, b)
        runBlocking { r.beginSource(a, online = true, yours = true) }
        assertEquals(Action.None, run(45, buffering = true, started = false, speed = 0, meanwhile = true))
        assertEquals(Action.Switch(b, Reason.NOT_STARTING), run(1, buffering = true, started = false, speed = 0, meanwhile = true))
        val mine = a.copy(addonName = app.kinostash.android.data.OwnLinks.NAME); copies = listOf(mine, b); r.fallback.noteGood(b)
        begin(mine); assertEquals(Action.None, run(45, buffering = true, started = false, speed = 0, meanwhile = true))
        // That there's no internet is said early all the same; and the one that came in its place is Kinostash's choice.
        runBlocking { r.beginSource(a, online = true, yours = true) }; internet = false
        assertEquals(Action.Offline(restartSwarm = true), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
        internet = true; begin(b); copies = listOf(b, torrent("c", "1080p", 40))
        assertEquals(Action.Alongside(copies[1]), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
    }

    /** Nobody sends anything of the one Kinostash chose: the next one plays as soon as it can, long before the wait for the first is over. */
    @Test fun theNextOneGetsReadyMeanwhile() {
        val a = torrent("a", "1080p", 6); val b = torrent("b", "1080p", 90); val c = torrent("c", "1080p", 40)
        // (Another file of the same torrent has the same people behind it.)
        copies = listOf(a, a.copy(fileIdx = 3, description = "x 👤 500"), b, c)
        begin(a)
        assertEquals(Action.None, run(8, buffering = true, started = false, speed = 0, peers = 0, meanwhile = true))
        assertEquals(Action.Alongside(b), run(1, buffering = true, started = false, speed = 0, peers = 0, meanwhile = true))
        assertEquals("one at a time", Action.None, run(5, buffering = true, started = false, speed = 0, peers = 0, meanwhile = true))
        assertEquals(Action.Switch(b, Reason.NOT_STARTING), done(b, ready = true))
        assertEquals(1, r.fallback.switches); assertTrue(r.fallback.wasTried(a))
        // That one doesn't get going either: the third, and it counts from the start again.
        begin(b); assertEquals(Action.None, run(8, buffering = true, started = false, speed = 1_000, meanwhile = true))
        assertEquals(Action.Alongside(c), run(1, buffering = true, started = false, speed = 1_000, meanwhile = true))
    }

    @Test fun theFirstOneStartsAfterAll() {
        val a = torrent("a", "1080p", 6); val b = torrent("b", "1080p", 90); copies = listOf(a, b)
        begin(a)
        assertEquals(Action.Alongside(b), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
        assertEquals("in the very same second", Action.None, done(b, ready = true, started = true))
        assertEquals(Action.Alone(b), run(1, buffering = false, meanwhile = true)); assertEquals(Action.None, play(20))
        assertEquals("not any more", Action.None, done(b, ready = true))
        assertEquals(0, r.fallback.switches); assertTrue("it's still one to go to", !r.fallback.wasTried(b))
        // It has just begun to come in as the other one is ready: it gets a moment, and then it's the other one's turn.
        begin(a); copies = listOf(a, b); r.fallback.noteGood(b)
        assertEquals(Action.Alongside(b), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
        run(1, buffering = true, started = false, speed = 500_000); assertEquals(Action.None, done(b, ready = true))
        assertEquals(Action.None, run(4, buffering = true, started = false, speed = 500_000)); assertEquals(Action.Switch(b, Reason.NOT_STARTING), run(3, buffering = true, started = false, speed = 500_000))
        begin(a); r.fallback.noteGood(b)
        assertEquals(Action.Alongside(b), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
        run(1, buffering = true, started = false, speed = 500_000); assertEquals(Action.None, done(b, ready = true))
        assertEquals("and off again", Action.Switch(b, Reason.NOT_STARTING), run(1, buffering = true, started = false, speed = 0))
        // One that gets its data, only slowly, is left in peace.
        begin(b); assertEquals(Action.None, run(30, buffering = true, started = false, speed = 200_000, meanwhile = true))
    }

    @Test fun whenTheNextOneWontDoEither() {
        val a = torrent("a", "1080p", 6); val b = torrent("b", "1080p", 90); val c = torrent("c", "720p", 40); copies = listOf(a, b, c)
        begin(a)
        assertEquals(Action.Alongside(b), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
        assertEquals(Action.None, done(b, ready = false))
        assertEquals("at once", Action.Alongside(c), run(1, buffering = true, started = false, speed = 0, meanwhile = true))
        assertEquals(Action.None, done(c, ready = false))
        assertEquals("nobody left", Action.None, run(20, buffering = true, started = false, speed = 0, meanwhile = true))
        // Paused, switched off, or without internet: none of it.
        begin(a); auto = false; assertEquals(Action.None, run(60, buffering = true, started = false, speed = 0, meanwhile = true)); auto = true
        copies = listOf(a, torrent("d", "1080p", 90)); begin(a); assertEquals(Action.None, run(30, buffering = true, started = false, wantsPlay = false, speed = 0, meanwhile = true))
        internet = false; assertEquals("said right away, not after the whole wait", Action.Offline(restartSwarm = true), run(9, buffering = true, started = false, speed = 0, meanwhile = true))
    }

    @Test fun aFilmOnYourOwnNetworkDoesntWaitForTheInternet() {
        internet = false
        val nas = link("a", "1080p").copy(url = "http://192.168.1.10/film.mkv")
        begin(nas)
        assertTrue(runBlocking { r.onError(started = true, network = true) } is Action.Reconnect)
        begin(nas)
        assertEquals("it says what's wrong", Action.NoneLeft(Reason.FAILED_TO_START), runBlocking { r.onError(started = false, network = true) })
        begin(link("b", "1080p"))
        assertTrue("one from elsewhere waits", runBlocking { r.onError(started = false, network = true) } is Action.Offline)
    }

    @Test fun pausedBeforeTheStartDoesNotCount() {
        val a = link("a", "1080p"); copies = listOf(a, link("c", "1080p"))
        begin(a)
        assertEquals(Action.None, run(120, buffering = true, started = false, wantsPlay = false))
        assertEquals(Action.None, run(29, buffering = true, started = false))
    }

    @Test fun aTorrentStartingSlowlyButSteadilyIsLeftAlone() {
        val a = torrent("a", "1080p", 50); copies = listOf(a, torrent("b", "1080p", 40))
        begin(a)
        assertEquals(Action.None, run(120, buffering = true, started = false, speed = 500_000))
    }

    @Test fun aDroppedConnectionIsReconnectedBeforeSwitching() = runBlocking {
        val a = link("a", "1080p"); val b = link("b", "1080p"); copies = listOf(a, b)
        begin(a)
        assertTrue(r.onError(started = true, network = true) is Action.Reconnect)
        begin(a) // the player starts the same copy again
        t += 30_000
        assertEquals(Action.Switch(b, Reason.FAILED_MIDWAY), r.onError(started = true, network = true))
    }

    @Test fun withSwitchingOffAnErrorIsExplained() = runBlocking {
        auto = false
        val a = link("a", "1080p"); copies = listOf(a, link("b", "1080p"))
        begin(a)
        assertEquals(Action.NoneLeft(Reason.FAILED_TO_START), r.onError(started = false, network = false))
        assertEquals(0, fetches)
    }

    /** The streaming server was stuck, or has ended: that says nothing about the copy, so it goes on, however often. */
    @Test fun theStreamingServerIsStartedAfresh() = runBlocking {
        val a = torrent("a", "1080p", 90); val b = torrent("b", "1080p", 40); copies = listOf(a, b)
        begin(a); play(5)
        fun gone(now: Int?, started: Boolean = true) = runBlocking { server = now; r.onError(started, network = false) }
        assertTrue(gone(2) is Action.Reconnect); begin(a); play(12)
        assertTrue("a moment later, still being started", gone(null) is Action.Reconnect); server = 3; begin(a); play(12)
        repeat(5) { n -> assertTrue(gone(4 + n) is Action.Reconnect); begin(a); play(12) }
        // Before there's any picture, too.
        begin(a); assertTrue(gone(20, started = false) is Action.Reconnect); begin(a)
        // It ends each time this copy is on: then it's the copy.
        play(3); assertTrue(gone(21) is Action.Reconnect); begin(a); play(3); assertTrue(gone(22) is Action.Reconnect); begin(a); play(3)
        assertEquals(Action.Switch(b, Reason.FAILED_MIDWAY), gone(23).let { if (it is Action.Reconnect) { begin(a); play(3); gone(24) } else it })
        // A link has nothing to do with it.
        val c = link("c", "1080p"); copies = listOf(c); begin(c); play(3)
        assertTrue("a link isn't read from it", gone(30) is Action.NoneLeft)
    }

    /** VLC on Windows doesn't notice that the server it reads from is gone: the picture stands still, and nothing more would ever happen. */
    @Test fun thePlayerDoesntNoticeThatTheServerIsGone() {
        val a = torrent("a", "1080p", 90); copies = listOf(a, torrent("b", "1080p", 40))
        begin(a); play(20)
        // Stuck: nobody can say anything about it, and it isn't the copy's fault.
        assertEquals(Action.None, run(15, buffering = true)); server = null; assertEquals("still being started", Action.None, run(6, buffering = true))
        server = 2; assertEquals("it may notice by itself", Action.None, run(4, buffering = true))
        assertTrue(run(1, buffering = true) is Action.Reconnect); begin(a)
        assertEquals("the same server from here on", Action.None, run(10, buffering = true)); play(12)
        // It did notice, and plays on.
        server = 3; assertEquals(Action.None, run(3, buffering = true)); assertEquals(Action.None, play(30))
        // Paused: there's time.
        server = 4; assertEquals(Action.None, run(30, buffering = true, wantsPlay = false)); assertTrue(run(5, buffering = true) is Action.Reconnect); begin(a)
        // Before there's any picture.
        server = 5; assertTrue(run(6, buffering = true, started = false) is Action.Reconnect)
    }

    @Test fun withSwitchingOffADroppedConnectionIsStillReconnected() = runBlocking {
        auto = false
        val a = link("a", "1080p"); copies = listOf(a, link("b", "1080p"))
        begin(a)
        assertTrue(r.onError(started = true, network = true) is Action.Reconnect)
        begin(a)
        t += 30_000
        assertEquals("again: explained", Action.NoneLeft(Reason.FAILED_MIDWAY), r.onError(started = true, network = true))
        assertEquals(0, fetches)
    }

    // --- No internet ---------------------------------------------------------------------------

    @Test fun withoutInternetTheFilmWaitsAndNothingIsUsedUp() = runBlocking {
        val a = link("a", "1080p"); val b = link("b", "1080p"); copies = listOf(a, b)
        begin(a); play(60)
        internet = false
        assertEquals(Action.Offline(restartSwarm = false), r.onError(started = true, network = true))
        assertTrue(r.waiting)
        assertEquals("its next errors change nothing", Action.None, r.onError(started = true, network = true))
        assertEquals(Action.None, run(600, buffering = true))
        assertEquals("no other copies were looked for", 0, fetches)
        // It's back: the same copy again, with all its chances left.
        internet = true
        r.backOnline(); begin(a)
        assertTrue(!r.waiting)
        assertEquals(Action.None, run(29, buffering = true, started = false))
        assertTrue(r.onError(started = true, network = true) is Action.Reconnect)
        begin(a); t += 30_000
        assertEquals(Action.Switch(b, Reason.FAILED_MIDWAY), r.onError(started = true, network = true))
        assertEquals(1, r.fallback.switches)
    }

    @Test fun aCopyThatGetsNothingWithoutInternetIsNotBlamed() {
        internet = false
        val a = link("a", "1080p"); copies = listOf(a, link("b", "1080p"))
        begin(a); play(60)
        assertEquals("a link stuck", Action.Offline(restartSwarm = false), run(60, buffering = true))
        val s = torrent("s", "1080p", 50); copies = listOf(s, torrent("u", "1080p", 90))
        begin(s); play(60)
        assertEquals("a torrent stuck", Action.Offline(restartSwarm = true), run(60, buffering = true, speed = 0))
        begin(s)
        assertEquals("one that doesn't start", Action.Offline(restartSwarm = true), run(400, buffering = true, started = false, speed = 0))
        assertEquals(0, fetches)
    }

    @Test fun aDownloadedFileDoesNotAskForTheInternet() = runBlocking {
        internet = false
        begin(link("a", "1080p"), online = false)
        assertEquals(Action.NoneLeft(Reason.FAILED_MIDWAY), r.onError(started = true, network = false))
    }

    @Test fun aDownloadedFileIsNeverSwitched() = runBlocking {
        val a = torrent("a", "1080p", 50); copies = listOf(a, torrent("b", "1080p", 400))
        begin(a, online = false)
        assertEquals(Action.None, run(300, buffering = true, speed = 0))
        assertEquals(Action.NoneLeft(Reason.FAILED_MIDWAY), r.onError(started = true, network = true))
    }

    @Test fun aStuckTorrentIsReconnectedThenOfferedABetterCopyThenSwitched() {
        val a = torrent("a", "1080p", 10); val better = torrent("b", "1080p", 300); copies = listOf(a, torrent("c", "720p", 900), better)
        begin(a)
        play(60)
        assertEquals(Action.Reconnect(restartSwarm = true, message = "Reconnecting to find more people sharing this…"), run(16, buffering = true, speed = 0))
        assertEquals(Action.None, run(21, buffering = true, speed = 0))
        assertEquals(better, r.offer) // the same quality, well shared
        assertEquals(Action.Switch(better, Reason.STALLED), run(31, buffering = true, speed = 0))
        assertEquals(1, r.fallback.switches)
    }

    @Test fun playingAgainTakesTheOfferAway() {
        val a = torrent("a", "1080p", 10); copies = listOf(a, torrent("b", "1080p", 300))
        begin(a)
        play(60)
        run(16, buffering = true, speed = 0); run(21, buffering = true, speed = 0)
        assertTrue(r.offer != null)
        play(1)
        assertNull(r.offer)
    }

    @Test fun withNothingBetterAStuckTorrentStillMovesToAnotherCopy() {
        val a = torrent("a", "1080p", 300); val other = torrent("b", "1080p", 250); copies = listOf(a, other)
        begin(a)
        play(60)
        run(16, buffering = true, speed = 0); run(21, buffering = true, speed = 0)
        assertNull(r.offer) // 250 seeders isn't clearly better than 300: no button
        assertEquals(Action.Switch(other, Reason.STALLED), run(31, buffering = true, speed = 0))
    }

    @Test fun aStuckCopyNeverGoesBackToOneAlreadyTried() {
        val a = torrent("a", "1080p", 10); val b = torrent("b", "1080p", 300); copies = listOf(a, b)
        begin(a)
        play(60)
        run(16, buffering = true, speed = 0); run(21, buffering = true, speed = 0)
        assertEquals(Action.Switch(b, Reason.STALLED), run(31, buffering = true, speed = 0))
        begin(b)
        play(60)
        run(16, buffering = true, speed = 0); run(21, buffering = true, speed = 0)
        assertNull(r.offer) // a was tried already
        assertEquals(Action.NoneLeft(Reason.STALLED), run(31, buffering = true, speed = 0))
        assertEquals("No other copy to switch to. Still trying this one…", PlaybackRecovery.noneLeftNote(Reason.STALLED))
    }

    @Test fun pausingWhileBufferingIsNotAStall() {
        val a = torrent("a", "1080p", 10); copies = listOf(a, torrent("b", "1080p", 300))
        begin(a)
        play(60)
        assertEquals(Action.None, run(600, buffering = true, wantsPlay = false, speed = 0))
    }

    @Test fun aStuckLinkIsReconnectedThenSwitched() {
        val a = link("a", "1080p"); val b = link("b", "1080p"); copies = listOf(a, b)
        begin(a)
        play(60)
        val frozen = t - 1_000_000L
        assertEquals(Action.None, run(29, buffering = true, position = { frozen }))
        assertTrue(run(2, buffering = true, position = { frozen }) is Action.Reconnect)
        begin(a) // reconnecting starts the same copy again
        play(30)
        val frozen2 = t - 1_000_000L
        assertEquals(Action.Switch(b, Reason.STALLED), run(31, buffering = true, position = { frozen2 }))
    }

    @Test fun aTorrentThatIsTooSlowForItsQualityMovesToALighterCopy() {
        val a = torrent("a", "1080p", 40); val lighter = torrent("c", "720p", 500); copies = listOf(a, torrent("b", "2160p", 900), lighter)
        begin(a)
        play(60)
        // Data comes (64 KB/s), just not fast enough: one long stop.
        val at = t - 1_000_000L
        assertEquals(Action.None, run(44, buffering = true, speed = 64 * 1024, position = { at }))
        assertEquals(Action.Switch(lighter, Reason.TOO_SLOW), run(3, buffering = true, speed = 64 * 1024, position = { at }))
        assertEquals("Switched to a lighter copy (720p · 500 seeders)", SourceFallback.switchedNote(lighter, Reason.TOO_SLOW))
    }

    @Test fun aCopyThatKeepsStoppingMovesToALighterOne() {
        val a = link("a", "2160p"); val lighter = link("c", "1080p"); copies = listOf(a, lighter)
        begin(a)
        var pos = 0L
        var result: Action = Action.None
        // 20 s of playing, then 12 s of buffering, over and over.
        for (round in 1..8) {
            result = run(20, buffering = false, position = { pos += 1000; pos }).takeIf { it != Action.None }
                ?: run(12, buffering = true, position = { pos })
            if (result != Action.None) break
        }
        assertEquals(Action.Switch(lighter, Reason.TOO_SLOW), result)
    }

    @Test fun seekingIsNotBuffering() {
        val a = link("a", "2160p"); copies = listOf(a, link("c", "1080p"))
        begin(a)
        var pos = 0L
        var result: Action = Action.None
        // Each round: play 20 s, jump ahead 10 minutes, buffer 8 s at the new spot.
        for (round in 1..10) {
            result = run(20, buffering = false, position = { pos += 1000; pos })
            pos += 600_000
            if (result == Action.None) result = run(8, buffering = true, position = { pos })
            if (result != Action.None) break
        }
        assertEquals(Action.None, result)
    }

    @Test fun withNothingLighterItStaysAndDoesNotAskAgain() {
        val a = torrent("a", "720p", 40); copies = listOf(a, torrent("b", "1080p", 900))
        begin(a)
        play(60)
        val at = t - 1_000_000L
        assertEquals(Action.NoneLeft(Reason.TOO_SLOW), run(50, buffering = true, speed = 64 * 1024, position = { at }))
        val before = fetches
        assertEquals(Action.None, run(120, buffering = true, speed = 64 * 1024, position = { at }))
        assertEquals(before, fetches)
        assertNull(PlaybackRecovery.noneLeftNote(Reason.TOO_SLOW))
        assertEquals(emptyList<Reason>(), looked) // with nowhere to go, nothing says it's switching
    }

    @Test fun timePausedDuringAStopDoesNotCount() {
        val a = torrent("a", "1080p", 40); copies = listOf(a, torrent("c", "720p", 500))
        begin(a)
        play(60)
        val at = t - 1_000_000L
        assertEquals(Action.None, run(30, buffering = true, speed = 64 * 1024, position = { at }))
        assertEquals(Action.None, run(120, buffering = true, wantsPlay = false, speed = 64 * 1024, position = { at }))
        // Resumed and still buffering: the clock starts again after a short grace, not from before the pause.
        assertEquals(Action.None, run(50, buffering = true, speed = 64 * 1024, position = { at }))
        assertTrue(run(10, buffering = true, speed = 64 * 1024, position = { at }) is Action.Switch)
    }

    @Test fun anOfferIsNotTakenTheMomentYouResume() {
        val a = torrent("a", "1080p", 10); copies = listOf(a, torrent("b", "1080p", 300))
        begin(a)
        play(60)
        run(16, buffering = true, speed = 0); run(21, buffering = true, speed = 0)
        run(300, buffering = true, wantsPlay = false, speed = 0)
        assertEquals(Action.None, run(5, buffering = true, speed = 0))
    }

    @Test fun switchingOffStopsSwitchingButNotReconnectingOrTheOffer() {
        auto = false
        val a = torrent("a", "1080p", 10); copies = listOf(a, torrent("b", "1080p", 300))
        begin(a)
        play(60)
        assertTrue(run(16, buffering = true, speed = 0) is Action.Reconnect)
        run(21, buffering = true, speed = 0)
        assertTrue(r.offer != null)
        assertEquals(Action.None, run(300, buffering = true, speed = 0))
    }

    @Test fun stopsAfterThreeAutomaticSwitches() = runBlocking {
        copies = (1..10).map { link("h$it", "1080p") }
        var cur = copies[0]
        begin(cur)
        repeat(SourceFallback.MAX_SWITCHES) {
            val a = r.onError(started = false, network = false)
            assertTrue(a is Action.Switch)
            cur = (a as Action.Switch).stream
            begin(cur)
        }
        assertEquals(Action.NoneLeft(Reason.FAILED_TO_START), r.onError(started = false, network = false))
    }

    @Test fun nothingElseHappensUntilTheNewCopyBegins() = runBlocking {
        val a = link("a", "1080p"); copies = listOf(a, link("b", "1080p"), link("c", "1080p"))
        begin(a)
        assertTrue(r.onError(started = false, network = false) is Action.Switch)
        assertEquals(Action.None, r.onError(started = false, network = false))
        assertEquals(Action.None, run(60, buffering = true, started = false))
    }

    @Test fun aSlowAddonIsOnlyWaitedForWhenThereIsNothingElse() = runBlocking {
        val a = link("a", "1080p"); val b = link("b", "720p"); copies = listOf(a, b)
        begin(a)
        r.onError(started = false, network = false)
        // With only the copy that failed in, it waits for more; with another one, not for long.
        assertEquals(null, patience(emptyList()))
        assertEquals(null, patience(listOf(a)))
        assertEquals(3_000L, patience(listOf(a, b)))
    }

    /** You changed to 4K while 1080p played well: when 4K won't do, it goes back to that one, not to any other. */
    @Test fun backToTheCopyThatPlayedWell() {
        val mine = torrent("mine", "1080p", 12); val best = torrent("best", "1080p", 900); val uhd = torrent("uhd", "2160p", 40)
        copies = listOf(uhd, torrent("uhd2", "2160p", 30), best, mine)
        begin(mine); assertEquals(Action.None, play(30))
        begin(uhd)
        assertEquals(Action.Switch(mine, Reason.NOT_STARTING), run(120, buffering = true, started = false, speed = 0))
        begin(mine); play(30)
        // Once more, and this time 4K plays, but it doesn't come in fast enough.
        begin(torrent("uhd3", "2160p", 40)); play(60)
        val at = t - 1_000_000L
        assertEquals(Action.Switch(mine, Reason.TOO_SLOW), run(50, buffering = true, speed = 64 * 1024, position = { at }))
    }

    /** Not to one you left because it was stuck. */
    @Test fun notToOneThatWasStuck() {
        val stuck = torrent("stuck", "1080p", 12); val uhd = torrent("uhd", "2160p", 40); val best = torrent("best", "1080p", 900)
        copies = listOf(uhd, best, stuck)
        begin(stuck); play(30); run(15, buffering = true, speed = 0)
        begin(uhd)
        assertEquals(Action.Switch(best, Reason.NOT_STARTING), run(120, buffering = true, started = false, speed = 0))
        // Nor, for a copy that keeps stopping, to a heavier one that played well.
        val r2 = SourceFallback(); val hd = torrent("hd", "720p", 50)
        r2.noteGood(uhd)
        assertEquals(null, r2.candidate(emptyList(), hd, QualityPref.of(VideoQuality.P1080), Reason.TOO_SLOW))
        assertEquals(uhd, r2.candidate(emptyList(), hd, QualityPref.of(VideoQuality.P1080), Reason.STALLED))
    }
}

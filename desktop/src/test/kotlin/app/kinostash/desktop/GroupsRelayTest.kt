package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.groups.Group
import app.kinostash.android.groups.Groups
import app.kinostash.android.groups.PartyPlayer
import app.kinostash.android.groups.PartyRef
import app.kinostash.android.groups.PartySession
import app.kinostash.android.groups.WatchParties
import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

/** Two app instances talking through a real relay (relay/server.mjs on Node). */
class GroupsRelayTest {
    companion object {
        private var relay: Process? = null
        private const val PORT = 18799

        @BeforeClass @JvmStatic fun startRelay() {
            val dir = File("../relay").canonicalFile
            val node = runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)
            assumeTrue("needs Node and relay/node_modules", node && File(dir, "node_modules/ws").exists())
            relay = ProcessBuilder("node", "server.mjs").directory(dir)
                .apply { environment()["PORT"] = "$PORT"; environment()["DATA_DIR"] = Files.createTempDirectory("relay").toString() }
                .redirectErrorStream(true).start()
            Thread.sleep(800)
            Core.init(TestPlatform("a"))
            Core.settings.relayUrl = "http://127.0.0.1:$PORT"
            OfflineDownloads.init()
        }

        @AfterClass @JvmStatic fun stop() { relay?.destroy() }
    }

    private fun waitFor(ms: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out" }; Thread.sleep(50) }
    }

    @Test fun groupsDownloadsAndWatchParty() {
        val a = Core.groups
        val b = Groups(TestPlatform("b"))
        a.myName = "Alice"; b.myName = "Bob"
        a.start(); b.start()

        // Create and join with the invite code; both see the name, the host and each other.
        val g = (kotlinx.coroutines.runBlocking { a.create("movie-night", "correct horse battery", "Movie night") } as Groups.Access.Ok).group
        assertNull(Group.parseInvite("KS-garbage"))
        // Taken name / wrong password / unknown group are all refused.
        assertTrue(kotlinx.coroutines.runBlocking { b.create("movie-night", "another password", "x") } is Groups.Access.Error)
        assertTrue(kotlinx.coroutines.runBlocking { b.join("movie-night", "wrong password!") } is Groups.Access.Error)
        assertTrue(kotlinx.coroutines.runBlocking { b.join("no-such-group", "whatever123") } is Groups.Access.Error)
        val joined = (kotlinx.coroutines.runBlocking { b.join("Movie-Night", "correct horse battery") } as Groups.Access.Ok).group
        assertEquals(g.id, joined.id)
        runCatching { waitFor { b.live.value[g.id]?.name == "Movie night" && (a.live.value[g.id]?.members?.size ?: 0) == 2 } }
            .onFailure { error("A=${a.live.value[g.id]} B=${b.live.value[g.id]}") }
        assertTrue(a.isHost(g.id)); assertTrue(!b.isHost(g.id))
        assertEquals(setOf("Alice", "Bob"), b.live.value[g.id]!!.members.map { it.name }.toSet())

        // The relay only ever stores ciphertext.
        val stored = (java.net.URL("http://127.0.0.1:$PORT/g/${g.id}").openConnection() as java.net.HttpURLConnection)
            .apply { setRequestProperty("Authorization", "Bearer ${g.token}") }.inputStream.bufferedReader().readText()
        assertTrue("names must not be readable on the relay", "Movie night" !in stored && "Alice" !in stored)

        // Host shares a download: members receive it.
        val stream = StreamItem("Torrentio", "1080p", "👤 50", "abcdef0123456789abcdef0123456789abcdef01", 2, null, listOf("udp://tracker:1337"), "ep1.mkv")
        a.shareDownload(g.id, stream, DownloadMeta("Show · S1E1", null, "series", "tt1", "tt1:1:1", "Show", 1, 1, "Pilot"))
        waitFor { b.live.value[g.id]?.downloads?.size == 1 }
        val d = b.live.value[g.id]!!.downloads.single()
        assertEquals("tt1:1:1", d.meta.videoId); assertEquals(stream.infoHash, d.stream.infoHash); assertEquals(2, d.stream.fileIdx)

        // Watch party: host plays and seeks; the member's player follows.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = FakePlayer(); val guest = FakePlayer()
        val req = app.kinostash.android.player.PlayRequest(stream, "Show · S1E1", "series", "tt1", "tt1:1:1", "Show", null, "S1E1")
        val ref = WatchParties.start(g.id, req, 0, playing = true)
        waitFor { b.live.value[g.id]?.party?.id == ref.partyId }
        val hostSession = PartySession(ref, host, scope).apply { start() }
        // The guest uses its own Groups instance: wire it in through Core for the session.
        val guestSession = GuestSession(b, PartyRef(g.id, ref.partyId, host = false), guest, scope)
        guestSession.start()
        runCatching { waitFor(8_000) { guest.playing && abs(guest.pos - host.pos) < 800 } }.onFailure {
            error("guest playing=${guest.playing} pos=${guest.pos} host playing=${host.playing} pos=${host.pos} party=${b.live.value[g.id]?.party}")
        }
        host.seekTo(600_000); hostSession.jumped(600_000) // the host jumps ahead
        runCatching { waitFor(8_000) { abs(guest.pos - host.pos) < 2_500 } }.onFailure {
            error("after seek: guest playing=${guest.playing} pos=${guest.pos} host playing=${host.playing} pos=${host.pos} partyA=${a.live.value[g.id]?.party?.let { it.positionMs to it.at }} partyB=${b.live.value[g.id]?.party?.let { it.positionMs to it.at }}")
        }
        host.pause()
        runCatching { waitFor(8_000) { !guest.playing && !host.playing } }.onFailure { error("after pause: guest=${guest.playing} host=${host.playing}") }
        host.play()
        waitFor(8_000) { guest.playing && abs(guest.pos - host.pos) < 1_000 }
        // The guest buffers: the host holds everyone, then resumes when the guest is ready.
        guest.buffering = true
        waitFor(8_000) { !host.playing && a.live.value[g.id]?.party?.holdFor == "Bob" }
        guest.buffering = false
        waitFor(8_000) { host.playing && a.live.value[g.id]?.party?.holdFor == null }
        scope.cancel()
    }

    /** A planned movie night reaches every member, and its title is shared so it downloads ahead. */
    @Test fun movieNightReachesMembers() {
        val a = Groups(TestPlatform("na")); val b = Groups(TestPlatform("nb"))
        a.myName = "Ann"; b.myName = "Ben"
        a.start(); b.start()
        val g = (kotlinx.coroutines.runBlocking { a.create("film-club", "correct horse battery", "Film club") } as Groups.Access.Ok).group
        assertTrue(kotlinx.coroutines.runBlocking { b.join("film-club", "correct horse battery") } is Groups.Access.Ok)
        waitFor { b.live.value[g.id]?.connected == true }
        val stream = StreamItem("Torrentio", "1080p", "👤 80", "1123456789abcdef0123456789abcdef01234567", 0, null, emptyList(), "f.mkv")
        val at = System.currentTimeMillis() + 3 * 3600_000L
        a.planNight(g.id, stream, DownloadMeta("Film", null, "movie", "tt5", "tt5", "Film"), at)
        waitFor { b.live.value[g.id]?.nights?.size == 1 }
        val n = b.live.value[g.id]!!.nights.single()
        assertEquals("Film", n.meta.title); assertEquals(at, n.at); assertEquals("Ann", n.byName); assertEquals(stream.infoHash, n.stream?.infoHash)
        waitFor { b.live.value[g.id]?.downloads?.any { it.meta.videoId == "tt5" } == true }
        a.cancelNight(g.id, n.id)
        waitFor { b.live.value[g.id]?.nights?.isEmpty() == true }
        // An episode: the show, season and episode come through too.
        a.planNight(g.id, null, DownloadMeta("Show · S2E3 · Heist", null, "series", "tt7", "tt7:2:3", "Show", 2, 3, "Heist"), at)
        waitFor { b.live.value[g.id]?.nights?.size == 1 }
        val ep = b.live.value[g.id]!!.nights.single().meta
        assertEquals("tt7:2:3", ep.videoId); assertEquals(2, ep.season); assertEquals(3, ep.episode); assertEquals("Heist", ep.episodeTitle); assertEquals("Show", ep.showName)
    }

    /** The watchlist: suggestions with votes from each member, most votes first; votes don't overwrite each other. */
    @Test fun watchlistVotes() {
        val a = Groups(TestPlatform("wa")); val b = Groups(TestPlatform("wb"))
        a.myName = "Ann"; b.myName = "Ben"
        a.start(); b.start()
        val g = (kotlinx.coroutines.runBlocking { a.create("vote-club", "correct horse battery", "Votes") } as Groups.Access.Ok).group
        assertTrue(kotlinx.coroutines.runBlocking { b.join("vote-club", "correct horse battery") } is Groups.Access.Ok)
        waitFor { b.live.value[g.id]?.connected == true }
        a.addToWatchlist(g.id, "movie", "tt1", "Alpha", null)
        Thread.sleep(50)
        b.addToWatchlist(g.id, "series", "kitsu:42", "Beta", null)
        waitFor { a.live.value[g.id]?.watchlist?.size == 2 && b.live.value[g.id]?.watchlist?.all { it.votes.size == 1 } == true }
        // Both vote for Beta at the same time: it goes to the top with 2 votes.
        a.vote(g.id, "kitsu:42", true)
        waitFor { b.live.value[g.id]?.watchlist?.first()?.let { it.metaId == "kitsu:42" && it.votes == setOf(a.myId, b.myId) } == true }
        assertEquals("Ben", b.live.value[g.id]!!.watchlist.first().byName)
        a.vote(g.id, "kitsu:42", false)
        waitFor { b.live.value[g.id]?.watchlist?.first { it.metaId == "kitsu:42" }?.votes == setOf(b.myId) }
        a.removeFromWatchlist(g.id, "tt1")
        waitFor { b.live.value[g.id]?.watchlist?.map { it.metaId } == listOf("kitsu:42") }
    }

    /** A show watched together: each member's own progress and the group's together point travel separately. */
    @Test fun showWatchedTogether() {
        val a = Groups(TestPlatform("ta")); val b = Groups(TestPlatform("tb"))
        a.myName = "Ann"; b.myName = "Ben"
        a.start(); b.start()
        val g = (kotlinx.coroutines.runBlocking { a.create("couch-crew", "correct horse battery", "Couch") } as Groups.Access.Ok).group
        assertTrue(kotlinx.coroutines.runBlocking { b.join("couch-crew", "correct horse battery") } is Groups.Access.Ok)
        waitFor { b.live.value[g.id]?.connected == true }
        a.startTogether(g.id, "series", "tt9", "Show", null)
        waitFor { b.live.value[g.id]?.together?.size == 1 }
        // Ben watches ahead on his own; the group's point stays where it was.
        b.publishProgress(g.id, "tt9", app.kinostash.android.groups.Ep.of("tt9:2:2")!!)
        waitFor { a.live.value[g.id]?.together?.single()?.members?.get(b.myId)?.label == "S2E2" }
        assertNull(a.live.value[g.id]!!.together.single().point)
        // They watch S1E3 together.
        a.setTogetherPoint(g.id, "tt9", app.kinostash.android.groups.Ep.of("tt9:1:3")!!)
        waitFor { b.live.value[g.id]?.together?.single()?.point?.label == "S1E3" }
        assertEquals("You're ahead on your own, at S2E2", b.live.value[g.id]!!.together.single().yourPosition(b.myId))
        a.stopTogether(g.id, "tt9")
        waitFor { b.live.value[g.id]?.together?.isEmpty() == true }
    }

    /** Ready check: nobody plays until everyone has loaded; then a countdown and everyone starts together. */
    @Test fun readyCheckThenCountdown() {
        val a = Groups(TestPlatform("ra")); val b = Groups(TestPlatform("rb"))
        a.myName = "Ann"; b.myName = "Ben"
        a.start(); b.start()
        val g = (kotlinx.coroutines.runBlocking { a.create("ready-check", "correct horse battery", "Ready") } as Groups.Access.Ok).group
        assertTrue(kotlinx.coroutines.runBlocking { b.join("ready-check", "correct horse battery") } is Groups.Access.Ok)
        waitFor { (a.live.value[g.id]?.members?.size ?: 0) == 2 }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = FakePlayer(); val guest = FakePlayer().apply { loaded = false; play() } // the guest is still finding its stream
        host.seekTo(120_000)
        val stream = StreamItem("Torrentio", "1080p", "", "0123456789abcdef0123456789abcdef01234567", 0, null, emptyList(), "m.mkv")
        val req = app.kinostash.android.player.PlayRequest(stream, "Film", "movie", "tt9", "tt9", "Film", null, null)
        // As WatchParties.start(…, lobby = true) does, but on this test's own Groups instance.
        val party = app.kinostash.android.groups.Party("p1", a.myId, a.myName, req.title, req.metaType, req.metaId, req.videoId, req.metaName, null, null, stream, false, 120_000, a.relayNow(), 1f, true, lobby = true)
        a.putParty(g.id, party)
        val ref = PartyRef(g.id, party.id, host = true)
        val hostSession = PartySession(ref, host, scope, a); hostSession.start()
        waitFor { b.live.value[g.id]?.party?.lobby == true }
        GuestSession(b, PartyRef(g.id, ref.partyId, host = false), guest, scope).start()
        // While the guest loads, the host waits (paused) and says who it's waiting for.
        waitFor(8_000) { hostSession.lobby.value?.waitingFor == listOf("Ben") }
        Thread.sleep(1_000)
        assertTrue("nobody plays during the ready check", !host.playing && a.live.value[g.id]?.party?.lobby == true)
        // Loaded but buffering: still not ready.
        guest.loaded = true; guest.buffering = true
        Thread.sleep(1_500)
        assertTrue(hostSession.lobby.value?.waitingFor == listOf("Ben") && hostSession.countdown.value == null)
        // The guest is ready: a countdown, then both play from the same point.
        guest.buffering = false
        waitFor(6_000) { hostSession.countdown.value != null }
        assertTrue(!host.playing)
        waitFor(8_000) { host.playing && guest.playing }
        assertTrue("host ${host.pos} guest ${guest.pos}", abs(host.pos - guest.pos) < 1_000 && host.pos in 120_000..125_000)
        assertNull(hostSession.lobby.value)
        // The host leaves: the party passes to Ben and keeps going instead of ending.
        hostSession.stop()
        waitFor(6_000) { b.live.value[g.id]?.party?.hostId == b.myId }
        assertEquals("Ben", b.live.value[g.id]!!.party!!.hostName)
        Thread.sleep(1_000)
        assertTrue("the party carries on", b.live.value[g.id]?.party != null && guest.playing)
        scope.cancel()
    }

    /** The host's film stops for a while (it buffers, or a call comes in): the others wait a moment, then go on, and aren't pulled back. */
    @Test fun theHostsOwnTrouble() {
        val a = Groups(TestPlatform("ha")); val b = Groups(TestPlatform("hb"))
        a.myName = "Ann"; b.myName = "Ben"
        a.start(); b.start()
        val g = (kotlinx.coroutines.runBlocking { a.create("host-trouble", "correct horse battery", "Trouble") } as Groups.Access.Ok).group
        assertTrue(kotlinx.coroutines.runBlocking { b.join("host-trouble", "correct horse battery") } is Groups.Access.Ok)
        waitFor { (a.live.value[g.id]?.members?.size ?: 0) == 2 }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        /** A player whose picture stands still while it's stuck, though it's meant to play. */
        class Stuck : PartyPlayer by FakePlayer() {
            val p = FakePlayer(); @Volatile var stuck = false; private var at = 0L
            /** (Once it's over it goes on where it stood, as players do.) */
            fun stick(on: Boolean) { if (on) at = p.pos else p.seekTo(at); stuck = on }
            override fun positionMs() = if (stuck) at else p.pos
            override fun isPlaying() = p.playing
            override fun isBuffering() = stuck
            override fun isLoaded() = true
            override fun play() = p.play()
            override fun pause() = p.pause()
            override fun seekTo(ms: Long) { at = ms; p.seekTo(ms) }
            override fun setRate(rate: Float) = p.setRate(rate)
        }
        val host = Stuck(); val guest = FakePlayer()
        host.seekTo(60_000); host.play()
        val stream = StreamItem("Torrentio", "1080p", "", "0123456789abcdef0123456789abcdef01234568", 0, null, emptyList(), "m.mkv")
        val party = app.kinostash.android.groups.Party("p2", a.myId, a.myName, "Film", "movie", "tt9", "tt9", "Film", null, null, stream, true, 60_000, a.relayNow(), 1f, true, lobby = false)
        a.putParty(g.id, party)
        val session = PartySession(PartyRef(g.id, party.id, host = true), host, scope, a, holdMs = 4_000).apply { start() }
        waitFor { b.live.value[g.id]?.party?.id == party.id }
        val guestSession = PartySession(PartyRef(g.id, party.id, host = false), guest, scope, b).apply { start() }
        waitFor(8_000) { guest.playing && abs(guest.pos - host.positionMs()) < 1_000 }

        host.stick(true)
        // (All at once: it's over again after a moment, and this may get its turn late on a busy computer.)
        runCatching { waitFor(6_000) { !guest.playing && b.live.value[g.id]?.party?.holdFor == "Ann" && guestSession.status.value == "Waiting for Ann…" } }
            .onFailure { error("guest ${guest.playing} at ${guest.pos}, host at ${host.positionMs()}, says ${guestSession.status.value} / ${session.status.value}, watching ${session.watching.value}/${guestSession.watching.value}, party ${b.live.value[g.id]?.party?.copy(stream = null)}") }
        assertNull("the host sees their own player's word for it", session.status.value)
        // It takes long: the others go on, and nothing takes them back to where the host is stuck.
        waitFor(8_000) { guest.playing }
        val from = guest.pos
        var last = from; var back = 0L
        repeat(45) { Thread.sleep(100); back = maxOf(back, last - guest.pos); last = guest.pos }
        assertTrue("moved from $from to $last", last - from > 3_500)
        assertTrue("went back by $back ms", back < 500)
        // It's over: the host catches up.
        host.stick(false)
        waitFor(8_000) { host.p.playing && abs(guest.pos - host.positionMs()) < 1_500 }
        assertTrue(guest.pos >= last)
        scope.cancel()
    }

    /** The host leaves their player for another app: it pauses for everyone, and from then on the others can go on without them. */
    @Test fun leavingForAnotherApp() {
        val a = Groups(TestPlatform("la")); val b = Groups(TestPlatform("lb"))
        a.myName = "Ann"; b.myName = "Ben"
        a.start(); b.start()
        val g = (kotlinx.coroutines.runBlocking { a.create("back-soon", "correct horse battery", "Back soon") } as Groups.Access.Ok).group
        assertTrue(kotlinx.coroutines.runBlocking { b.join("back-soon", "correct horse battery") } is Groups.Access.Ok)
        waitFor { (a.live.value[g.id]?.members?.size ?: 0) == 2 }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        class Leaves : PartyPlayer by FakePlayer() {
            val p = FakePlayer(); @Volatile var away = false; @Volatile var touched = 0
            override fun positionMs() = p.pos
            override fun isPlaying() = p.playing
            override fun isBuffering() = p.buffering
            override fun isLoaded() = true
            override fun isAway() = away
            override fun play() { if (away) touched++ else p.play() }
            override fun pause() = p.pause()
            override fun seekTo(ms: Long) { if (away) touched++; p.seekTo(ms) }
            override fun setRate(rate: Float) = p.setRate(rate)
        }
        val host = Leaves(); val guest = FakePlayer()
        host.seekTo(60_000); host.play()
        val stream = StreamItem("Torrentio", "1080p", "", "0123456789abcdef0123456789abcdef01234569", 0, null, emptyList(), "m.mkv")
        val party = app.kinostash.android.groups.Party("p3", a.myId, a.myName, "Film", "movie", "tt9", "tt9", "Film", null, null, stream, true, 60_000, a.relayNow(), 1f, true, lobby = false)
        a.putParty(g.id, party)
        PartySession(PartyRef(g.id, party.id, host = true), host, scope, a, holdMs = 3_000).start()
        waitFor { b.live.value[g.id]?.party?.id == party.id }
        PartySession(PartyRef(g.id, party.id, host = false), guest, scope, b).start()
        waitFor(8_000) { guest.playing && abs(guest.pos - host.positionMs()) < 1_000 }

        Thread.sleep(1_000) // (both have seen it going)
        host.away = true; host.pause() // as the player does when it's covered
        waitFor(6_000) { !guest.playing }
        val left = host.positionMs()
        guest.play()
        waitFor(6_000) { b.live.value[g.id]?.party?.playing == true }
        var last = guest.pos; val from = last; var back = 0L
        repeat(40) { Thread.sleep(100); back = maxOf(back, last - guest.pos); last = guest.pos }
        assertTrue("the others go on (from $from to $last, back by $back)", guest.playing && last - from > 3_000 && back < 500)
        // Someone's film stops to load meanwhile: the wait ends where the party is, not where the host left.
        guest.buffering = true
        waitFor(6_000) { b.live.value[g.id]?.party?.holdFor == "Ben" }
        guest.buffering = false
        waitFor(6_000) { b.live.value[g.id]?.party?.let { it.playing && it.holdFor == null } == true && guest.playing }
        assertTrue("at ${guest.pos}, was at $last", guest.pos > last - 1_000)
        assertEquals("the host's player is left alone", 0, host.touched)
        assertEquals(left, host.positionMs())
        assertTrue(!host.isPlaying())

        host.away = false
        waitFor(8_000) { host.isPlaying() && abs(guest.pos - host.positionMs()) < 1_500 }
        assertTrue(guest.playing && guest.pos >= last - 1_000)
        scope.cancel()
    }

    /** Your own devices (same Stremio account) keep separate downloads; other people still get shares. */
    @Test fun sameAccountDevicesDontShareDownloads() {
        val phone = Groups(TestPlatform("phone")) { "Me@Example.com" }
        val laptop = Groups(TestPlatform("laptop")) { "me@example.com " }
        val friend = Groups(TestPlatform("friend")) { "friend@example.com" }
        phone.start(); laptop.start(); friend.start()
        val g = kotlinx.coroutines.runBlocking { phone.create("my-devices", "correct horse battery", "Mine") }.let { (it as? Groups.Access.Ok ?: error("$it")).group }
        assertTrue(kotlinx.coroutines.runBlocking { laptop.join("my-devices", "correct horse battery") } is Groups.Access.Ok)
        assertTrue(kotlinx.coroutines.runBlocking { friend.join("my-devices", "correct horse battery") } is Groups.Access.Ok)
        waitFor { (phone.live.value[g.id]?.members?.size ?: 0) == 3 && laptop.live.value[g.id]?.members?.size == 3 }

        val stream = StreamItem("Torrentio", "1080p", "", "0123456789abcdef0123456789abcdef01234567", 0, null, emptyList(), "m.mkv")
        phone.shareDownload(g.id, stream, DownloadMeta("Film", null, "movie", "tt9", "tt9", "Film"))
        waitFor { laptop.live.value[g.id]?.downloads?.size == 1 && friend.live.value[g.id]?.downloads?.size == 1 }
        assertTrue("laptop is the same account", laptop.fromMyOtherDevice(laptop.live.value[g.id]!!.downloads.single()))
        assertTrue("the friend still gets it", !friend.fromMyOtherDevice(friend.live.value[g.id]!!.downloads.single()))
        assertTrue("the phone's own share", !phone.fromMyOtherDevice(phone.live.value[g.id]!!.downloads.single()))
        val laptopSeesPhone = laptop.live.value[g.id]!!.members.single { it.id == phone.myId }
        assertTrue(laptop.isMyOtherDevice(laptopSeesPhone))
        assertTrue(!friend.isMyOtherDevice(friend.live.value[g.id]!!.members.single { it.id == phone.myId }))
    }
}

/** A player that just advances a clock while "playing". */
class FakePlayer : PartyPlayer {
    @Volatile var playing = false
    @Volatile private var base = 0L
    @Volatile private var since = System.currentTimeMillis()
    @Volatile private var rate = 1f
    val pos: Long get() = if (playing) base + ((System.currentTimeMillis() - since) * rate).toLong() else base
    override fun positionMs() = pos
    override fun isPlaying() = playing
    @Volatile var buffering = false
    override fun isBuffering() = buffering
    @Volatile var loaded = true
    override fun isLoaded() = loaded
    override fun play() { if (!playing) { since = System.currentTimeMillis(); playing = true } }
    override fun pause() { base = pos; playing = false }
    override fun seekTo(ms: Long) { base = ms; since = System.currentTimeMillis() }
    override fun setRate(rate: Float) { base = pos; since = System.currentTimeMillis(); this.rate = rate }
}

/** Runs a [PartySession] against a second [Groups] instance (as if on another device). */
class GuestSession(private val groups: Groups, ref: PartyRef, player: PartyPlayer, scope: CoroutineScope) {
    private val session = PartySession(ref, player, scope, groups)
    fun start() = session.start()
}

open class TestPlatform(name: String) : Platform {
    private val root = Files.createTempDirectory("ks-$name").toFile()
    override val filesDir = File(root, "files").apply { mkdirs() }
    override val cacheDir = File(root, "cache").apply { mkdirs() }
    override val appVersion = "test"
    private val stores = mutableMapOf<String, MemPrefs>()
    override fun prefs(name: String): Prefs = stores.getOrPut(name) { MemPrefs() }
    override fun toast(message: String, long: Boolean) { println("toast: $message") }
    override fun openUrl(url: String) {}
    override fun shareText(title: String, text: String) {}
    override fun isOnline() = true
    override fun isUnmetered() = true
    override val downloadsDir = File(root, "dl").apply { mkdirs() }
    override fun startDownloads() {}
}

class MemPrefs : Prefs {
    private val m = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun getString(key: String, def: String?) = m[key] as String? ?: def
    override fun getInt(key: String, def: Int) = m[key] as Int? ?: def
    override fun getLong(key: String, def: Long) = m[key] as Long? ?: def
    override fun getBoolean(key: String, def: Boolean) = m[key] as Boolean? ?: def
    @Suppress("UNCHECKED_CAST") override fun getStringSet(key: String, def: Set<String>?) = m[key] as Set<String>? ?: def
    override fun contains(key: String) = m.containsKey(key)
    override fun all(): Map<String, Any?> = m.toMap()
    override fun edit(): Prefs.Editor = object : Prefs.Editor {
        val ops = mutableListOf<() -> Unit>()
        override fun putString(key: String, value: String?) = apply { ops += { if (value == null) m.remove(key) else m[key] = value } }
        override fun putInt(key: String, value: Int) = apply { ops += { m[key] = value } }
        override fun putLong(key: String, value: Long) = apply { ops += { m[key] = value } }
        override fun putBoolean(key: String, value: Boolean) = apply { ops += { m[key] = value } }
        override fun putStringSet(key: String, value: Set<String>) = apply { ops += { m[key] = value } }
        override fun remove(key: String) = apply { ops += { m.remove(key) } }
        override fun clear() = apply { ops += { m.clear() } }
        override fun apply() { ops.forEach { it() } }
        override fun commit(): Boolean { apply(); return true }
    }
}

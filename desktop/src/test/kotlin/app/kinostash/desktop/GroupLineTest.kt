package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.groups.GroupLive
import app.kinostash.android.groups.Groups
import app.kinostash.android.groups.Member
import app.kinostash.android.groups.Party
import app.kinostash.android.groups.PartyRef
import app.kinostash.android.groups.PartySession
import app.kinostash.android.groups.RelayClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/** What a group's connection does when it lags, gets stuck, breaks off or dies: nothing that was said is lost without anyone noticing. */
class GroupLineTest {
    companion object {
        private const val PORT = 18803
        private var relay: Process? = null
        @BeforeClass @JvmStatic fun startRelay() {
            relay = realRelay(PORT); assumeTrue("needs Node and relay/node_modules", relay != null)
            Core.init(TestPlatform("line")); Core.settings.relayUrl = "http://127.0.0.1:$PORT"; OfflineDownloads.init()
        }
        @AfterClass @JvmStatic fun stop() { relay?.destroy() }
    }

    private val lines = ArrayList<FlakyLine>(); private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun close() { scope.cancel(); lines.forEach { it.close() } }

    private class Friend(val groups: Groups, val line: FlakyLine)
    private fun friend(name: String) = FlakyLine(PORT).let { l -> lines += l; Friend(Groups(TestPlatform("line-$name"), relay = { "http://127.0.0.1:${l.port}" }).also { it.myName = name; it.start() }, l) }
    private fun together(name: String, vararg f: Friend): String {
        val g = (runBlocking { f[0].groups.create(name, "correct horse battery", name) } as Groups.Access.Ok).group.id
        f.drop(1).forEach { assertTrue(runBlocking { it.groups.join(name, "correct horse battery") } is Groups.Access.Ok) }
        until("everyone's there") { f.all { it.groups.live.value[g]?.members?.size == f.size } }
        return g
    }
    private fun until(what: String, ms: Long = 8_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); Thread.sleep(30) } }

    private val stream = StreamItem("T", "1080p", "", "ab".repeat(20), 0, null, emptyList(), "m.mkv")
    private fun Friend.party(id: String, playing: Boolean = true) = Party(id, groups.myId, groups.myName, "Film", "movie", "tt1", "tt1", "Film", null, null, stream, playing, 60_000, groups.relayNow(), 1f, true)

    /** The relay takes thirty messages a second and drops the rest without a word. */
    @Test fun aLongSeasonSharedAtOnceArrives() {
        val a = friend("Ann"); val b = friend("Ben"); val g = together("season-club", a, b)
        repeat(95) { n -> a.groups.shareDownload(g, stream.copy(fileIdx = n), DownloadMeta("Show · S1E$n", null, "series", "tt7", "tt7:1:$n", "Show", 1, n, "Part $n")) }
        until("all 95 episodes are there", 25_000) { b.groups.live.value[g]?.downloads?.size == 95 }
    }

    /** The connection died, and nothing says so: a pause gets through all the same, on a new one. */
    @Test fun aPauseOnADeadConnection() {
        val a = friend("Ann"); val b = friend("Ben"); val g = together("dead-line", a, b)
        val anns = FakePlayer().apply { seekTo(60_000); play() }; val bens = FakePlayer()
        a.groups.putParty(g, a.party("p"))
        PartySession(PartyRef(g, "p", true), anns, scope, a.groups).start()
        until("the party is known") { b.groups.live.value[g]?.party != null }
        PartySession(PartyRef(g, "p", false), bens, scope, b.groups).start()
        until("both play") { bens.playing && anns.playing }
        Thread.sleep(1_000)
        a.line.die(); anns.pause(); val at = System.currentTimeMillis()
        until("Ben's film pauses, too", 9_000) { !bens.playing }
        println("RESULT paused after ${System.currentTimeMillis() - at} ms on a dead connection")
        assertTrue("and Ann's isn't started again", !anns.playing)
    }

    /** Pressed while there was no connection for a long time: the others have gone on, and that counts. */
    @Test fun aPauseFromLongAgo() {
        val a = friend("Ann"); val b = friend("Ben"); val g = together("long-ago", a, b)
        a.groups.putParty(g, a.party("p")); until("the party is known") { b.groups.live.value[g]?.party != null }
        a.line.cut(12_500); Thread.sleep(300)
        a.groups.putParty(g, a.party("p", playing = false).copy(rev = 1, act = "ann 1"))
        b.groups.putParty(g, b.party("p").copy(rev = 1, act = "ben 1", hostName = "Ben"))
        until("Ann is back", 20_000) { a.groups.live.value[g]?.let { it.connected && it.party?.act == "ben 1" } == true }
        Thread.sleep(1_500)
        assertEquals("ben 1", b.groups.live.value[g]?.party?.act)
        // What isn't about this very moment gets there, however long it took.
        a.line.cut(1_500); Thread.sleep(200); a.groups.addToWatchlist(g, "movie", "tt55", "Later", null)
        until("the title is on the list", 12_000) { b.groups.live.value[g]?.watchlist?.any { it.metaId == "tt55" } == true }
    }

    /** A party whose host's app was closed in the middle of it doesn't stay in the group for good. */
    @Test fun aPartyLeftBehind() {
        val a = friend("Ann"); val b = friend("Ben"); val g = together("left-behind", a, b)
        a.groups.putParty(g, a.party("left")); until("the party is known") { b.groups.live.value[g]?.party != null }
        // Ben sees it while Ann's app was heard of lately.
        val now = b.groups.relayNow(); val live = b.groups.live.value[g]!!
        assertNotNull(live.partyOn(now)); assertNull(live.partyOn(now + 7 * 60_000))
        assertNull("its host has left the group", GroupLive(connected = true, members = listOf(Member("someone", "Cy", now, "")), party = live.party).partyOn(now))
        // Ann's app is open again, without a player in that party: it's over.
        a.groups.clearLeftParties(afterMs = 0)
        until("the party is gone") { b.groups.live.value[g]?.party == null }
        // Not while others are still in it (one of them takes over).
        a.groups.putParty(g, a.party("q")); until("the next one is known") { b.groups.live.value[g]?.party?.id == "q" }
        a.groups.clearLeftParties(afterMs = 1_500)
        repeat(5) { b.groups.send(g, "here"); Thread.sleep(500) }
        a.groups.clearLeftParties(afterMs = 1_500); Thread.sleep(700)
        assertEquals("q", b.groups.live.value[g]?.party?.id)
        Thread.sleep(1_000); a.groups.clearLeftParties(afterMs = 1_500)
        until("nobody's left in it") { b.groups.live.value[g]?.party == null }
    }

    /** One message that takes seconds to get here doesn't shift where everyone is. */
    @Test fun theRelaysClock() {
        var here = 50_000L; val clock = RelayClock { here }
        val there = { here + 1_000_000 }
        fun arrives(lag: Long) { val said = there(); here += lag; clock.heard(said) }
        assertTrue("before anything is known: this device's", kotlin.math.abs(clock.now() - System.currentTimeMillis()) < 1_000)
        arrives(900); assertEquals(there() - 900, clock.now())
        arrives(80); assertEquals(there() - 80, clock.now())
        arrives(4_000); assertEquals(there() - 80, clock.now())
        repeat(200) { here += 1_000; arrives(300) }; assertEquals(there() - 80, clock.now())
        // The quickest was minutes ago: by then the clocks may have drifted apart.
        repeat(400) { here += 1_000; arrives(300) }; assertEquals(there() - 300, clock.now())
    }
}

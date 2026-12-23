package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.groups.Groups
import app.kinostash.android.groups.Party
import app.kinostash.android.groups.PartyPlayer
import app.kinostash.android.groups.PartyRef
import app.kinostash.android.groups.PartySession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.random.Random

/** Three people watch together, and everything happens that happens to people: in the end they're at the same moment again. */
class PartyStressTest {
    companion object {
        private var relay: Process? = null
        private const val PORT = 18801
        @BeforeClass @JvmStatic fun startRelay() {
            relay = realRelay(PORT); assumeTrue("needs Node and relay/node_modules", relay != null)
            Core.init(TestPlatform("stress")); Core.settings.relayUrl = "http://127.0.0.1:$PORT"; OfflineDownloads.init()
        }
        @AfterClass @JvmStatic fun stop() { relay?.destroy() }
    }

    /** A player as the party sees one: where it is, what it's meant to do, and that it needs a moment after a jump. */
    private class Real(private val rnd: Random, val log: (String) -> Unit) : PartyPlayer {
        private var base = 0L; private var last = System.currentTimeMillis(); private var rate = 1f
        private var wants = false; private var loading = 0L; private var stuck = false; private var away = false
        val seeks = CopyOnWriteArrayList<Pair<Long, Long>>()
        @Synchronized private fun now(): Long {
            val t = System.currentTimeMillis(); val from = maxOf(last, loading)
            if (wants && !stuck && !away && t > from) base += ((t - from) * rate).toLong()
            last = t; return t
        }
        @Synchronized override fun positionMs(): Long { now(); return base }
        @Synchronized override fun isPlaying() = wants
        @Synchronized override fun isBuffering() = stuck || System.currentTimeMillis() < loading
        override fun isLoaded() = true
        @Synchronized override fun isAway() = away
        @Synchronized override fun play() { now(); wants = true }
        @Synchronized override fun pause() { now(); wants = false }
        @Synchronized override fun setRate(rate: Float) { now(); this.rate = rate }
        @Synchronized private fun jump(ms: Long) { loading = now() + rnd.nextLong(150, 1_200); base = ms.coerceAtLeast(0) }
        override fun seekTo(ms: Long) { seeks += System.currentTimeMillis() to ms; log("  taken to ${ms / 1000.0} from ${positionMs() / 1000.0}"); jump(ms) }
        // What its own person does.
        fun toggle() { if (isPlaying()) pause() else play() }
        fun jumpTo(ms: Long) = jump(ms)
        @Synchronized fun stall(on: Boolean) { now(); stuck = on }
        /** Off to another app: the player pauses. */
        @Synchronized fun leave(on: Boolean) { now(); away = on; if (on) wants = false }
    }

    private inner class Person(val name: String, val line: FlakyLine, val groups: Groups, val rnd: Random, val scope: CoroutineScope, val say: (String) -> Unit) {
        lateinit var player: Real
        var session: PartySession? = null
        private var mine: CoroutineScope? = null
        fun join(groupId: String, party: String, host: Boolean, at: Long, playing: Boolean) {
            player = Real(rnd) { say("$name$it") }; if (at > 0) player.jumpTo(at); if (playing) player.play()
            mine = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            session = PartySession(PartyRef(groupId, party, host), player, mine!!, groups, holdMs = 5_000, goneMs = 6_000).also { it.start() }
        }
        fun goAway() { session?.stop(); session = null; mine?.cancel() }
        fun jump(to: Long) { player.jumpTo(to); session!!.jumped(to) }
        /** The app is closed by the system, or the battery is empty: not a word to anyone. */
        fun vanish() { mine?.cancel(); session = null }
    }

    private fun episode(seed: Int): String? {
        val rnd = Random(seed); val t0 = System.currentTimeMillis(); val log = CopyOnWriteArrayList<String>()
        val say = { s: String -> log += "%6.1f %s".format((System.currentTimeMillis() - t0) / 1000.0, s); Unit }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val people = listOf("Ann", "Ben", "Cy").map { n -> val line = FlakyLine(PORT); Person(n, line, Groups(TestPlatform("p$seed$n"), relay = { "http://127.0.0.1:${line.port}" }).also { it.myName = n; it.start() }, Random(rnd.nextInt()), scope, say) }
        fun wait(what: String, ms: Long = 10_000, ok: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (!ok()) { if (System.currentTimeMillis() > end) { say("never: $what"); return false }; Thread.sleep(40) }; return true }
        try {
            val handle = "stress-$seed-${System.nanoTime() % 100_000}"
            val g = (runBlocking { people[0].groups.create(handle, "correct horse battery", "Stress") } as Groups.Access.Ok).group
            people.drop(1).forEach { p -> check(runBlocking { p.groups.join(handle, "correct horse battery") } is Groups.Access.Ok) }
            if (!wait("everyone's in the group") { people.all { (it.groups.live.value[g.id]?.members?.size ?: 0) == 3 } }) return "never together\n" + log.joinToString("\n")
            val a = people[0].groups; val stream = StreamItem("T", "1080p", "", "ab".repeat(20), 0, null, emptyList(), "m.mkv")
            a.putParty(g.id, Party("p$seed", a.myId, a.myName, "Film", "movie", "tt1", "tt1", "Film", null, null, stream, true, 600_000, a.relayNow(), 1f, true))
            people[0].join(g.id, "p$seed", true, 600_000, true)
            if (!wait("the party is known") { people.all { it.groups.live.value[g.id]?.party != null } }) return "no party\n" + log.joinToString("\n")
            people.drop(1).forEach { it.join(g.id, "p$seed", false, 0, false) }
            fun party() = people.firstNotNullOfOrNull { it.groups.live.value[g.id]?.party }
            fun here() = people.filter { it.session != null }
            fun state() = here().joinToString { "${it.name} ${it.player.positionMs() / 1000.0}${if (it.player.isPlaying()) ">" else "|"}${if (it.player.isBuffering()) "~" else ""}${it.session!!.status.value?.let { s -> " \"$s\"" } ?: ""}" } + " / party ${party()?.let { "${it.expectedAt(people[0].groups.relayNow()) / 1000.0}${if (it.playing) ">" else "|"} ${it.hostName} ${it.holdFor ?: ""}" }}"
            Thread.sleep(3_000); say("start: ${state()}")
            var behind = 0L // (whoever pauses may be a little behind the others: it's paused where they are)
            var playing = true; var from = 600_000L; var since = System.currentTimeMillis() - 3_500
            // (Two who do something in the same second both get what they want, one way or the other: which way is anyone's guess.)
            fun calm() = System.currentTimeMillis() - since > 1_500
            val off = HashMap<String, Long>() // whose connection isn't right, until when
            val busy = HashMap<String, Long>() // who is stuck or away, until when
            repeat(rnd.nextInt(5, 12)) {
                people.forEach { p -> busy[p.name]?.takeIf { it < System.currentTimeMillis() }?.let { _ -> busy.remove(p.name); if (p.session != null) { p.player.stall(false); if (p.player.isAway()) p.player.leave(false) }; say("${p.name} is fine again") } }
                val p = people[rnd.nextInt(3)]; val free = p.session != null && p.name !in busy && (off[p.name] ?: 0) < System.currentTimeMillis()
                when (rnd.nextInt(15)) {
                    // The connection: only for a while, and not of someone who has just done something.
                    12, 13, 14 -> if (free && calm()) { val ms = rnd.nextLong(300, 6_000); val how = rnd.nextInt(3); say("${p.name}'s connection ${listOf("is stuck", "is cut", "dies")[how]} for ${ms / 1000.0}"); when (how) { 0 -> p.line.stick(ms); 1 -> p.line.cut(ms); 2 -> { p.line.die(); p.line.stick(ms) } }; off[p.name] = System.currentTimeMillis() + ms + 9_000 }
                    0, 1 -> if (free && calm() && p.session!!.status.value == null && !p.player.isBuffering()) { p.player.toggle(); playing = p.player.isPlaying(); from = p.player.positionMs(); behind = maxOf(0, (party()?.expectedAt(p.groups.relayNow()) ?: 0) - from); since = System.currentTimeMillis(); say("${p.name} ${if (playing) "plays" else "pauses"} at ${from / 1000.0}") }
                    2, 3 -> if (free && calm() && !p.player.isBuffering()) { val to = (p.player.positionMs() + rnd.nextLong(-400_000, 600_000)).coerceAtLeast(5_000); say("${p.name} jumps to ${to / 1000.0}"); p.jump(to); from = to; behind = 0; since = System.currentTimeMillis() }
                    4, 5, 6 -> if (free) { val ms = rnd.nextLong(300, 9_000); p.player.stall(true); busy[p.name] = System.currentTimeMillis() + ms; say("${p.name} stalls for ${ms / 1000.0}") }
                    7 -> if (free) { val ms = rnd.nextLong(1_000, 6_000); p.player.leave(true); busy[p.name] = System.currentTimeMillis() + ms; say("${p.name} is in another app for ${ms / 1000.0}") }
                    8 -> if (free && here().size > 1) { p.goAway(); say("${p.name} leaves the party") }
                    10 -> if (free && here().size > 1) { p.vanish(); say("${p.name} vanishes") }
                    // "+10 s", several times in a row.
                    11 -> if (free && calm() && !p.player.isBuffering()) { val n = rnd.nextInt(2, 6); say("${p.name} goes on by ${n}0 s, step by step"); repeat(n) { p.jump(p.player.positionMs() + 10_000); from = p.player.positionMs(); behind = 0; since = System.currentTimeMillis(); Thread.sleep(rnd.nextLong(150, 700)) } }
                    9 -> people.firstOrNull { it.session == null }?.let { say("${it.name} comes back"); busy.remove(it.name); it.join(g.id, "p$seed", false, 0, false) }
                }
                Thread.sleep(rnd.nextLong(200, 2_600))
            }
            people.forEach { p -> if (busy.containsKey(p.name) && p.session != null) { p.player.stall(false); if (p.player.isAway()) p.player.leave(false) } }; say("quiet from here: ${state()}")
            Thread.sleep(16_000); say("in the end: ${state()}")
            val at = here().map { it.player.positionMs() }; val spread = at.max() - at.min(); val end = party()
            val wrong = ArrayList<String>()
            if (spread > 2_300) wrong += "they're ${spread / 1000.0} s apart"
            if (here().map { it.player.isPlaying() }.distinct().size > 1) wrong += "some play, some don't"
            if (here().any { it.session!!.status.value != null }) wrong += "still waiting"
            if (end == null) wrong += "the party is gone" else if (here().none { it.groups.myId == end.hostId }) wrong += "its host isn't here"
            val most = from + behind + if (playing) System.currentTimeMillis() - since else 0
            if (at.any { it < from - 3_000 || it > most + 4_000 }) wrong += "at ${at.map { it / 1000.0 }}, but it was last put at ${from / 1000.0} (so ${most / 1000.0} at most)"
            return if (wrong.isEmpty()) null else "seed $seed: ${wrong.joinToString("; ")}\n" + log.joinToString("\n")
        } finally { people.forEach { it.goAway() }; scope.cancel(); people.forEach { p -> p.groups.groups.value.forEach { p.groups.leave(it.id) } }; Thread.sleep(700); people.forEach { it.line.close() } }
    }

    @Test fun anythingThatHappensToPeople() {
        val seeds = System.getenv("KS_SEEDS")?.split(',')?.map { it.toInt() } ?: listOf(1, 2, 3, 4)
        val bad = CopyOnWriteArrayList<String>()
        seeds.chunked(24).forEach { some -> some.map { s -> Thread { runCatching { episode(s) }.getOrElse { "seed $s: $it" }?.let { bad += it } }.apply { start() } }.forEach { it.join() } }
        println("RESULT ${bad.size} of ${seeds.size} went wrong"); bad.forEach { println("BAD $it\n") }
        assertTrue("${bad.size} of ${seeds.size}: ${bad.firstOrNull()}", bad.isEmpty())
    }
}

package app.kinostash.desktop

import app.kinostash.android.groups.GroupEvent
import app.kinostash.android.groups.GroupLive
import app.kinostash.android.groups.Party
import app.kinostash.android.groups.PartyLine
import app.kinostash.android.groups.PartyPlayer
import app.kinostash.android.groups.PartyRef
import app.kinostash.android.groups.PartySession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.random.Random

/**
 * Watch parties on a clock of their own, thousands of them in a few seconds: people play, pause, jump, leave and
 * come back, their films stall, their connections lag, break off or die without a word. Once it's quiet again
 * everyone who can be is at the same moment.
 */
class PartySimulationTest {
    /** One thing after the other, in the order of its time. */
    private class World(val rnd: Random) {
        var now = 5_000_000L
        private var n = 0L
        private val todo = PriorityQueue<Triple<Long, Long, () -> Unit>>(compareBy({ it.first }, { it.second }))
        fun at(time: Long, what: () -> Unit) { todo += Triple(maxOf(time, now), n++, what) }
        fun after(ms: Long, what: () -> Unit) = at(now + ms, what)
        fun every(ms: Long, first: Long, whilst: () -> Boolean, what: () -> Unit) { after(first) { if (whilst()) { what(); every(ms, ms, whilst, what) } } }
        fun run(ms: Long) { val end = now + ms; while (todo.isNotEmpty() && todo.peek().first <= end) { val t = todo.poll(); now = t.first; t.third() }; now = end }
        var log: MutableList<String>? = null
        val began = now
        fun say(s: () -> String) { log?.add("%7.1f %s".format((now - began) / 1000.0, s())) }
    }

    /** How a film behaves: the phone's player is where it's sent at once, VLC says for a moment where it was, some copies jump only to certain places or not at all. */
    private class Film(val w: World, val name: String, val kind: Kind, private val slow: Boolean) : PartyPlayer {
        class Kind(val answersAfter: Long = 0, val lands: Long = 0, val jumps: Boolean = true, val live: Boolean = false, val restarts: Boolean = false)
        private var base = 0L; private var last = w.now; private var rate = 1f
        var wants = false; private var stuckUntil = 0L; private var openAt = 0L; private var away = false
        private var next: Pair<Long, Long>? = null // where it has been sent, and when it answers
        private var loadingUntil = 0L
        /** Sent somewhere by the party: when, and where to. (While it's paused a jump may still end up playing: it was only waiting for someone.) */
        val taken = ArrayList<Pair<Long, Long>>()
        private fun load() = if (slow) w.rnd.nextLong(1_500, 7_000) else w.rnd.nextLong(50, 1_400)
        private fun move(until: Long) {
            val from = maxOf(last, loadingUntil, stuckUntil, openAt)
            if (wants && !away && until > from) base += ((until - from) * rate).toLong()
            last = maxOf(last, until)
        }
        private fun up() { next?.let { (to, at) -> if (at <= w.now) { move(at); base = to; next = null; loadingUntil = at + load() } }; move(w.now) }
        override fun positionMs(): Long { up(); return base }
        override fun isPlaying() = wants
        override fun isBuffering(): Boolean { up(); return w.now < loadingUntil || w.now < stuckUntil }
        override fun isLoaded() = w.now >= openAt
        override fun isAway() = away
        override fun isLive() = kind.live
        override fun play() { up(); wants = true }
        override fun pause() { up(); wants = false }
        override fun setRate(rate: Float) { up(); this.rate = rate }
        private fun jump(ms: Long) { up(); if (kind.restarts) next = 0L to w.now + kind.answersAfter else if (kind.jumps && !kind.live) next = (if (kind.lands > 0) ms - ms % kind.lands else ms).coerceAtLeast(0) to w.now + kind.answersAfter; up() }
        override fun seekTo(ms: Long) { taken += w.now to ms; w.say { "$name is taken to ${ms / 1000.0} from ${positionMs() / 1000.0}" }; jump(ms) }
        // What its own person and the world do to it.
        fun by(ms: Long) = jump(ms)
        fun stall(ms: Long) { up(); stuckUntil = maxOf(stuckUntil, w.now + ms) }
        fun open(ms: Long, at: Long) { up(); base = at; openAt = w.now + ms; next = null; loadingUntil = openAt }
        fun leave(on: Boolean) { up(); away = on; if (on) wants = false }
    }

    /** The relay: keeps the party and passes on what's said, to everyone who's connected, in one order. */
    private class Relay(val w: World) {
        var party: Party? = null
        val lines = ArrayList<Line>()
        var ended = false
        fun put(p: Party?) { party = p; if (p == null) ended = true; lines.forEach { it.arrives { it.know(p) } } }
        fun say(from: Line, type: String, data: JSONObject) = lines.forEach { l -> if (l !== from) l.arrives { l.session?.heard(GroupEvent("g", type, from.myId, from.myName, data, w.now)) } }
    }

    /** One person's connection, as the app keeps it: what the relay stores is sent until it comes back, for ten seconds. */
    private class Line(val w: World, val relay: Relay, override val myId: String, override val myName: String) : PartyLine {
        override val live = MutableStateFlow(mapOf("g" to GroupLive(connected = false)))
        override val events = MutableSharedFlow<GroupEvent>()
        /** Whether the one who's in it now has seen the party. */
        var knew = false
        var session: PartySession? = null; set(v) { field = v; knew = v != null && live.value.getValue("g").party != null }
        private var alive = false; private var turn = 0
        /** The network lets nothing through until then. */
        var cutUntil = 0L
        private var lastUp = 0L; private var lastDown = 0L
        private var letter: Pair<Party?, Long>? = null
        /** What was said while there was no connection: worth sending for ten seconds. */
        private val words = ArrayList<Triple<String, JSONObject, Long>>()
        private val off = -w.rnd.nextLong(20, 250) // how well it knows the relay's clock
        private fun lag() = if (w.rnd.nextInt(40) == 0) w.rnd.nextLong(500, 4_000) else w.rnd.nextLong(15, 250)
        override fun relayNow() = w.now + off
        // (While the network is gone nothing's lost on a connection that lives on: it all comes later, in its order.)
        fun arrives(what: () -> Unit) { val t = turn; if (!alive || dead) return; lastDown = maxOf(lastDown, cutUntil, w.now) + if (lastDown > w.now) 0 else lag(); w.at(lastDown) { if (t == turn && !dead) what() } }
        private fun goes(what: () -> Unit) { val t = turn; if (!alive || dead) return; lastUp = maxOf(lastUp, cutUntil, w.now) + if (lastUp > w.now) 0 else lag(); w.at(lastUp) { if (t == turn && !dead) what() } }
        /** Nothing goes through this connection any more, ever. */
        var dead = false; private set
        fun know(p: Party?) {
            p?.let { session?.heard(GroupEvent("g", "party", "", "", NOTHING, w.now, it)) }
            if (p != null && session != null) knew = true
            live.value = mapOf("g" to GroupLive(connected = true, party = p)); letter?.let { if (it.first == p) letter = null } }
        fun connect() {
            val t = ++turn; alive = false; live.value = mapOf("g" to live.value.getValue("g").copy(connected = false))
            w.after(w.rnd.nextLong(100, 900)) {
                if (t != turn) return@after
                if (w.now < cutUntil) { w.after(2_000) { if (t == turn) connect() }; return@after }
                alive = true; dead = false; lastUp = w.now; lastDown = w.now
                relay.party.let { p ->
                    arrives {
                        know(p); letter?.let { (mine, until) -> if (w.now > until || mine != null && p != null && mine.rev <= p.rev) letter = null else post() }
                        words.filter { it.third > w.now }.forEach { (type, data) -> goes { relay.say(this, type, data) } }; words.clear()
                    }
                }
            }
        }
        /** The connection breaks off: noticed at once, or only once something doesn't come back (or by a ping), or it's stuck for a while and lives on. */
        fun cut(ms: Long, how: Int) {
            cutUntil = w.now + ms; val t = turn
            w.say { "$myName's connection is gone for ${ms / 1000.0}${listOf("", " (nothing says so)", " (just stuck)")[how]}" }
            when (how) { 0 -> connect(); 1 -> { dead = true; w.after(w.rnd.nextLong(6_000, 14_000)) { if (t == turn) connect() } } }
        }
        private fun post() {
            val (p, _) = letter ?: return; val t = turn
            goes { relay.put(p) }
            w.after(4_000) { if (t == turn && letter != null && letter?.first == p) connect() }
        }
        override fun send(groupId: String, type: String, data: JSONObject) { if (alive) goes { relay.say(this, type, data) } else words += Triple(type, data, w.now + 10_000) }
        override fun putParty(groupId: String, p: Party) { letter = p to w.now + 10_000; w.say { "$myName says ${show(p)}" }; if (alive) post() }
        override fun endParty(groupId: String) { letter = null; w.say { "$myName ends it" }; goes { relay.put(null) } }
        override fun platformToast(text: String) {}
        private fun show(p: Party) = "${p.positionMs / 1000.0}${if (p.playing) ">" else "|"} #${p.rev}${if (p.auto) " by itself" else ""}${p.holdFor?.let { " (waiting for $it)" } ?: ""}${if (p.lobby) " (ready check)" else ""} host ${p.hostName}"
    }

    private companion object { val NOTHING = JSONObject() }

    private class Person(val w: World, val relay: Relay, val name: String, val kind: Film.Kind, val slow: Boolean) {
        val line = Line(w, relay, name.lowercase(), name).also { relay.lines += it; it.connect() }
        lateinit var film: Film
        var here = false; private var visit = 0
        var busyUntil = 0L
        val session get() = line.session!!
        fun join(at: Long, playing: Boolean, opens: Long) {
            film = Film(w, name, kind, slow).also { it.open(opens, at); if (playing) it.play() }
            val s = PartySession(PartyRef("g", "p", false), film, CoroutineScope(Dispatchers.Unconfined), line, clock = { w.now }); line.session = s
            here = true; val v = ++visit
            line.send("g", "join", JSONObject())
            w.every(400, w.rnd.nextLong(1, 400), { here && v == visit }) { s.tick() }
            w.every(15_000, 15_000, { here && v == visit }) { s.here() }
        }
        fun leave() { session.stop(); line.session = null; here = false }
        fun vanish() { line.session = null; here = false }
        fun jump(to: Long) { film.by(to); session.jumped(to) }
        /** Doing something of their own right now is fair: they see the film, and nothing's under way. */
        val calm get() = here && w.now > busyUntil && w.now > line.cutUntil && !line.dead && line.live.value.getValue("g").connected && film.isLoaded() && !film.isBuffering()
    }

    private class Result(val wrong: String?, val log: List<String>)

    /** One evening. [seed] decides everything in it. */
    private fun evening(seed: Int, log: Boolean, kinds: Random.() -> Film.Kind, slowOne: Boolean, hostOnly: Boolean, readyCheck: Boolean): Result {
        val rnd = Random(seed); val w = World(rnd); if (log) w.log = ArrayList()
        val relay = Relay(w); val people = listOf("Ann", "Ben", "Cy", "Di").take(rnd.nextInt(2, 5)).mapIndexed { i, n -> Person(w, relay, n, rnd.kinds(), slowOne && i == 1) }
        w.run(1_500)
        val length = 90 * 60_000L
        relay.put(Party("p", "ann", "Ann", "Film", "movie", "tt1", "tt1", "Film", null, null, null, !readyCheck, 600_000, w.now, 1f, !hostOnly, lobby = readyCheck))
        people[0].join(600_000, true, if (readyCheck) rnd.nextLong(0, 5_000) else 0)
        people.drop(1).forEach { p -> w.after(rnd.nextLong(100, 6_000)) { p.join(if (rnd.nextBoolean()) 0 else 600_000, true, rnd.nextLong(300, 6_000)) } }
        fun state() = people.filter { it.here }.joinToString { p -> "${p.name} ${p.film.positionMs() / 1000.0}${if (p.film.isPlaying()) ">" else "|"}${if (p.film.isBuffering()) "~" else ""}${p.session.status.value?.let { " \"$it\"" } ?: ""}" } + " / " + (relay.party?.let { "${it.expectedAt(w.now) / 1000.0}${if (it.playing) ">" else "|"} #${it.rev} ${it.hostName}${it.holdFor?.let { h -> " waiting for $h" } ?: ""}" } ?: "no party")
        // (Things happen during the ready check, too.)
        w.run(if (readyCheck) rnd.nextLong(500, 60_000) else 15_000); w.say { "everyone's here: ${state()}" }

        /** Whether it's theirs to do. (Else it's done all the same, and their film goes back to the others.) */
        fun may(p: Person) = !hostOnly || relay.party?.hostId == p.line.myId && p.session.isHost
        /** (Just about to be the host: that may count or not.) */
        fun nearly(p: Person) = hostOnly && !may(p) && (relay.party?.hostId == p.line.myId || people.none { it.here && relay.party?.hostId == it.line.myId })
        // What was last done by hand: where the film was put, when, and whether it plays.
        // (Whoever pauses may be a little behind the others at that moment: it's paused where they are.)
        var from = -1L; var upTo = -1L; var since = 0L; var playing = true; var by = ""
        fun did(p: Person, what: String, to: Long, plays: Boolean, jump: Boolean = true) {
            if (!may(p)) { w.say { "${p.name} $what, which only the host may" }; if (nearly(p)) { from = -1; since = w.now }; return }
            w.say { "${p.name} $what" }; from = to - p.kind.lands; upTo = to; since = w.now; playing = plays; by = p.name
            if (!jump) relay.party?.expectedAt(w.now)?.let { from = minOf(to, it); upTo = maxOf(to, it) }
        }
        fun quiet() = w.now - since > 5_000 && relay.party?.let { !it.lobby && w.now > it.at + 1_000 } == true
        /** Gone right after doing something: it may not have got through. */
        fun lost(p: Person) { if (p.name == by && w.now - since < 13_000) from = -1 }
        repeat(rnd.nextInt(4, 26)) {
            val p = people[rnd.nextInt(people.size)]
            when (rnd.nextInt(17)) {
                0, 1, 2 -> if (p.calm && quiet() && relay.party?.holdFor == null && p.film.isPlaying() == relay.party?.playing) { p.film.wants.let { on -> p.film.positionMs(); if (on) p.film.pause() else p.film.play() }; did(p, if (p.film.wants) "plays" else "pauses", p.film.positionMs(), p.film.wants, jump = false) }
                3, 4, 5 -> if (p.calm && quiet() && p.kind.jumps && !p.kind.live) { val to = (p.film.positionMs() + rnd.nextLong(-400_000, 600_000)).coerceIn(5_000, length); p.jump(to); did(p, "jumps to ${to / 1000.0}", to, true) }
                6 -> if (p.calm && quiet() && p.kind.jumps && !p.kind.live && p.kind.answersAfter == 0L) repeat(rnd.nextInt(2, 6)) { p.jump(p.film.positionMs() + 10_000); did(p, "goes on by 10 s", p.film.positionMs(), true); w.run(rnd.nextLong(150, 700)) }
                7, 8 -> if (p.here) { val ms = rnd.nextLong(200, 25_000); w.say { "${p.name}'s film stalls for ${ms / 1000.0}" }; p.film.stall(ms) }
                9 -> if (p.calm) { val ms = rnd.nextLong(1_000, 40_000); w.say { "${p.name} is in another app for ${ms / 1000.0}" }; p.busyUntil = w.now + ms; val f = p.film; val on = f.isPlaying(); p.busyUntil += 1_500; f.leave(true); w.after(ms) { f.leave(false) }; if (on && quiet()) did(p, "(which pauses it)", f.positionMs(), false, jump = false) else if (on) { from = -1; since = w.now } }
                10 -> if (p.here && people.count { it.here } > 1) { w.say { "${p.name} leaves" }; lost(p); p.leave() }
                11 -> if (p.here && people.count { it.here } > 1) { w.say { "${p.name} vanishes" }; lost(p); p.vanish() }
                12, 13 -> people.firstOrNull { !it.here }?.let { q -> if (relay.party != null) { w.say { "${q.name} comes back" }; q.busyUntil = 0; q.join(if (rnd.nextBoolean()) 0 else relay.party!!.expectedAt(w.now), true, rnd.nextLong(300, 6_000)) } }
                14 -> if (p.here) lost(p).also { p.line.cut(rnd.nextLong(500, 30_000), rnd.nextInt(3)) }
                16 -> relay.party?.takeIf { it.lobby }?.let { if (p.here && may(p) && !p.kind.live && p.kind.jumps && p.film.isLoaded() && !p.film.isBuffering()) { w.say { "${p.name} picks another start" }; p.jump(rnd.nextLong(5_000, 900_000)) } }
                15 -> if (p.calm) { w.say { "${p.name} changes to another copy" }; if (w.now - since < 1_500) lost(p); p.film.open(rnd.nextLong(500, 8_000), p.film.positionMs()); p.session.copyChanged() }
            }
            w.run(if (rnd.nextBoolean()) rnd.nextLong(100, 3_000) else rnd.nextLong(1_000, 20_000))
        }
        if (relay.ended) from = -1 // (it went on with someone who may not have heard the latest)
        // Everyone's troubles come to an end. (Gone without a word takes 45 seconds to notice, a dead connection up to 40.)
        w.say { "quiet from here: ${state()}" }
        if (System.getenv("KS_SEED") != null) repeat(11) {
            w.run(5_000); w.say { state() + people.filter { it.here }.joinToString("") { p -> "\n        ${p.name}: " + listOf("missed", "stayed", "landed", "landedOff", "trip", "rate", "sentAt", "settled").joinToString { f -> f + "=" + PartySession::class.java.getDeclaredField(f).apply { isAccessible = true }.get(p.session).let { v -> if (f == "sentAt") (v as Long) - w.began else v } } } }
        } else w.run(55_000)
        w.run(125_000); w.say { "in the end: ${state()}" }
        val before = people.filter { it.here }.sumOf { it.film.taken.size }; val rev = relay.party?.rev
        val here = people.filter { it.here }; val p = relay.party; val wrong = ArrayList<String>()
        if (here.any { it.film.isBuffering() || it.film.isAway() } && !slowOne) wrong += "someone's still busy: the test is wrong"
        if (p == null) { if (here.any { it.line.knew }) wrong += "the party is gone" } else {
            if (here.none { it.line.myId == p.hostId }) wrong += "its host isn't here"
            if (p.lobby) wrong += "it never started"
        }
        if (here.map { it.film.isPlaying() }.distinct().size > 1) wrong += "some play, some don't"
        val steady = here.filter { !it.slow }
        if (steady.any { it.session.status.value.let { s -> s != null && !s.startsWith("This copy") && !(slowOne && s.startsWith("Waiting")) } }) wrong += "still says ${steady.mapNotNull { it.session.status.value }}"
        val at = steady.filter { it.kind.jumps && !it.kind.live }.map { it.film.positionMs() }
        if (at.isNotEmpty()) {
            val spread = at.max() - at.min()
            val beside = steady.maxOf { it.kind.lands }
            if (spread > 2_300 + (if (p?.playing == false) beside else 0)) wrong += "they're ${spread / 1000.0} s apart"
            if (from >= 0) {
                val most = upTo + if (playing) w.now - since else 0
                if (at.any { it < from - 3_500 - beside || it > most + 5_000 }) wrong += "at ${at.map { it / 1000.0 }}, but $by last put it at ${from / 1000.0} (so ${most / 1000.0} at most)"
            }
        }
        // And it stays that way: nobody's taken anywhere, nobody says anything.
        w.run(60_000)
        if (!slowOne) {
            if (people.filter { it.here }.sumOf { it.film.taken.size } > before) wrong += "someone's still taken around in the quiet"
            if (relay.party?.rev != rev) wrong += "there's still something said in the quiet"
        }
        return Result(wrong.takeIf { it.isNotEmpty() }?.joinToString("; "), w.log.orEmpty())
    }

    private fun many(what: String, seeds: IntRange, slowOne: Boolean = false, hostOnly: Boolean = false, readyCheck: Boolean = false, kinds: Random.() -> Film.Kind) {
        val pick = System.getenv("KS_SEED")?.toIntOrNull(); val times = System.getenv("KS_PARTIES")?.toIntOrNull() ?: 1
        val bad = (pick?.let { listOf(it) } ?: (seeds.first..seeds.last * times).toList()).parallelStream().map { s -> s to runCatching { evening(s, false, kinds, slowOne, hostOnly, readyCheck).wrong }.getOrElse { "$it at ${it.stackTrace.firstOrNull { f -> "kinostash" in f.className }}" } }.filter { it.second != null }.toList()
        println("RESULT $what: ${bad.size} of ${seeds.count()} went wrong${if (times > 1) " ($times times as many)" else ""}")
        bad.groupBy { it.second!!.replace(Regex("[0-9.]+"), "#").take(60) }.entries.sortedByDescending { it.value.size }.take(8).forEach { println("  ${it.value.size} × ${it.key}   seeds ${it.value.take(6).map { b -> b.first }}") }
        bad.take(if (pick != null) 1 else 2).forEach { (s, why) -> println("BAD $what seed $s: $why\n" + runCatching { evening(s, true, kinds, slowOne, hostOnly, readyCheck).log.joinToString("\n") }.getOrElse { it.stackTraceToString().take(1500) } + "\n") }
        assertTrue("$what: ${bad.size} of ${seeds.count()} went wrong, first ${bad.firstOrNull()}", bad.isEmpty())
    }

    private fun Random.any() = when (nextInt(6)) {
        0, 1, 2 -> Film.Kind()
        3 -> Film.Kind(answersAfter = nextLong(200, 1_200))
        4 -> Film.Kind(answersAfter = nextLong(0, 900), lands = nextLong(2_000, 9_000))
        else -> Film.Kind(answersAfter = 400, lands = 1_000)
    }

    @Test fun playersThatGoWhereTheyAreSent() = many("good players", 1..3_000) { Film.Kind() }
    @Test fun playersOfAllSorts() = many("all sorts", 1..3_000) { any() }
    @Test fun oneThatCantJump() = many("one can't jump", 1..1_500) { if (nextInt(3) == 0) Film.Kind(jumps = false, restarts = nextBoolean(), answersAfter = nextLong(0, 900)) else any() }
    @Test fun liveChannels() = many("live", 1..500) { Film.Kind(live = true) }
    @Test fun onlyTheHostMay() = many("host only", 1..1_500, hostOnly = true) { any() }
    @Test fun startingWithAReadyCheck() = many("ready check", 1..1_500, readyCheck = true) { any() }
    @Test fun oneWithASlowConnection() = many("one's slow", 1..1_500, slowOne = true) { any() }
}

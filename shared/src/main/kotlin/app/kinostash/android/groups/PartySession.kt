package app.kinostash.android.groups

import app.kinostash.android.Core
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs

/** What a watch party needs of its group: the line to the others. */
interface PartyLine {
    val myId: String
    val myName: String
    val live: StateFlow<Map<String, GroupLive>>
    val events: SharedFlow<GroupEvent>
    /** The relay's clock, the same for everyone. */
    fun relayNow(): Long
    fun send(groupId: String, type: String, data: JSONObject = JSONObject())
    fun putParty(groupId: String, p: Party)
    fun endParty(groupId: String)
    fun platformToast(text: String)
    /** Is the connection still alive? Asked all the time in a party: one can die without a word, and nobody should be left behind for long. */
    fun check(groupId: String) {}
}

/**
 * Keeps one player in step with its group's party. What a person does (play, pause, jump) goes to
 * everyone, and the others follow: a big difference is fixed by jumping, a small one by playing a
 * little faster or slower until it's made up. While someone's film loads, the host's player lets
 * everyone wait for a moment.
 */
class PartySession(
    val ref: PartyRef, private val player: PartyPlayer, private val scope: CoroutineScope,
    private val groups: PartyLine = WatchParties.line ?: Core.groups,
    /** The longest everyone waits for one person's trouble. */
    private val holdMs: Long = 30_000,
    /** This long without a word from the host (who says something every 15 seconds): someone else takes over. */
    private val goneMs: Long = 45_000,
    /** (Not the time of day: that can be set while a film plays.) */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The party has gone on to the next episode: this player makes room for it. */
    private val onNext: () -> Unit = {},
) {
    private val me = groups.myId

    val chat = MutableStateFlow(WatchParties.talk?.takeIf { it.first == ref.after }?.second.orEmpty())
    val reactions = MutableStateFlow<List<Reaction>>(emptyList())
    private val _status = MutableStateFlow<String?>(null)
    /** "Waiting for Sam…" etc. */
    val status: StateFlow<String?> = _status
    val watching = MutableStateFlow(1)
    /** In the ready check: "2 of 3 ready" and who's still loading; null otherwise. */
    val lobby = MutableStateFlow<LobbyState?>(null)
    /** Seconds left before playback starts together; null when not counting down. */
    val countdown = MutableStateFlow<Int?>(null)

    data class LobbyState(val ready: Int, val total: Int, val waitingFor: List<String>)

    /** New chat messages / reactions since the chat panel was last open. */
    val unread = MutableStateFlow(0)
    fun markRead() { unread.value = 0 }

    private var job: Job? = null
    /** This player opens the next episode for everyone: here nothing more is said. */
    @Volatile internal var handedOver = false
    private var goneOn = false

    // --- the others ----------------------------------------------------------------------------

    /** Who's watching, and when they were last heard of. */
    private val present = mutableMapOf<String, Long>()
    /** Since when it would have heard from the others: not while it had no connection itself. */
    private var listening = clock()
    private val ready = mutableMapOf<String, Pair<String, Boolean>>() // member -> (name, ready)
    private var readySent: Boolean? = null
    private var lobbySince = 0L
    private val buffering = mutableMapOf<String, Pair<String, Long>>() // member -> (name, since)
    private var iBuffer = false
    private var iBufferSince = 0L
    private var lastHost: String? = null

    /** Those in trouble that the others have gone on without, until they're fine again for a while. */
    private val without = mutableMapOf<String, Long>()
    /** How long everyone would still wait for each: it's used up by waiting and comes back slowly, so one bad connection doesn't stop the film all evening. */
    private val patience = mutableMapOf<String, Long>()
    private val patient = holdMs * 3 / 2
    private var tickedAt = clock()
    private var heldSince = 0L

    // --- what was said last ----------------------------------------------------------------------

    /** What this player said last, until everyone knows it: the relay sends it back. */
    private var said: Party? = null
    private var saidAt = 0L
    /** The party as the relay had it then. */
    private var saidOver: Party? = null
    private val sayings = ArrayDeque<Party>()

    /**
     * What people have done to the party (play, pause, jump), in the order it became known here, and the party since
     * the last of it. Players say things by themselves too ("everyone waits for Sam"), at the same moment as a person
     * does something or long after, on a connection that was stuck: then they don't know what was done, and that
     * mustn't undo it.
     */
    private val acts = ArrayDeque<String>()
    private var latest: Party? = null
    private var oldSince = 0L
    private val righted = HashSet<String>()
    private var myActs = 0
    /** (Someone who comes back doesn't start counting where they left off.) */
    private val visit = java.util.UUID.randomUUID().toString().take(6)

    /** The party as it is, for this player. */
    @Volatile private var current: Party? = null
    private var endedAt = 0L
    private var offSince = 0L

    private fun theirs(): Party? = groups.live.value[ref.groupId]?.party?.takeIf { it.id == ref.partyId }

    private fun controller(p: Party) = p.hostId == me || p.everyone
    val isHost get() = (current ?: theirs())?.hostId == me

    /** Said by a player that didn't know what a person has done since. */
    private fun old(p: Party) = p.auto && (p.act ?: "") != acts.lastOrNull() && (p.act ?: "") in acts

    private fun remember(p: Party) {
        val act = p.act ?: ""
        if (act != acts.lastOrNull()) { acts.remove(act); acts.addLast(act); if (acts.size > 30) acts.removeFirst() }
        latest = p
    }
    private fun note(p: Party) { remember(p); oldSince = 0 }

    /** [auto]: this player says so by itself. */
    private fun publish(p: Party, auto: Boolean = false) =
        tell(if (auto) p.copy(rev = p.rev + 1, auto = true) else p.copy(rev = p.rev + 1, auto = false, act = "$me $visit ${++myActs}"))

    private fun tell(p: Party) {
        note(p)
        saidOver = theirs(); said = p; saidAt = clock(); current = p
        sayings.addLast(p); if (sayings.size > 8) sayings.removeFirst()
        groups.putParty(ref.groupId, p)
    }

    /** What's known by now of the party: by the relay, unless that's old news or something was just said here. */
    private fun listen(now: Long): Party? {
        val live = theirs()
        said?.let { mine ->
            val since = now - saidAt
            val news = live != saidOver && live !in sayings
            when {
                live == mine || live != null && news && !old(live) && (live.rev > mine.rev || live.rev == mine.rev && mine.auto && !live.auto) -> said = null
                news && since > 1_500 -> said = null
                // Didn't get through, and the others have gone on. (Without a connection there's nothing to go by but this.)
                since > STILL_MEANT_MS && offSince == 0L -> said = null
            }
        }
        if (said != null) return said
        if (live == null) return null
        if (!old(live)) { note(live); return live }
        // Put right by whoever did it, else by the host, else by the others.
        if (oldSince == 0L) oldSince = now
        val mine = latest ?: return live; val own = mine.act?.startsWith("$me $visit ") == true
        if (offSince == 0L && now - oldSince > when { own -> 800; live.hostId == me -> 2_400; else -> 4_000 }) {
            // (Someone else's only once: they may have done something since, and it isn't worth arguing about.)
            if (!own && !righted.add(mine.act ?: "")) { note(live); return live }
            val at = maxOf(mine.at, groups.relayNow())
            tell(mine.copy(positionMs = mine.expectedAt(at), at = at, rev = live.rev + 1, auto = !own, hostId = live.hostId, hostName = live.hostName))
        }
        return latest
    }

    // --- this player ---------------------------------------------------------------------------------

    /** Whether it was playing at the previous tick, to recognise that its person pressed play or pause. */
    private var prevPlaying: Boolean? = null
    /** This copy has been loaded and could play: until then there's no use sending it anywhere. */
    private var settled = false
    /** It has been watching with the others: nobody waits for someone who's only just coming in. */
    private var wasIn = false
    /** Where its person has jumped to, when that's still to be said (not each one of "+10 s, +10 s, +10 s"). */
    private var jumpTo: Long? = null
    private var jumpSaidAt = 0L
    @Volatile private var byHand: Long? = null
    @Volatile private var another = false
    private var toldAt = Long.MIN_VALUE / 2

    /**
     * Its person has jumped to [ms]. (Told, never guessed from where the film is: a copy that can't jump starts again at
     * 0:00 when it's sent somewhere, and nobody else wants to go there.)
     */
    fun jumped(ms: Long) { byHand = ms }

    /** Another copy of the film is being opened: what was known of the one before doesn't count any more. */
    fun copyChanged() { another = true }

    /** Where the party has sent this player, until it's there. */
    private class Trip(val from: Long, val to: Long, val at: Long)
    private var trip: Trip? = null
    private var sentAt = Long.MIN_VALUE / 2
    /** How far off it was once it had got there and loaded: jumping again wouldn't get it any nearer than that. */
    private var landedOff = 0L
    private var landed = true
    /** Times in a row that it was sent somewhere and was still off then: some copies land beside it, some connections take long. */
    private var missed = 0
    /** Times in a row that it didn't go there at all: not every copy can jump. */
    private var stayed = 0
    /** The party as this player followed it last, to tell when someone has moved it since. */
    private var followed: Party? = null
    /** The pause that this player has already been put to the right moment for. */
    private var lined = 0L
    private var rate = 0f
    private var pacedAt = 0L

    private fun go(to: Long, now: Long) {
        trip = Trip(player.positionMs(), to, now); sentAt = now; landed = false
        player.seekTo(to); pace(1f)
    }

    /** (Said again now and then: another copy starts at its own speed.) */
    private fun pace(r: Float) { val now = clock(); if (r != rate || now - pacedAt > 5_000) { rate = r; pacedAt = now; player.setRate(r) } }

    /** Is it where it was sent yet? (Some say for a while where they were, some land a little beside it, some don't go anywhere.) */
    private fun onItsWay(now: Long, local: Long, buf: Boolean) {
        val t = trip ?: return
        val since = if (prevPlaying == true) ((now - t.at) * 1.12f).toLong() else 0
        if (local >= t.to - NEAR && local <= t.to + since + NEAR) { trip = null; stayed = 0 }
        else if (!buf && now - t.at > 3_000) { trip = null; if (abs(local - t.to) > BESIDE) stayed++ else stayed = 0 }
    }

    /** It's there, or as near as it gets, and could play: [off] by this much. */
    private fun arrived(off: Long) { if (!landed && trip == null) { landed = true; landedOff = off; if (off > IN_STEP) missed++ } }

    // --- the course of things --------------------------------------------------------------------

    fun start() {
        WatchParties.current = ref.partyId
        WatchParties.currentGroup = ref.groupId
        WatchParties.known += ref.partyId
        say("join")
        runCatching { wasIn = player.isLoaded() && !player.isBuffering() } // (a party for what's already playing)
        job = scope.launch {
            launch { groups.events.collect { heard(it) } }
            launch { while (isActive) { delay(goneMs / 3); here() } }
            while (isActive) {
                runCatching { tick() }
                delay(400)
            }
        }
    }

    /** To everyone in this party. */
    private fun say(type: String, data: JSONObject = JSONObject()) = groups.send(ref.groupId, type, data.put("party", ref.partyId))

    @Synchronized internal fun here() = say("here", JSONObject().put("buf", iBuffer))

    private fun add(from: String, name: String, text: String, mine: Boolean = false) {
        chat.value = (chat.value + ChatLine(from, name, text, System.currentTimeMillis(), mine)).takeLast(100)
        WatchParties.talk = ref.partyId to chat.value
    }
    private fun remark(text: String) = add("", "", text)

    // (Messages come on one thread, and the regular look at things runs on another.)
    @Synchronized internal fun heard(e: GroupEvent) {
        if (e.groupId != ref.groupId || e.from == me) return
        // After a break a lot comes at once: what people did counts also when something else was said right after it.
        if (e.type == "party") { e.party?.takeIf { it.id == ref.partyId && !old(it) }?.let(::remember); return }
        // (Not from someone who's still in the party of another episode. What they say to everyone is for everyone, though.)
        val of = e.data.optString("party")
        if (of.isNotEmpty() && of != ref.partyId && !(of == ref.after && (e.type == "chat" || e.type == "react"))) return
        val now = clock()
        if (of != ref.after || of.isEmpty()) present[e.from] = now
        when (e.type) {
            "chat" -> { add(e.from, e.name, e.data.optString("text")); unread.value++ }
            "react" -> { reactions.value = (reactions.value + Reaction(e.data.optString("emoji"), e.name, System.currentTimeMillis())).takeLast(20); unread.value++ }
            "ready" -> ready[e.from] = e.name to e.data.optBoolean("on")
            "join" -> { readySent = null; remark("${e.name} joined"); here() }
            // (A host that leaves passes the party on: that's on its way.)
            "leave" -> { if (e.from == current?.hostId) listening = maxOf(listening, now - goneMs + 5_000); present.remove(e.from); buffering.remove(e.from); ready.remove(e.from); remark("${e.name} left") }
            "buffer" -> if (e.data.optBoolean("on")) buffering[e.from] = e.name to now else buffering.remove(e.from)
            // (That it's over may have got lost.)
            "here" -> if (e.data.has("buf") && !e.data.optBoolean("buf")) buffering.remove(e.from)
        }
    }

    @Synchronized internal fun tick() {
        groups.check(ref.groupId)
        val now = clock(); val passed = now - tickedAt; tickedAt = now
        present.entries.removeAll { now - it.value > goneMs }
        if (groups.live.value[ref.groupId]?.connected == true) offSince = 0 else { listening = now; if (offSince == 0L) offSince = now }
        watching.value = present.size + 1
        // The next episode: everyone comes along. (From another app once you're back. Two may have started it at the same moment: then the later one counts.)
        if (groups.live.value[ref.groupId]?.party?.let { it.id != ref.partyId && it.after != null && (it.after == ref.partyId || it.after == ref.after) } == true) {
            if (!handedOver && !goneOn && !player.isAway()) { goneOn = true; onNext() }
            return
        }
        if (handedOver) return
        val p = listen(now) ?: return itEnded(now)
        current = p; endedAt = 0
        val relayNow = groups.relayNow()
        // The host left and passed the party on.
        if (lastHost != null && lastHost != p.hostId) {
            remark(if (p.hostId == me) "You're the host now" else "${p.hostName} is the host now")
            if (p.hostId == me) groups.platformToast("You're now hosting the watch party")
        }
        lastHost = p.hostId

        val away = player.isAway()
        // Tell others when we're stuck buffering, so the host can wait for us.
        val buf = player.isBuffering()
        if (!buf && player.isLoaded()) wasIn = true
        val trouble = buf && wasIn
        if (trouble != iBuffer) { iBuffer = trouble; iBufferSince = now; say("buffer", JSONObject().put("on", trouble)) }

        val expected = p.expectedAt(relayNow)
        // The host is gone without a word (their app was closed, their connection broke off): the first of the others goes on for them.
        if (p.hostId != me && p.hostId !in present && now - listening > goneMs && present.keys.none { it < me }) {
            val mine = p.copy(hostId = me, hostName = groups.myName)
            return publish(if (p.lobby || relayNow < p.at) mine else mine.copy(playing = p.playing || p.holdFor != null, positionMs = expected, at = relayNow, holdFor = null), auto = true)
        }

        // Ready check: load, then wait paused at the start point until everyone's ready.
        if (p.lobby) return readyCheck(p, now, relayNow, away, buf)
        lobby.value = null
        // Countdown: everyone starts at the same moment.
        if (p.playing && relayNow < p.at) {
            countdown.value = ((p.at - relayNow + 999) / 1000).toInt()
            _status.value = "Starting in ${countdown.value}…"
            byHand = null
            return standAt(p.positionMs, now, buf)
        }
        countdown.value = null

        val local = player.positionMs()
        val playing = player.isPlaying()
        val live = player.isLive()
        /** Where the party is, by this player when it's in step, else by what was said last: stuck, it may have missed that someone jumped. */
        val place = if (!away && !live && abs(expected - local) <= IN_STEP) local else expected

        if (another) { another = false; settled = false; trip = null; landed = true; missed = 0; stayed = 0 }
        if (!buf && player.isLoaded()) settled = true
        onItsWay(now, local, buf)

        // Did its person do something since the last tick? (What the party does to it updates prevPlaying, so it never counts as theirs.)
        val toggled = prevPlaying != null && prevPlaying != playing
        prevPlaying = playing
        val hand = byHand; byHand = null
        if (controller(p)) {
            if (hand != null && !live) { jumpTo = hand; trip = Trip(local, hand, now); sentAt = now; landed = false; missed = 0; stayed = 0 }
            val to = jumpTo
            if (toggled || to != null && now - jumpSaidAt >= 1_200) {
                if (to != null) { jumpTo = null; jumpSaidAt = now }
                return publish(p.copy(
                    positionMs = if (to == null) place else if (local in to - NEAR..to + 3_000) local else to, at = relayNow,
                    // While everyone waits for someone, a jump is still a jump; Pause means it then, and Play goes on without them.
                    playing = if (toggled || p.holdFor == null) playing else p.playing, holdFor = p.holdFor.takeIf { !toggled },
                ))
            }
            if (to != null) return
        } else if (toggled || hand != null) {
            if (hand != null) { trip = null; landed = true; landedOff = 0; missed = 0; stayed = 0 } // back to the others
            if (now - toldAt > 10_000) groups.platformToast("Only ${p.hostName} can play, pause and jump in this watch party")
            toldAt = now
        }

        if (p.hostId == me && waitForOthers(p, now, passed, relayNow, place, away, trouble)) return
        if (p.holdFor == null) heldSince = 0 else if (heldSince == 0L) heldSince = now
        _status.value = waitingNote(p) ?: if (offSince != 0L && now - offSince > 3_000) "Reconnecting…" else null

        // (Leaving the player pauses it, which has just been said if that's yours to say. From then on
        // the others go on without you, and once you're back you join them where they are.)
        if (away) { prevPlaying = null; trip = null; landed = true; return }
        follow(p, now, relayNow, expected, buf, live)
    }

    /**
     * The last one out ends the party. Someone who came in that very moment, or wasn't heard of for a while, is
     * still there: it goes on with them. (Unless the group has started another one.)
     */
    private fun itEnded(now: Long) {
        if (endedAt == 0L) endedAt = now
        val p = current ?: run { if (offSince == 0L && now - endedAt > 8_000) _status.value = "The watch party ended"; return } // (it's just being opened, or was over before you came)
        val another = groups.live.value[ref.groupId]?.party != null
        if (another || offSince != 0L || now - endedAt < 1_000 || present.keys.any { it < me }) { if (another || now - endedAt > 5_000) _status.value = "The watch party ended"; return }
        val at = groups.relayNow(); val mine = p.copy(hostId = me, hostName = groups.myName)
        publish(if (p.lobby || at < p.at) mine else mine.copy(playing = p.playing || p.holdFor != null, positionMs = p.expectedAt(at), at = at, holdFor = null), auto = true)
    }

    private fun readyCheck(p: Party, now: Long, relayNow: Long, away: Boolean, buf: Boolean) {
        countdown.value = null
        if (lobbySince == 0L) lobbySince = now
        // Ready = here, loaded and not buffering; a stream still being found isn't ready.
        val meReady = !away && !buf && player.isLoaded()
        if (readySent != meReady) { readySent = meReady; say("ready", JSONObject().put("on", meReady)) }
        val others = present.keys.toList()
        val othersReady = others.count { ready[it]?.second == true }
        val here = LobbyState(
            othersReady + (if (meReady) 1 else 0), others.size + 1,
            others.filter { ready[it]?.second != true }.mapNotNull { ready[it]?.first ?: groups.live.value[ref.groupId]?.members?.find { m -> m.id == it }?.name },
        )
        lobby.value = here
        _status.value = "Getting ready · ${here.ready} of ${here.total}"
        // Someone has picked another place to start from.
        byHand?.let { to -> byHand = null; if (controller(p) && !player.isLive()) { missed = 0; stayed = 0; return publish(p.copy(positionMs = to)) } }
        standAt(p.positionMs, now, buf) // (players start on their own once loaded)
        if (p.hostId == me && Lobby.shouldStart(now - lobbySince, others.size, othersReady, meReady)) {
            publish(p.copy(lobby = false, playing = true, positionMs = p.positionMs, at = relayNow + Lobby.COUNTDOWN), auto = true)
        }
    }

    /** Paused at [ms] until it starts. */
    private fun standAt(ms: Long, now: Long, buf: Boolean) {
        if (!buf) {
            if (player.isPlaying()) player.pause()
            val local = player.positionMs()
            onItsWay(now, local, false); val off = abs(local - ms)
            arrived(off)
            if (trip == null && player.isLoaded() && missed < 2 && stayed < 2 && off > NEAR && !player.isLive()) go(ms, now)
        }
        prevPlaying = player.isPlaying()
    }

    /**
     * The host's part: everyone waits while someone's film loads (at most [holdMs] each time), then goes on.
     * The same for the host's own trouble (or a phone call).
     */
    private fun waitForOthers(p: Party, now: Long, passed: Long, relayNow: Long, place: Long, away: Boolean, buf: Boolean): Boolean {
        buffering.entries.removeAll { now - it.value.second > holdMs || it.key !in present }
        without.entries.removeAll { now > it.value }
        // Someone pressed Play while everyone waited: whoever has trouble right now catches up on their own.
        if (followed?.holdFor != null && p.holdFor == null && p.playing && !p.auto) {
            (buffering.keys + listOfNotNull(me.takeIf { buf })).forEach { without[it] = now + 3 * 60_000 }
        }
        val holding = p.holdFor != null
        fun worthIt(who: String) = who !in without && (patience[who] ?: patient) >= if (holding) 1 else patient / 8
        // (Not for what's over in a moment, as after a jump.)
        val first = buffering.entries.firstOrNull { now - it.value.second >= TROUBLE_MS && worthIt(it.key) }
        val myself = buf && present.isNotEmpty() && now - iBufferSince in TROUBLE_MS..holdMs && worthIt(me)
        val who = first?.key ?: me.takeIf { myself }
        patience.keys.toList().forEach { m -> if (!holding || m != who) patience[m] = (patience.getValue(m) + passed / 8).coerceAtMost(patient) }
        if (holding && who != null) patience[who] = (patience[who] ?: patient) - passed
        val name = first?.value?.first ?: groups.myName
        when {
            who != null && p.playing && !holding -> {
                publish(p.copy(playing = false, positionMs = place, at = relayNow, holdFor = name), auto = true); if (!away) player.pause()
                heldSince = now
            }
            who == null && holding -> {
                publish(p.copy(playing = true, positionMs = place, at = relayNow, holdFor = null), auto = true); if (!away) player.play()
            }
            else -> return false
        }
        prevPlaying = player.isPlaying()
        return true
    }

    private fun follow(p: Party, now: Long, relayNow: Long, expected: Long, buf: Boolean, live: Boolean) {
        if (p.playing != player.isPlaying()) { if (p.playing) player.play() else player.pause(); prevPlaying = p.playing }
        // Someone jumped: there's no use waiting for what was missing at the old place. (Otherwise one that's loading is left in peace.)
        val moved = followed?.let { abs(it.expectedAt(relayNow) - expected) > 3_000 } ?: true
        followed = p
        if (live) return
        if (moved) { missed = 0; stayed = 0 }
        if (!moved && trip != null || buf && !(moved && settled) || !settled) return
        val diff = expected - player.positionMs(); val off = abs(diff)
        if (player.isOver() && diff > -MAKE_UP) return // (it has seen it all)
        if (!moved && !buf) arrived(off)
        if (off <= IN_STEP) missed = 0
        when {
            // Paused, everyone sees the same moment. (Once for each pause: not every player gets there to the second.)
            !p.playing && p.holdFor == null && off > 1_000 && lined != p.at -> { lined = p.at; go(expected, now) }
            off > IN_STEP && stayed >= 2 -> if (off > BESIDE) _status.value = _status.value ?: "This copy can't jump to where the others are" else if (p.playing) pace(if (diff > 0) 1.1f else 0.9f)
            // It has been sent there twice and was still off: speed makes up for the rest, or it would do nothing but jump.
            // Only when it falls behind any further it's sent there again.
            off > IN_STEP && missed >= 2 && (off <= landedOff + 1_000 && (off <= MAKE_UP || !p.playing || missed >= 4) || now - sentAt < 20_000) -> if (p.playing) pace(if (diff > 0) 1.1f else 0.9f)
            off > IN_STEP -> go(expected, now)
            p.playing && off > 350 -> pace(if (diff > 0) 1.05f else 0.95f)
            off < 120 || !p.playing -> pace(1f)
        }
    }

    /** "Waiting for Sam…" (nothing when it's this player: it says for itself what it's waiting for). */
    private fun waitingNote(p: Party) = p.holdFor?.takeIf { !(p.hostId == me && iBuffer && it == groups.myName) }
        ?.let { "Waiting for $it…" + if (controller(p) && it != groups.myName && heldSince != 0L && clock() - heldSince > HINT_MS) " Play goes on without them." else "" }

    fun sendChat(text: String) {
        if (text.isBlank()) return
        say("chat", JSONObject().put("text", text.take(500)))
        add(me, groups.myName, text, mine = true)
    }

    fun react(emoji: String) {
        say("react", JSONObject().put("emoji", emoji))
        reactions.value = (reactions.value + Reaction(emoji, groups.myName, System.currentTimeMillis())).takeLast(20)
    }

    @Synchronized fun setEveryoneCanControl(on: Boolean) { (current ?: theirs())?.takeIf { it.hostId == me }?.let { publish(it.copy(everyone = on)) } }
    fun everyoneCanControl() = (current ?: theirs())?.everyone == true

    /**
     * Leaving. When the host leaves and others are still watching, the party passes to one of them
     * (it carries on from where it is); the last one out ends it.
     */
    @Synchronized fun stop() {
        if (WatchParties.current == ref.partyId) { WatchParties.current = null; WatchParties.currentGroup = null }
        job?.cancel()
        if (handedOver || goneOn) return // (on to the next episode, together)
        say("leave")
        val p = (said ?: theirs()?.let { if (old(it)) latest else it }) ?: return
        if (p.hostId != me) return
        val now = clock()
        val next = present.entries.filter { now - it.value < goneMs }.maxByOrNull { it.value }?.key
        if (next == null) { groups.endParty(ref.groupId); return }
        val name = groups.live.value[ref.groupId]?.members?.find { it.id == next }?.name ?: ready[next]?.first ?: "Someone"
        val relayNow = groups.relayNow()
        val on = p.copy(hostId = next, hostName = name, rev = p.rev + 1, auto = true)
        // (Before it has started, it's still to start. While the others waited for someone, they go on: whoever is the host now sees to that.)
        if (p.lobby || relayNow < p.at) return groups.putParty(ref.groupId, on)
        val expected = p.expectedAt(relayNow)
        val pos = runCatching { player.positionMs().takeIf { !player.isAway() && !player.isLive() && abs(it - expected) <= IN_STEP } }.getOrNull() ?: expected
        groups.putParty(ref.groupId, on.copy(playing = p.playing || p.holdFor != null, positionMs = pos, at = relayNow, holdFor = null))
    }

    private companion object {
        /** This close to the others is with them: the rest is made up by playing a little faster or slower. */
        const val IN_STEP = 2_000L
        /** This close to where it was sent is there. */
        const val NEAR = 1_500L
        /** Loading for this long is trouble. */
        const val TROUBLE_MS = 1_500L
        /** This much is made up with speed (it takes ten times as long). */
        const val MAKE_UP = 10_000L
        /** No player lands further than this from where it's sent. */
        const val BESIDE = 20_000L
        /** Waiting this long, it says how to go on. */
        const val HINT_MS = 5_000L
        /** What was said this long ago and hasn't got through has lost its meaning (the group stops sending it as well). */
        const val STILL_MEANT_MS = 12_000L
    }
}

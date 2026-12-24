package app.kinostash.android.player

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.player.SourceFallback.Reason
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Decides, for both players, what to do when a copy lets you down, so the phone and the desktop
 * behave the same and the rules can be tested without a player:
 *
 *  - an error: reconnect a copy that dropped mid-film (once in a while), else switch copies;
 *  - the streaming server had to be started afresh: reconnect, as that says nothing about the copy;
 *  - hardly any data after some seconds: the next copy gets ready meanwhile, and plays if it can before this one;
 *  - no picture after a long wait: switch copies;
 *  - a torrent stuck mid-film with almost no data ([StallWatch]): reconnect it, then offer a better
 *    shared copy, then switch to it (or, with none better, to any other) if still stuck;
 *  - a direct link stuck buffering: reconnect it, then switch;
 *  - a copy that keeps buffering though data comes ([RebufferWatch]): switch to a lighter one;
 *  - no internet: none of that helps, so nothing is tried or used up. The film waits for it (unless
 *    it comes from your own network).
 *
 * Switches resume at the same moment (the player keeps the position), never go back to a copy
 * already tried, and stop after [SourceFallback.MAX_SWITCHES] per video. Downloaded files are left
 * alone. With "Switch copies automatically" off, reconnecting and the offer button still happen.
 *
 * The player feeds [tick] once a second and does what the returned [Action] says. Calls may come
 * from different threads (the desktop player's errors arrive on VLC's side); they take turns.
 */
class PlaybackRecovery(
    /**
     * The copies the addons offer for this video. While some haven't answered, how long to wait for
     * them given the copies so far (null: until there's more; see [StreamPicker.patienceMs]).
     */
    private val streams: suspend (waitMs: (List<StreamItem>) -> Long?) -> List<StreamItem>,
    private val autoSwitch: () -> Boolean,
    private val pref: () -> QualityPref,
    /** Called once another copy has been found, just before switching to it, to say so. */
    private val looking: (Reason) -> Unit = {},
    /** Whether the internet works at this moment, if a copy from [url] needs it at all (asked before giving up on a copy). */
    private val internet: suspend (url: String?) -> Boolean = { true },
    private val now: () -> Long = System::currentTimeMillis,
    ranker: CopyRanker = CopyRanker.Picker,
    /** See [app.kinostash.android.server.StreamingServer.run]. */
    private val server: () -> Int? = { runCatching { app.kinostash.android.Core.server.run }.getOrNull() },
) {
    /** One second of playback, as the player sees it. */
    data class Sample(
        /** Playing, or meant to be (not paused by you). */
        val wantsPlay: Boolean,
        val buffering: Boolean,
        /** This copy has shown a picture. */
        val started: Boolean,
        val positionMs: Long,
        /** For torrents, what the streaming server reports (null when it didn't answer). */
        val swarm: SwarmStats? = null,
    )

    /** How it went with the copy next to this one. */
    enum class Beside { READY, WONT,
        /** This one does come in, only slowly. */
        NOT_NEEDED }

    sealed interface Action {
        data object None : Action
        /** Reconnect this copy from the same moment; for a stuck torrent, restart its swarm first. */
        data class Reconnect(val restartSwarm: Boolean, val message: String) : Action
        /** Play [stream] from the same moment instead. */
        data class Switch(val stream: StreamItem, val reason: Reason) : Action
        /**
         * This copy isn't getting going: get [stream] ready next to it, and tell [besideDone] how that went.
         * [own]: this copy, when it's a link: nothing says how much of it comes in, so it's asked as well.
         */
        data class Alongside(val stream: StreamItem, val own: StreamItem? = null) : Action
        /** This copy plays now: [stream], next to it, isn't needed. */
        data class Alone(val stream: StreamItem) : Action
        /** Nothing left to switch to (or switching is off) for [reason]. */
        data class NoneLeft(val reason: Reason) : Action
        /** There's no internet. Once it's back: [backOnline], then reconnect this copy from the same moment. */
        data class Offline(val restartSwarm: Boolean) : Action
    }

    val fallback = SourceFallback(ranker, now)

    /** A better-shared copy offered while this one is stuck (a button); null when there's none. */
    @Volatile var offer: StreamItem? = null
        private set

    private val lock = Mutex()

    @Volatile private var current: StreamItem? = null
    private var online = false
    private val torrent get() = current?.isTorrent == true
    private var switching = false
    /** How long this copy has played without trouble. */
    private var goodMs = 0L
    /** Waiting for the internet to come back. */
    @Volatile var waiting = false
        private set
    private var lastTick = 0L
    private var startElapsed = 0L
    private var yours = false
    /** The copy that's getting ready next to this one. */
    private var beside: StreamItem? = null
    /** [startElapsed] from which the next one may. */
    private var besideFrom = ALONGSIDE_MS
    /** It can play now, but this one had begun to come in: until when that one has time to show something. */
    private var besideWaits = 0L
    private var speedNow = 0L
    private var stall = StallWatch(now)
    private val rebuffer = RebufferWatch(now)
    private var suggestedAt = 0L
    private var stallSwitchTried = false
    private var linkStuckSince = 0L
    private var lighterTried = false
    private val gaveUp = HashSet<Reason>()
    /** The start of the streaming server this copy is read from, and how many have ended with it on. */
    private var servedBy: Int? = null
    private var serversGone = 0
    /** Nothing has moved since that server was gone, and another one is there: since when. */
    private var leftSince = 0L

    /**
     * A copy is starting (a new one, or the same one again after a reconnect). [online] is false for
     * a downloaded file, which is never switched. [yours]: you picked this very copy.
     */
    suspend fun beginSource(stream: StreamItem?, online: Boolean, yours: Boolean = false) = lock.withLock {
        this.yours = yours || stream?.own == true
        current?.let { prev ->
            if (stream == null || SourceFallback.key(prev) != SourceFallback.key(stream)) {
                if (goodMs >= GOOD_MS && !switching) fallback.noteGood(prev) else fallback.noteTried(prev)
                goodMs = 0; serversGone = 0
            }
        }
        servedBy = server()
        current = stream
        this.online = online && stream != null
        switching = false
        fromHere()
        rebuffer.reset()
        lighterTried = false
        gaveUp.clear()
    }

    /** The internet is back, and this copy is about to be reconnected. */
    suspend fun backOnline() = lock.withLock { fromHere() }

    /** Every wait starts counting from here. */
    private fun fromHere() {
        waiting = false
        lastTick = 0; startElapsed = 0
        beside = null; besideFrom = ALONGSIDE_MS; besideWaits = 0; speedNow = 0
        stall = StallWatch(now)
        offer = null; suggestedAt = 0; stallSwitchTried = false
        linkStuckSince = 0; leftSince = 0
    }

    /** Whether there's a network this copy can come through, at this moment. */
    suspend fun reachable(): Boolean = internet(current?.url)

    private fun offline(restartSwarm: Boolean): Action {
        waiting = true
        offer = null
        return Action.Offline(restartSwarm)
    }

    /** The player reported an error. */
    suspend fun onError(started: Boolean, network: Boolean): Action = lock.withLock {
        val reason = if (started) Reason.FAILED_MIDWAY else Reason.FAILED_TO_START
        if (goodMs >= GOOD_MS) serversGone = 0
        goodMs = 0
        when {
            switching || waiting -> Action.None
            !online || current == null -> Action.NoneLeft(reason)
            !reachable() -> offline(restartSwarm = false)
            // The streaming server has ended, or was stuck and had to be started afresh. (Always with this copy? Then it's the copy after all.)
            torrent && server() != servedBy && ++serversGone <= MOST_SERVERS -> Action.Reconnect(restartSwarm = false, message = "Connection dropped. Reconnecting…")
            // A dropped connection mid-film: reconnect the same copy once in a while before giving up on it.
            started && network && fallback.retrySame() -> Action.Reconnect(restartSwarm = false, message = "Connection dropped. Reconnecting…")
            !autoSwitch() -> Action.NoneLeft(reason)
            else -> switchOrNone(reason)
        }
    }

    /** This device can't show the format the copy is in. */
    suspend fun onFormat(): Action = lock.withLock {
        if (switching || waiting) Action.None
        else if (!online || current == null || !autoSwitch()) Action.NoneLeft(Reason.NOT_HERE)
        else switchOrNone(Reason.NOT_HERE)
    }

    /** One second of playback. */
    suspend fun tick(s: Sample): Action = lock.withLock { step(s) }

    private suspend fun step(s: Sample): Action {
        val t = now()
        val dt = if (lastTick == 0L) 0L else t - lastTick
        lastTick = t
        if (!online || current == null || switching || waiting) return Action.None

        // The streaming server it's read from is gone, another one is there, and the player hasn't noticed: it would wait for good.
        if (!torrent || !s.wantsPlay || s.started && !s.buffering || server().let { it == null || it == servedBy }) leftSince = 0
        else if (leftSince == 0L) leftSince = t
        else if (t - leftSince >= LEFT_MS && ++serversGone <= MOST_SERVERS) return Action.Reconnect(restartSwarm = false, message = "Connection dropped. Reconnecting…")

        if (!s.started) {
            if (!s.wantsPlay) return Action.None // paused on purpose: the wait doesn't count
            startElapsed += dt
            speedNow = s.swarm?.speed ?: 0
            beside?.takeIf { besideWaits != 0L && (startElapsed >= besideWaits || speedNow < SourceFallback.STARTING_SPEED) }?.let { return takeBeside(it) }
            if (Reason.NOT_STARTING !in gaveUp && autoSwitch() && SourceFallback.startTimedOut(startElapsed, torrent, s.swarm?.speed ?: 0)) {
                return if (reachable()) switchOrNone(Reason.NOT_STARTING) else offline(restartSwarm = torrent)
            }
            return alongside(s)
        }
        beside?.let { beside = null; besideWaits = 0; return Action.Alone(it) }

        if (!s.wantsPlay) { // paused: nothing is stuck, and no stall clock keeps running
            stall.sample(false, 0); linkStuckSince = 0
            rebuffer.paused()
            suggestedAt = 0; stallSwitchTried = false
            return Action.None
        }
        rebuffer.sample(s.buffering, s.positionMs)
        if (!s.buffering) goodMs += dt else if (stall.stalling || linkStuckSince != 0L) goodMs = 0
        if (!s.buffering) {
            stall.sample(false, 0)
            offer = null; suggestedAt = 0; stallSwitchTried = false; linkStuckSince = 0
            gaveUp.remove(Reason.STALLED)
        } else if (torrent) {
            stuckTorrent(t, s.swarm)?.let { return it }
        } else {
            stuckLink(t)?.let { return it }
        }

        // Plays, but keeps stopping: a lighter copy (once per copy; with none, stay on this one).
        if (!lighterTried && autoSwitch() && !(torrent && stall.stalling) && rebuffer.struggling(allowLong = torrent)) {
            lighterTried = true
            return switchOrNone(Reason.TOO_SLOW)
        }
        return Action.None
    }

    /** Hardly anything of this copy has come in for a while: the next best gets ready meanwhile, one after the other. */
    private suspend fun alongside(s: Sample): Action {
        if (beside != null || startElapsed < besideFrom || !autoSwitch() || fallback.exhausted) return Action.None
        if (torrent && (s.swarm?.speed ?: 0) >= SourceFallback.STARTING_SPEED) return Action.None // just a slow start
        besideFrom = startElapsed + ALONGSIDE_MS
        // (A link that comes in over a slow connection makes everything else late, this question too: that's not "no internet".)
        if (!reachable()) return if (torrent) offline(restartSwarm = true) else Action.None
        if (yours) return Action.None // with only a few people sharing it, it can take a while: it has the whole wait
        val next = fallback.candidate(load(Reason.NOT_STARTING), current, pref(), Reason.NOT_STARTING) ?: return Action.None
        beside = next
        return Action.Alongside(next, current.takeIf { !torrent })
    }

    /** What came of the copy next to this one. Says what to do. [started]: this one just did. */
    suspend fun besideDone(stream: StreamItem, how: Beside, started: Boolean): Action = lock.withLock {
        if (started || beside == null || SourceFallback.key(beside!!) != SourceFallback.key(stream)) return@withLock Action.None
        beside = null
        if (how == Beside.NOT_NEEDED) { besideFrom = Long.MAX_VALUE; return@withLock Action.None } // it has the whole wait to show something
        if (how == Beside.WONT) { fallback.noteDead(stream); besideFrom = startElapsed; return@withLock Action.None }
        if (switching || waiting || fallback.exhausted) return@withLock Action.None
        if (torrent && speedNow >= SourceFallback.STARTING_SPEED) { beside = stream; besideWaits = startElapsed + HEAD_START_MS; return@withLock Action.None }
        takeBeside(stream)
    }

    private fun takeBeside(stream: StreamItem): Action {
        beside = null; besideWaits = 0
        fallback.noteDead(current); fallback.countSwitch()
        return switched(stream, Reason.NOT_STARTING)
    }

    private suspend fun stuckTorrent(t: Long, swarm: SwarmStats?): Action? {
        swarm ?: return null // no stats this second
        when (stall.sample(true, swarm.speed)) {
            StallWatch.Action.RECONNECT -> return if (!reachable()) offline(restartSwarm = true)
                else Action.Reconnect(restartSwarm = true, message = "Reconnecting to find more people sharing this…")
            StallWatch.Action.SUGGEST_SWITCH -> if (suggestedAt == 0L) {
                if (!reachable()) return offline(restartSwarm = true)
                suggestedAt = t
                offer = fallback.candidate(load(Reason.STALLED), current, pref(), Reason.STALLED)?.takeIf { fallback.betterShared(it, current) }
            }
            StallWatch.Action.NONE -> Unit
        }
        // Still stuck a while after the offer: take it, or with none better, any other copy.
        if (suggestedAt != 0L && !stallSwitchTried && autoSwitch() && t - suggestedAt >= SourceFallback.STALL_SWITCH_MS) {
            if (!reachable()) return offline(restartSwarm = true)
            stallSwitchTried = true
            val o = offer
            if (o != null && !fallback.exhausted && !fallback.wasTried(o)) {
                fallback.noteTried(current); fallback.countSwitch()
                return switched(o, Reason.STALLED)
            }
            return switchOrNone(Reason.STALLED)
        }
        return null
    }

    private suspend fun stuckLink(t: Long): Action? {
        if (linkStuckSince == 0L) linkStuckSince = t
        if (t - linkStuckSince < LINK_STALL_MS) return null
        if (!reachable()) return offline(restartSwarm = false)
        linkStuckSince = t
        if (fallback.retrySame()) return Action.Reconnect(restartSwarm = false, message = "Hardly any data is coming. Reconnecting…")
        if (!autoSwitch() || Reason.STALLED in gaveUp) return null
        return switchOrNone(Reason.STALLED)
    }

    private suspend fun switchOrNone(reason: Reason): Action {
        if (fallback.exhausted && reason != Reason.NOT_HERE) { gaveUp += reason; return Action.NoneLeft(reason) }
        switching = true
        val next = fallback.choose(load(reason), current, pref(), reason)
        if (next == null) { switching = false; gaveUp += reason; return Action.NoneLeft(reason) }
        return switched(next, reason)
    }

    private fun switched(next: StreamItem, reason: Reason): Action {
        switching = true // until the player begins the new copy
        offer = null
        // Said only once there is a copy to go to: with none, playback carries on as it was.
        looking(reason)
        return Action.Switch(next, reason)
    }

    /** The addons' copies, without waiting long for a slow addon when there's one to go to for [reason]. */
    private suspend fun load(reason: Reason): List<StreamItem> = runCatching {
        streams { list -> if (fallback.candidate(list, current, pref(), reason) == null) null else StreamPicker.SHORT_WAIT_MS }
    }.getOrDefault(emptyList())

    companion object {
        /** Having played this long without trouble, a copy is worth going back to. */
        const val GOOD_MS = 10_000L

        /** No picture and hardly any data after this long: the next copy gets ready, too. (Most start within a few seconds.) */
        const val ALONGSIDE_MS = 8_000L
        /** The first one comes in after all: this long to show something before the other one takes over. */
        const val HEAD_START_MS = 6_000L

        /** What the player shows meanwhile. */
        const val ALONGSIDE_NOTE = "This copy is slow to start. Getting another one ready, too…"

        /** So many times in a row the streaming server may end with a copy on. */
        const val MOST_SERVERS = 3
        /** The player has this long to notice by itself that the server it read from is gone, and to go on with the new one. */
        const val LEFT_MS = 4_000L

        /** A direct link buffering this long without playing is reconnected, then switched. */
        const val LINK_STALL_MS = 30_000L

        /** What the player shows while there's no internet, and when it's back. */
        const val OFFLINE_NOTE = "No internet. It carries on by itself once that's back."
        const val BACK_NOTE = "Back online. Reconnecting…"

        /** What the player shows while a copy is being replaced: "That copy is stuck. Trying another copy…". */
        fun lookingNote(reason: Reason) = "${reason.label}. Trying another copy…"

        /** What the player shows when there's nothing left to switch to (null: say nothing). */
        fun noneLeftNote(reason: Reason): String? = when (reason) {
            Reason.NOT_STARTING, Reason.STALLED -> "No other copy to switch to. Still trying this one…"
            else -> null
        }
    }
}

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
 *  - no picture after a long wait: switch copies;
 *  - a torrent stuck mid-film with almost no data ([StallWatch]): reconnect it, then offer a better
 *    shared copy, then switch to it (or, with none better, to any other) if still stuck;
 *  - a direct link stuck buffering: reconnect it, then switch;
 *  - a copy that keeps buffering though data comes ([RebufferWatch]): switch to a lighter one.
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
    private val now: () -> Long = System::currentTimeMillis,
    ranker: CopyRanker = CopyRanker.Picker,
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

    sealed interface Action {
        data object None : Action
        /** Reconnect this copy from the same moment; for a stuck torrent, restart its swarm first. */
        data class Reconnect(val restartSwarm: Boolean, val message: String) : Action
        /** Play [stream] from the same moment instead. */
        data class Switch(val stream: StreamItem, val reason: Reason) : Action
        /** Nothing left to switch to (or switching is off) for [reason]. */
        data class NoneLeft(val reason: Reason) : Action
    }

    val fallback = SourceFallback(ranker, now)

    /** A better-shared copy offered while this one is stuck (a button); null when there's none. */
    @Volatile var offer: StreamItem? = null
        private set

    private val lock = Mutex()

    private var current: StreamItem? = null
    private var online = false
    private val torrent get() = current?.isTorrent == true
    private var switching = false
    private var lastTick = 0L
    private var startElapsed = 0L
    private var stall = StallWatch(now)
    private val rebuffer = RebufferWatch(now)
    private var suggestedAt = 0L
    private var stallSwitchTried = false
    private var linkStuckSince = 0L
    private var lighterTried = false
    private val gaveUp = HashSet<Reason>()

    /**
     * A copy is starting (a new one, or the same one again after a reconnect). [online] is false for
     * a downloaded file, which is never switched.
     */
    suspend fun beginSource(stream: StreamItem?, online: Boolean) = lock.withLock {
        current?.let { prev -> if (stream == null || SourceFallback.key(prev) != SourceFallback.key(stream)) fallback.noteTried(prev) }
        current = stream
        this.online = online && stream != null
        switching = false
        lastTick = 0; startElapsed = 0
        stall = StallWatch(now)
        rebuffer.reset()
        offer = null; suggestedAt = 0; stallSwitchTried = false
        linkStuckSince = 0; lighterTried = false
        gaveUp.clear()
    }

    /** The player reported an error. */
    suspend fun onError(started: Boolean, network: Boolean): Action = lock.withLock {
        val reason = if (started) Reason.FAILED_MIDWAY else Reason.FAILED_TO_START
        when {
            switching -> Action.None
            !online || current == null || !autoSwitch() -> Action.NoneLeft(reason)
            // A dropped connection mid-film: reconnect the same copy once in a while before giving up on it.
            started && network && fallback.retrySame() -> Action.Reconnect(restartSwarm = false, message = "Connection dropped. Reconnecting…")
            else -> switchOrNone(reason)
        }
    }

    /** One second of playback. */
    suspend fun tick(s: Sample): Action = lock.withLock { step(s) }

    private suspend fun step(s: Sample): Action {
        val t = now()
        val dt = if (lastTick == 0L) 0L else t - lastTick
        lastTick = t
        if (!online || current == null || switching) return Action.None

        if (!s.started) {
            if (!s.wantsPlay) return Action.None // paused on purpose: the wait doesn't count
            startElapsed += dt
            if (Reason.NOT_STARTING !in gaveUp && autoSwitch() && SourceFallback.startTimedOut(startElapsed, torrent, s.swarm?.speed ?: 0)) {
                return switchOrNone(Reason.NOT_STARTING)
            }
            return Action.None
        }

        if (!s.wantsPlay) { // paused: nothing is stuck, and no stall clock keeps running
            stall.sample(false, 0); linkStuckSince = 0
            rebuffer.paused()
            suggestedAt = 0; stallSwitchTried = false
            return Action.None
        }
        rebuffer.sample(s.buffering, s.positionMs)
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

    private suspend fun stuckTorrent(t: Long, swarm: SwarmStats?): Action? {
        swarm ?: return null // no stats this second
        when (stall.sample(true, swarm.speed)) {
            StallWatch.Action.RECONNECT -> return Action.Reconnect(restartSwarm = true, message = "Reconnecting to find more people sharing this…")
            StallWatch.Action.SUGGEST_SWITCH -> if (suggestedAt == 0L) {
                suggestedAt = t
                offer = fallback.candidate(load(Reason.STALLED), current, pref(), Reason.STALLED)?.takeIf { fallback.betterShared(it, current) }
            }
            StallWatch.Action.NONE -> Unit
        }
        // Still stuck a while after the offer: take it, or with none better, any other copy.
        if (suggestedAt != 0L && !stallSwitchTried && autoSwitch() && t - suggestedAt >= SourceFallback.STALL_SWITCH_MS) {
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
        linkStuckSince = t
        if (fallback.retrySame()) return Action.Reconnect(restartSwarm = false, message = "Hardly any data is coming. Reconnecting…")
        if (!autoSwitch() || Reason.STALLED in gaveUp) return null
        return switchOrNone(Reason.STALLED)
    }

    private suspend fun switchOrNone(reason: Reason): Action {
        if (fallback.exhausted) { gaveUp += reason; return Action.NoneLeft(reason) }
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
        /** A direct link buffering this long without playing is reconnected, then switched. */
        const val LINK_STALL_MS = 30_000L

        /** What the player shows while a copy is being replaced: "That copy is stuck. Trying another copy…". */
        fun lookingNote(reason: Reason) = "${reason.label}. Trying another copy…"

        /** What the player shows when there's nothing left to switch to (null: say nothing). */
        fun noneLeftNote(reason: Reason): String? = when (reason) {
            Reason.NOT_STARTING, Reason.STALLED -> "No other copy to switch to. Still trying this one…"
            else -> null
        }
    }
}

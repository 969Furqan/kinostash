package app.kinostash.android.player

/**
 * Notices a copy that plays but keeps stopping to buffer: data comes, just slower than the video
 * plays (a 4K file on a thin swarm, a slow link). [StallWatch] only sees copies that send almost
 * nothing; this one looks at how much of the last few minutes went to buffering.
 *
 * Buffering right after the start and after a seek is expected and isn't counted, and paused time
 * isn't sampled at all (the caller skips it).
 */
class RebufferWatch(private val now: () -> Long = System::currentTimeMillis) {
    /** One sample a second: when, and whether it was (counted) buffering. */
    private val samples = ArrayDeque<Pair<Long, Boolean>>()
    private var since = 0L
    private var graceUntil = 0L
    private var lastPos = -1L
    private var lastAt = 0L
    private var wasBuffering = false
    private var bufferingSince = 0L
    private var rebuffers = ArrayDeque<Long>()

    /** Forget everything (a new copy, or a fresh start of this one). */
    fun reset() {
        samples.clear(); rebuffers.clear()
        since = 0; graceUntil = 0; lastPos = -1; lastAt = 0; wasBuffering = false; bufferingSince = 0
    }

    /**
     * Paused by you: a stop in progress ends here (waiting while paused isn't buffering), and the
     * first seconds after you resume are expected buffering, like after a seek.
     */
    fun paused() {
        val t = now()
        bufferingSince = 0; wasBuffering = false; lastPos = -1
        if (since != 0L) graceUntil = maxOf(graceUntil, t + SEEK_GRACE_MS)
    }

    /** Feed one sample a second while the video is meant to be playing. */
    fun sample(buffering: Boolean, positionMs: Long) {
        val t = now()
        if (since == 0L) { since = t; graceUntil = t + START_GRACE_MS }
        // The position jumped further than playing (even fast) could explain: a seek, which buffers on purpose.
        if (lastPos >= 0 && kotlin.math.abs(positionMs - lastPos) > (t - lastAt) * 3 + SEEK_SLACK_MS) graceUntil = t + SEEK_GRACE_MS
        lastPos = positionMs; lastAt = t
        val counted = buffering && t >= graceUntil
        if (counted && !wasBuffering) { rebuffers.addLast(t); bufferingSince = t }
        if (!counted) bufferingSince = 0
        wasBuffering = counted
        samples.addLast(t to counted)
        while (samples.isNotEmpty() && t - samples.first().first > WINDOW_MS) samples.removeFirst()
        while (rebuffers.isNotEmpty() && t - rebuffers.first() > WINDOW_MS) rebuffers.removeFirst()
    }

    /** Share of the last few minutes spent buffering (0..1). */
    val bufferingShare: Double get() = if (samples.isEmpty()) 0.0 else samples.count { it.second }.toDouble() / samples.size

    /**
     * This copy can't keep up: it stopped [MIN_REBUFFERS] times and spent [MAX_SHARE] of the last
     * few minutes buffering, or (with [allowLong]) has been buffering for [LONG_REBUFFER_MS] at a go.
     */
    fun struggling(allowLong: Boolean): Boolean {
        val t = now()
        if (since == 0L) return false
        if (allowLong && bufferingSince != 0L && t - bufferingSince >= LONG_REBUFFER_MS) return true
        return t - since >= MIN_WATCHED_MS && rebuffers.size >= MIN_REBUFFERS && bufferingShare >= MAX_SHARE
    }

    companion object {
        const val WINDOW_MS = 3 * 60_000L
        /** Judge only after this much playing time, so a few early hiccups don't count. */
        const val MIN_WATCHED_MS = 2 * 60_000L
        const val MIN_REBUFFERS = 3
        const val MAX_SHARE = 0.3
        /** One stop this long, while data does come, means the copy is too heavy for the connection. */
        const val LONG_REBUFFER_MS = 45_000L
        const val START_GRACE_MS = 20_000L
        const val SEEK_GRACE_MS = 10_000L
        const val SEEK_SLACK_MS = 2_000L
    }
}

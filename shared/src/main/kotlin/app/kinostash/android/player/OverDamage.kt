package app.kinostash.android.player

/**
 * A place in a film that can't be read isn't the end of it. The player goes on a little further, and further again until it's past it;
 * only when that leads nowhere, or there's one after the other, it's this copy that's no good.
 */
class OverDamage(private val now: () -> Long = System::currentTimeMillis) {
    /** Where it begins, where the film was to go on, and how often that has been tried. */
    private var from = 0L; private var to = NOWHERE; private var step = 0
    private val found = ArrayDeque<Long>()

    /**
     * The film stops at [at], and goes on at what this returns (null: give up). [again]: the same place may be right by now, as the
     * streaming server fetches again what turned out to be wrong. [most]: so many places within ten minutes, and it isn't worth it.
     */
    fun next(at: Long, again: Boolean, most: Int): Long? {
        if (at < to - NEAR || at > to + NEAR) { // another one
            val t = now()
            found.addLast(t); while (found.first() < t - 10 * 60_000L) found.removeFirst()
            if (found.size > most) return null
            from = at; step = if (again) 0 else 1
        }
        to = from + (STEPS.getOrNull(step++) ?: return null)
        return to
    }

    /** Another copy. */
    fun reset() { to = NOWHERE; found.clear() }

    companion object {
        /** So much further each time. (What's before a place it jumps to is needed as well, up to ten seconds of it.) */
        private val STEPS = longArrayOf(0, 2_000, 5_000, 10_000, 20_000, 40_000, 90_000)
        private const val NEAR = 1_500L
        private const val NOWHERE = -1_000_000L

        const val NOTE = "Leaving out a damaged part…"

        /** There's nothing more to read at [at] in a film that's [length] long: that isn't its end. (Some say that they're a little longer than they are.) */
        fun breaksOff(at: Long, length: Long): Boolean = length - at >= maxOf(60_000L, length / 30)
    }
}

package app.kinostash.android.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * How each addon has been answering lately, kept while the app runs, keyed by the addon's base URL
 * (its manifest URL without "/manifest.json").
 *
 * It does three jobs:
 * - **Per-addon time limits.** A typical answer time is learned from successful calls, so a slow
 *   but working addon (Kitsu) gets more time than the default, and a quick one isn't waited on
 *   longer than needed. See [budget].
 * - **Skipping an addon that is down.** After [TRIP_AFTER] failed calls in a row the addon is
 *   skipped for a cool-down (30 s, doubling each time up to 5 min) instead of every screen waiting
 *   for it to time out again. When the cool-down ends, one call is let through to test it; an
 *   answer brings it back at once. See [allow].
 * - **What Settings shows** for each addon ([status]): working, slow, or not responding.
 *
 * Failures while the device is offline don't count: that's the network, not the addon.
 */
class AddonHealth(private val clock: () -> Long = System::currentTimeMillis) {
    enum class State { OK, SLOW, DOWN }

    /** What the UI shows for one addon. [typicalMs]: its usual answer time, once known. */
    data class Status(val state: State, val typicalMs: Long?, val lastError: String?, val downUntil: Long?)

    private class Entry {
        var ewmaMs: Double? = null
        var samples = 0
        var failuresInRow = 0
        var trips = 0
        var openUntil = 0L
        var probing = false
        var probeStarted = 0L
        var lastError: String? = null
    }

    private val entries = HashMap<String, Entry>()
    private val _status = MutableStateFlow<Map<String, Status>>(emptyMap())
    val status: StateFlow<Map<String, Status>> = _status

    /** Whether a call to [key] should go to the network now (false: skip it, it's cooling down). */
    fun allow(key: String): Boolean = synchronized(this) {
        val e = entries[key] ?: return true
        val now = clock()
        when {
            e.openUntil == 0L -> true
            now < e.openUntil -> false
            // Cool-down over: let exactly one call through to test it (another, if that one
            // somehow never came back).
            e.probing && now - e.probeStarted < PROBE_LIMIT_MS -> false
            else -> { e.probing = true; e.probeStarted = now; true }
        }
    }

    /** A call answered (any HTTP answer that shows the addon is up) after [elapsedMs]. */
    fun success(key: String, elapsedMs: Long) = update(key) { e ->
        e.ewmaMs = e.ewmaMs?.let { it + ALPHA * (elapsedMs - it) } ?: elapsedMs.toDouble()
        e.samples++
        e.failuresInRow = 0
        e.trips = 0
        e.openUntil = 0L
        e.probing = false
        e.lastError = null
    }

    /**
     * Our caller stopped waiting after [elapsedMs] (e.g. a search moved on). Not a failure, but the
     * addon took at least that long: counted as a sample so its time limit grows next time.
     */
    fun gaveUpAfter(key: String, elapsedMs: Long) = update(key) { e ->
        val prev = e.ewmaMs ?: return@update
        if (elapsedMs > prev) e.ewmaMs = prev + ALPHA * (elapsedMs - prev)
    }

    /** A call failed (no answer, a server error or a broken reply), after any retries. */
    fun failure(key: String, error: String, offline: Boolean = false) = update(key) { e ->
        e.lastError = error
        if (offline) { e.probing = false; return@update }
        e.failuresInRow++
        if (e.probing || e.failuresInRow >= TRIP_AFTER) {
            e.trips++
            val cool = (COOL_DOWN_MS shl (e.trips - 1).coerceAtMost(4)).coerceAtMost(MAX_COOL_DOWN_MS)
            e.openUntil = clock() + cool
        }
        e.probing = false
    }

    /**
     * How long to give [key] for one call: [baseMs] normally, more (up to [maxMs]) for an addon
     * that usually takes a while, so it isn't cut off just before it would have answered.
     */
    fun budget(key: String, baseMs: Long, maxMs: Long): Long = synchronized(this) {
        val typical = entries[key]?.takeIf { it.samples >= 1 }?.ewmaMs ?: return baseMs
        (typical * SLACK).toLong().coerceIn(baseMs, maxOf(baseMs, maxMs))
    }

    /**
     * A call to [key] ended without an answer either way (cancelled because its caller moved on,
     * or refused): if it was the test call, the next call may test again.
     */
    fun ended(key: String) = synchronized(this) { entries[key]?.let { if (it.probing) { it.probing = false; publish() } } }

    /** Forget what's known about [key] (e.g. the addon was reinstalled). */
    fun reset(key: String) = synchronized(this) { entries.remove(key); publish() }

    fun statusOf(key: String): Status? = _status.value[key]

    private fun update(key: String, block: (Entry) -> Unit) = synchronized(this) {
        block(entries.getOrPut(key) { Entry() })
        publish()
    }

    private fun publish() {
        val now = clock()
        _status.value = entries.mapValues { (_, e) ->
            val down = e.openUntil > now || e.probing
            val typical = e.ewmaMs?.toLong()
            Status(
                state = when {
                    down -> State.DOWN
                    typical != null && typical >= SLOW_MS -> State.SLOW
                    else -> State.OK
                },
                typicalMs = typical,
                lastError = e.lastError,
                downUntil = e.openUntil.takeIf { down },
            )
        }
    }

    companion object {
        const val TRIP_AFTER = 3
        private const val PROBE_LIMIT_MS = 60_000L
        const val COOL_DOWN_MS = 30_000L
        const val MAX_COOL_DOWN_MS = 5 * 60_000L
        /** Usual answer time from which an addon counts as slow in Settings. */
        const val SLOW_MS = 4_000L
        private const val ALPHA = 0.3
        /** Time limit = this many times the usual answer time (within the base and max). */
        private const val SLACK = 3.0
    }
}

/** Settings' line for an addon's [AddonHealth.Status], or null when there's nothing to say. */
object AddonHealthText {
    fun of(st: AddonHealth.Status): String? = when (st.state) {
        AddonHealth.State.OK -> null
        AddonHealth.State.SLOW -> "Slow to answer (usually about ${((st.typicalMs ?: 0) + 500) / 1000} s), so it's given extra time instead of being cut off."
        AddonHealth.State.DOWN -> "Not responding" + (st.lastError?.let { " ($it)" } ?: "") +
            ". Kinostash skips it for now and tries it again by itself."
    }
}

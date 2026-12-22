package app.kinostash.android.player

import androidx.compose.runtime.mutableStateOf
import app.kinostash.android.ui.appState

/**
 * The player's sleep timer, shared by both players and kept across episodes (Up next keeps it):
 * pause after a number of minutes, or stop at the end of the current episode instead of playing
 * the next one.
 */
object SleepTimer {
    sealed interface Mode {
        data class At(val endsAtMs: Long) : Mode
        data object EndOfEpisode : Mode
    }

    val CHOICES_MIN = listOf(15, 30, 45, 60, 90)
    private const val STALE_MS = 60_000L

    val mode = appState { mutableStateOf<Mode?>(null) }

    fun setMinutes(min: Int, now: Long = System.currentTimeMillis()) { mode.value = Mode.At(now + min * 60_000L) }
    fun setEndOfEpisode() { mode.value = Mode.EndOfEpisode }
    fun cancel() { mode.value = null }

    val stopsAfterEpisode: Boolean get() = mode.value == Mode.EndOfEpisode

    /** True once when a timed sleep is due (the timer is then off): the player should pause. */
    fun consumeIfDue(now: Long = System.currentTimeMillis()): Boolean {
        val m = mode.value as? Mode.At ?: return false
        if (now < m.endsAtMs) return false
        mode.value = null
        // Players check several times a second; long overdue means it ran out while nothing was
        // playing (the player was closed), so it's dropped instead of pausing the next video.
        return now - m.endsAtMs < STALE_MS
    }

    /** The episode ended: true if the timer says stop here (the timer is then off). */
    fun consumeEndOfEpisode(): Boolean {
        if (!stopsAfterEpisode) return false
        mode.value = null
        return true
    }

    /** "Sleep in 23m", "Sleep in 1h 05m", "Stops after this episode"; null when off. */
    fun label(now: Long = System.currentTimeMillis()): String? = when (val m = mode.value) {
        null -> null
        Mode.EndOfEpisode -> "Stops after this episode"
        is Mode.At -> {
            val min = ((m.endsAtMs - now).coerceAtLeast(0) + 59_999) / 60_000
            if (min >= 60) "Sleep in %dh %02dm".format(min / 60, min % 60) else "Sleep in ${min}m"
        }
    }
}

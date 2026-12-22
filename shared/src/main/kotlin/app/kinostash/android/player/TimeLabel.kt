package app.kinostash.android.player

import androidx.compose.runtime.mutableIntStateOf
import app.kinostash.android.Core
import app.kinostash.android.ui.appState

/**
 * The time at the right of the seek bar. Tap it to switch between the full length, the time left
 * ("−42:10") and when it ends ("Ends 22:41", counting the playback speed). The choice is remembered.
 */
object TimeLabel {
    private const val MODES = 3
    private val mode = appState { mutableIntStateOf(-1) }

    private fun current(): Int {
        if (mode.intValue < 0) mode.intValue = runCatching { Core.platform.prefs("player_ui").getInt("time_label", 0) }.getOrDefault(0)
        return mode.intValue
    }

    fun next() {
        mode.intValue = (current() + 1) % MODES
        runCatching { Core.platform.prefs("player_ui").edit().putInt("time_label", mode.intValue).apply() }
    }

    fun text(positionMs: Long, durationMs: Long, speed: Float = 1f, now: Long = System.currentTimeMillis()): String {
        if (durationMs <= 0) return fmtTime(0)
        val left = ((durationMs - positionMs).coerceAtLeast(0) / speed.coerceAtLeast(0.1f)).toLong()
        return when (current()) {
            1 -> "−" + fmtTime(left)
            2 -> "Ends " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now + left))
            else -> fmtTime(durationMs)
        }
    }

    fun fmtTime(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}

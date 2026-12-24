package app.kinostash.android.player.styled

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.kinostash.android.data.ProblemLog

/**
 * libass reads fonts and text that strangers made. Should it ever take the whole app down over a film's subtitles, that film gets its
 * words plain from then on, instead of the app closing each time.
 */
internal class CrashGuard(private val context: Context) {
    private val kept by lazy { context.getSharedPreferences("styled_subtitles", Context.MODE_PRIVATE) }
    @Volatile private var film = ""
    @Volatile private var marked = false

    /** This film is on now. True when it's one of those. */
    fun film(name: String): Boolean {
        film = name
        // It was on, with these subtitles, when the app ended last time.
        kept.getString(ON, null)?.takeIf { !marked }?.let { last ->
            val bad = if (crashed()) (list() + last).takeLast(50) else list()
            kept.edit().remove(ON).putString(BAD, bad.joinToString("\n")).apply()
            if (last in bad) ProblemLog.record("Subtitles", "The app closed while it drew the subtitles of this film as they were made. They're plain for it from now on.")
        }
        return name in list()
    }

    private fun list() = kept.getString(BAD, "").orEmpty().split('\n').filter { it.isNotEmpty() }

    private fun crashed(): Boolean = if (Build.VERSION.SDK_INT < 30) true else runCatching {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()?.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
    }.getOrDefault(false)

    /** They're being drawn. (Written down at once: if it goes wrong there's no time for it.) */
    fun on() { if (!marked && film.isNotEmpty()) { marked = true; kept.edit().putString(ON, film).commit() } }

    fun off() { if (marked) { marked = false; kept.edit().remove(ON).apply() } }

    private companion object { const val ON = "on"; const val BAD = "bad" }
}

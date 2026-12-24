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
            // (Android 9 and 10 don't say why an app ended: there it takes two times, as it could have been anything.)
            val crashed = if (Build.VERSION.SDK_INT >= 30) crashed() else last in list(ONCE)
            val e = kept.edit().remove(ON)
            if (crashed) {
                e.putString(BAD, (list(BAD) + last).distinct().takeLast(50).joinToString("\n"))
                ProblemLog.record("Subtitles", "The app closed while it drew the subtitles of this film as they were made. They're plain for it from now on.")
            } else if (Build.VERSION.SDK_INT < 30) e.putString(ONCE, (list(ONCE) + last).distinct().takeLast(50).joinToString("\n"))
            e.apply()
            return name == last && crashed || name in list(BAD)
        }
        return name in list(BAD)
    }

    private fun list(which: String) = kept.getString(which, "").orEmpty().split('\n').filter { it.isNotEmpty() }

    @androidx.annotation.RequiresApi(30)
    private fun crashed(): Boolean = runCatching {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()?.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
    }.getOrDefault(false)

    /** They're being drawn. (Written down at once: if it goes wrong there's no time for it.) */
    fun on() { if (!marked && film.isNotEmpty()) { marked = true; kept.edit().putString(ON, film).commit() } }

    fun off() { if (marked) { marked = false; kept.edit().remove(ON).apply() } }

    private companion object { const val ON = "on"; const val BAD = "bad"; const val ONCE = "once" }
}

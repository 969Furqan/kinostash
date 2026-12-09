package app.kinostash.android.downloads

import java.time.LocalTime

/**
 * Download hours: downloads only run between [from] and [until] o'clock (e.g. 1 → 7 for an
 * off-peak or unmetered night window), waiting the rest of the day. A window may run past midnight
 * (23 → 6); the same hour for both means any time.
 */
object DownloadWindow {
    fun allows(from: Int, until: Int, now: LocalTime): Boolean {
        if (from == until) return true
        val h = now.hour
        return if (from < until) h in from until until else h >= from || h < until
    }

    fun clock(hour: Int) = "%02d:00".format(((hour % 24) + 24) % 24)

    /** "01:00–07:00" */
    fun label(from: Int, until: Int) = "${clock(from)}–${clock(until)}"

    /** Whether the user's window lets downloads run right now. */
    fun open(now: LocalTime = LocalTime.now()): Boolean {
        val s = app.kinostash.android.Core.settings
        return !s.downloadWindowOn || allows(s.downloadFrom, s.downloadUntil, now)
    }
}

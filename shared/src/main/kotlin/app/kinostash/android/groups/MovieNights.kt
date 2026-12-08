package app.kinostash.android.groups

import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** A planned movie night: what, when (epoch ms), and who planned it. The title downloads to everyone beforehand. */
data class MovieNight(
    val id: String, val meta: DownloadMeta, val stream: StreamItem?, val at: Long, val by: String, val byName: String,
) {
    /** Still worth listing: upcoming, or started less than 3 hours ago. */
    fun current(now: Long) = now < at + 3 * 3600_000L
    /** Start the party from 30 minutes before. */
    fun canStart(now: Long) = now >= at - 30 * 60_000L && current(now)
}

/** Times to pick from when planning, and how a planned time reads. */
object NightTimes {
    /**
     * A few sensible choices: tonight at 8 and 9 PM (while still ahead), tomorrow at 8 PM,
     * the coming Friday and Saturday at 8 PM, and "In 1 hour".
     */
    fun options(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, Long>> {
        val t = Instant.ofEpochMilli(now).atZone(zone)
        val today = t.toLocalDate()
        fun at(d: LocalDate, h: Int) = ZonedDateTime.of(d, LocalTime.of(h, 0), zone).toInstant().toEpochMilli()
        val out = mutableListOf<Pair<String, Long>>()
        out += "In 1 hour" to (now + 3600_000L) / 60_000 * 60_000
        listOf(20, 21).forEach { h -> if (at(today, h) > now + 30 * 60_000) out += "Tonight, ${hour(h)}" to at(today, h) }
        out += "Tomorrow, 8 PM" to at(today.plusDays(1), 20)
        listOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY).forEach { d ->
            val day = today.with(TemporalAdjusters.next(d))
            if (day.isAfter(today.plusDays(1))) out += "${d.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}, 8 PM" to at(day, 20)
        }
        return out
    }

    /** "Tonight 8:00 PM", "Tomorrow 9:30 PM", "Sat 12 Dec, 8:00 PM". */
    fun label(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val time = "%d:%02d %s".format((t.hour + 11) % 12 + 1, t.minute, if (t.hour < 12) "AM" else "PM")
        val day = when (t.toLocalDate()) {
            today -> if (t.hour >= 17) "Tonight" else "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + t.dayOfMonth + " " + t.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + ","
        }
        return "$day $time"
    }

    /** "in 2 h 15 min", "in 5 min", "now", "started 20 min ago". */
    fun until(at: Long, now: Long): String {
        val m = (at - now) / 60_000
        return when {
            m in 0..0 -> "now"
            m < 0 -> "started ${-m} min ago"
            m < 60 -> "in $m min"
            m < 24 * 60 -> "in ${m / 60} h" + (if (m % 60 != 0L) " ${m % 60} min" else "")
            else -> "in ${m / (24 * 60)} day${if (m >= 48 * 60) "s" else ""}"
        }
    }

    private fun hour(h: Int) = "${(h + 11) % 12 + 1} ${if (h < 12) "AM" else "PM"}"

    /** Reminders due at [now] for [night] that haven't been shown ([shown] holds "<id>:soon" / "<id>:now"). */
    fun dueReminders(night: MovieNight, now: Long, shown: Set<String>): List<String> {
        val out = mutableListOf<String>()
        if (now >= night.at - 15 * 60_000L && now < night.at && "${night.id}:soon" !in shown) out += "${night.id}:soon"
        if (now >= night.at && now < night.at + 30 * 60_000L && "${night.id}:now" !in shown) out += "${night.id}:now"
        return out
    }
}

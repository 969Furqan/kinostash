package app.kinostash.android.data

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Upcoming episodes as an iCalendar (.ics) file, for Google Calendar, Outlook, Apple Calendar…
 * Episodes with a release time get a one-hour event at that time; those released "on a date"
 * (midnight UTC, as most metadata gives it) become all-day events. Stable UIDs, so importing
 * again updates the same events instead of adding copies.
 */
object CalendarExport {
    const val MIME = "text/calendar"
    const val FILE_NAME = "kinostash-episodes.ics"
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)

    /** Episodes from today on (a day's grace, so tonight's is still in). */
    fun upcoming(releases: List<EpisodeRelease>, now: Long): List<EpisodeRelease> =
        releases.filter { it.releasedAt >= now - 86_400_000L }.sortedBy { it.releasedAt }

    fun ics(releases: List<EpisodeRelease>, now: Long): String {
        val lines = mutableListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Kinostash//Episodes//EN", "CALSCALE:GREGORIAN", "X-WR-CALNAME:Kinostash episodes")
        upcoming(releases, now).forEach { r ->
            val at = Instant.ofEpochMilli(r.releasedAt)
            val dateOnly = r.releasedAt % 86_400_000L == 0L
            lines += "BEGIN:VEVENT"
            lines += "UID:${r.videoId.replace(Regex("[^A-Za-z0-9:._-]"), "_")}@kinostash"
            lines += "DTSTAMP:${STAMP.format(Instant.ofEpochMilli(now))}"
            if (dateOnly) {
                lines += "DTSTART;VALUE=DATE:${DAY.format(at)}"
                lines += "DTEND;VALUE=DATE:${DAY.format(at.plusSeconds(86_400))}"
            } else {
                lines += "DTSTART:${STAMP.format(at)}"
                lines += "DTEND:${STAMP.format(at.plusSeconds(3_600))}"
            }
            val title = listOf(r.showName, r.code).filter { it.isNotBlank() }.joinToString(" ")
            lines += "SUMMARY:${escape(if (r.title.isNotBlank() && r.title != r.code) "$title · ${r.title}" else title)}"
            lines += "DESCRIPTION:${escape("New episode of ${r.showName} (from your Kinostash library)")}"
            lines += "TRANSP:TRANSPARENT"
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"
        return lines.joinToString("\r\n") { fold(it) } + "\r\n"
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")

    /** Lines longer than 75 bytes continue on the next line after a space (RFC 5545). */
    internal fun fold(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= 75) return line
        val out = StringBuilder(); var bytes = 0
        var i = 0
        while (i < line.length) {
            // Whole characters only: never split an emoji (surrogate pair) or a UTF-8 sequence.
            val cp = line.codePointAt(i); val ch = String(Character.toChars(cp))
            val n = ch.toByteArray(Charsets.UTF_8).size
            if (bytes + n > 75) { out.append("\r\n "); bytes = 1 }
            out.append(ch); bytes += n
            i += ch.length
        }
        return out.toString()
    }
}

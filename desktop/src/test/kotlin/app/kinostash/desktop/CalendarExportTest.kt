package app.kinostash.desktop

import app.kinostash.android.data.CalendarExport
import app.kinostash.android.data.EpisodeRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarExportTest {
    private val day = 86_400_000L
    private val now = 1_765_000_000_000L - 1_765_000_000_000L % day + 12 * 3_600_000L // noon UTC

    @Test fun eventsForUpcomingEpisodes() {
        val r = listOf(
            EpisodeRelease("tt1", "Severance", null, "tt1:2:3", 2, 3, "Who Is Alive?", now - now % day + day), // a date: all-day
            EpisodeRelease("tt2", "The Show, Again", null, "tt2:1:1", 1, 1, "S1E1", now + 3 * day + 3_600_000L), // a time
            EpisodeRelease("tt3", "Old", null, "tt3:1:1", 1, 1, "Old one", now - 5 * day),
        )
        val ics = CalendarExport.ics(r, now)
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\n"))
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"))
        assertEquals(2, Regex("BEGIN:VEVENT").findAll(ics).count())
        assertTrue(ics.contains("SUMMARY:Severance S2E3 · Who Is Alive?"))
        assertTrue(ics.contains("DTSTART;VALUE=DATE:"))
        assertTrue(ics.contains("SUMMARY:The Show\\, Again S1E1\r\n")) // escaped comma, no repeated code
        assertTrue(ics.contains("UID:tt1:2:3@kinostash"))
        assertFalse(ics.contains("Old one"))
    }

    @Test fun longLinesFold() {
        val folded = CalendarExport.fold("SUMMARY:" + "x".repeat(100))
        assertTrue(folded.split("\r\n").all { it.toByteArray().size <= 75 })
        assertEquals("SUMMARY:" + "x".repeat(100), folded.replace("\r\n ", ""))
    }
}

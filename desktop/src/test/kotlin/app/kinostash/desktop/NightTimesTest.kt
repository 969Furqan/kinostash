package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.groups.MovieNight
import app.kinostash.android.groups.NightTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class NightTimesTest {
    private val zone = ZoneId.of("Asia/Karachi")
    private fun t(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()

    @Test fun optionsOnATuesdayAfternoon() {
        val now = t(2026, 12, 8, 15) // Tuesday
        val labels = NightTimes.options(now, zone).map { it.first }
        assertEquals(listOf("In 1 hour", "Tonight, 8 PM", "Tonight, 9 PM", "Tomorrow, 8 PM", "Friday, 8 PM", "Saturday, 8 PM"), labels)
        assertEquals(t(2026, 12, 11, 20), NightTimes.options(now, zone).first { it.first == "Friday, 8 PM" }.second)
    }

    @Test fun lateEveningSkipsTonight() {
        val labels = NightTimes.options(t(2026, 12, 8, 20, 45), zone).map { it.first }
        assertTrue("Tonight, 8 PM" !in labels && "Tonight, 9 PM" !in labels)
    }

    @Test fun labelsAndCountdown() {
        val now = t(2026, 12, 8, 15)
        assertEquals("Tonight 8:00 PM", NightTimes.label(t(2026, 12, 8, 20), now, zone))
        assertEquals("Tomorrow 9:30 PM", NightTimes.label(t(2026, 12, 9, 21, 30), now, zone))
        assertEquals("Sat 12 Dec, 8:00 PM", NightTimes.label(t(2026, 12, 12, 20), now, zone))
        assertEquals("in 5 h", NightTimes.until(t(2026, 12, 8, 20), now))
        assertEquals("in 12 min", NightTimes.until(now + 12 * 60_000, now))
        assertEquals("started 20 min ago", NightTimes.until(now - 20 * 60_000, now))
    }

    @Test fun remindersOnceEach() {
        val n = MovieNight("n1", DownloadMeta("Film", null, "movie", "tt1", "tt1", "Film"), null, 10_000_000L, "a", "Ann")
        assertEquals(emptyList<String>(), NightTimes.dueReminders(n, n.at - 20 * 60_000, emptySet()))
        assertEquals(listOf("n1:soon"), NightTimes.dueReminders(n, n.at - 10 * 60_000, emptySet()))
        assertEquals(emptyList<String>(), NightTimes.dueReminders(n, n.at - 5 * 60_000, setOf("n1:soon")))
        assertEquals(listOf("n1:now"), NightTimes.dueReminders(n, n.at + 60_000, setOf("n1:soon")))
        assertTrue(n.canStart(n.at - 10 * 60_000) && !n.canStart(n.at - 60 * 60_000))
    }
}

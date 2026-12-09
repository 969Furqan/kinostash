package app.kinostash.desktop

import app.kinostash.android.ui.episodeDate
import app.kinostash.android.ui.formatRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class EpisodeDateTest {
    private val day = 24 * 3600_000L
    private val now = 1_800_000_000_000L

    @Test fun oldEpisodesShowJustTheDay() = assertFalse(episodeDate(now - 30 * day, now).contains(":"))
    @Test fun recentAndUpcomingKeepTheTime() {
        assertEquals(formatRelease(now - 2 * day), episodeDate(now - 2 * day, now))
        assertEquals(formatRelease(now + 3 * day), episodeDate(now + 3 * day, now))
    }
}

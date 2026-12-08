package app.kinostash.desktop

import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.ui.NavBadges
import org.junit.Test
import org.junit.Assert.assertEquals
import java.time.ZoneOffset

class NavBadgesTest {
    private fun ep(n: Int, at: Long) = EpisodeRelease("s", "Show", null, "s:1:$n", 1, n, "E$n", at)

    @Test fun countsTodaysUnwatchedEpisodesOnly() {
        val day = 86_400_000L
        val now = 100 * day + 12 * 3_600_000 // noon UTC
        val list = listOf(ep(1, 100 * day + 1), ep(2, 100 * day + 23 * 3_600_000), ep(3, 99 * day + 23 * 3_600_000), ep(4, 101 * day))
        assertEquals(2, NavBadges.episodesToday(list, emptySet(), now, ZoneOffset.UTC))
        assertEquals(1, NavBadges.episodesToday(list, setOf("s:1:1"), now, ZoneOffset.UTC))
    }
}

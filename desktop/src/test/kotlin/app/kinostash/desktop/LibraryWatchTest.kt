package app.kinostash.desktop

import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.LibraryWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryWatchTest {
    private val now = 1_000_000L
    private fun ep(n: Int, at: Long) = EpisodeRelease("s", "Show", null, "s:1:$n", 1, n, "E$n", at)
    private val show = LibraryItem("s", "series", "Show", null, 0)
    private val movie = LibraryItem("m", "movie", "Movie", null, 0)

    @Test fun seriesIsWatchedWhenEveryAiredEpisodeIs() {
        val rel = listOf(ep(1, 10), ep(2, 20), ep(3, now + 1)) // E3 hasn't aired
        val st = LibraryWatch.states(listOf(show), rel, setOf("s:1:1", "s:1:2"), emptyMap(), now)["s"]!!
        assertTrue(st.watched); assertEquals("Watched", st.label)
    }

    @Test fun partlyWatchedSeriesCountsWhatsLeft() {
        val st = LibraryWatch.states(listOf(show), listOf(ep(1, 10), ep(2, 20), ep(3, 30)), setOf("s:1:1"), emptyMap(), now)["s"]!!
        assertFalse(st.watched); assertTrue(st.started)
        assertEquals("2 unwatched", st.label)
        assertEquals(1f / 3, st.progress!!, 0.001f)
    }

    @Test fun movies() {
        assertTrue(LibraryWatch.states(listOf(movie), emptyList(), setOf("m"), emptyMap(), now)["m"]!!.watched)
        val half = LibraryWatch.states(listOf(movie), emptyList(), emptySet(), mapOf("m" to 0.4f), now)["m"]!!
        assertEquals("40% watched", half.label)
        assertEquals(null, LibraryWatch.states(listOf(movie), emptyList(), emptySet(), emptyMap(), now)["m"]!!.label)
    }
}

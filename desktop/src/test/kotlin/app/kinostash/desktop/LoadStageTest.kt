package app.kinostash.desktop

import app.kinostash.android.data.MetaDetail
import app.kinostash.android.ui.LoadStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadStageTest {
    @Test fun stagesFromStatus() {
        val t = LoadStage.steps(torrent = true, local = false)
        assertEquals(0, LoadStage.of("Starting streaming server…", t))
        assertEquals(1, LoadStage.of("Finding peers…", t))
        assertEquals(2, LoadStage.of(null, t))
        // The player's torrent status lines while it waits.
        assertEquals(1, LoadStage.of("Finding people sharing this…", t))
        assertEquals(1, LoadStage.of("Waiting for data · 22 people connected", t))
        assertEquals(1, LoadStage.of("Reconnecting to find more people sharing this…", t))
        assertEquals(2, LoadStage.of("22 connected · 32.0 KB/s", t))
        val d = LoadStage.steps(torrent = false, local = false)
        assertEquals(1, LoadStage.of(null, d))
        assertEquals(listOf("Opening"), LoadStage.steps(torrent = true, local = true))
        assertTrue(LoadStage.opening(2, 3) > LoadStage.opening(0, 3))
    }

    @Test fun factsToReadWhileWaiting() {
        val m = MetaDetail("tt1", "movie", "Inception", null, null, null, null, "2010", "148 min", listOf("Action", "Sci-Fi"), "8.8", emptyList(),
            cast = listOf("Leonardo DiCaprio", "Joseph Gordon-Levitt", "Elliot Page", "Tom Hardy"), director = listOf("Christopher Nolan"))
        assertEquals(
            listOf("Picking up at 42:10", "2010 · 148 min · Action, Sci-Fi", "★ 8.8 on IMDb", "Directed by Christopher Nolan", "With Leonardo DiCaprio, Joseph Gordon-Levitt, Elliot Page"),
            LoadStage.facts(m, 42 * 60_000L + 10_000),
        )
        assertEquals(emptyList<String>(), LoadStage.facts(null, 0))
    }
}

package app.kinostash.desktop

import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.Library
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.LibraryWatch
import app.kinostash.android.data.Profiles
import app.kinostash.android.data.Ratings
import app.kinostash.android.data.SearchHistory
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import app.kinostash.android.player.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.system.measureTimeMillis
import app.kinostash.android.platform.writeAtomic

/**
 * Stress and robustness: big libraries and histories stay fast, damaged files don't crash the app,
 * and the stores hold up under many writers at once.
 */
class StressTest {
    private fun bigLibrary(nSeries: Int, nMovies: Int): Triple<List<LibraryItem>, List<EpisodeRelease>, Set<String>> {
        val items = (0 until nSeries).map { LibraryItem("tt$it", "series", "Series $it", null, it.toLong()) } +
            (0 until nMovies).map { LibraryItem("mv$it", "movie", "Movie $it", null, it.toLong()) }
        val releases = (0 until nSeries).flatMap { s -> (1..40).map { e -> EpisodeRelease("tt$s", "S", null, "tt$s:1:$e", 1, e, "E$e", 1_000L + e) } }
        val watched = (0 until nSeries).flatMap { s -> (1..20).map { e -> "tt$s:1:$e" } }.toSet() + (0 until nMovies step 2).map { "mv$it" }
        return Triple(items, releases, watched)
    }

    @Test fun bigLibraryWatchStatesAreFast() {
        val (items, releases, watched) = bigLibrary(2_000, 3_000) // 80k episodes, 40k watched
        val inProgress = mapOf("mv1" to 0.4f)
        LibraryWatch.states(items, releases, watched, inProgress) // warm up
        val t = measureTimeMillis { repeat(3) { LibraryWatch.states(items, releases, watched, inProgress) } } / 3
        val s = LibraryWatch.states(items, releases, watched, inProgress)
        assertEquals("20 unwatched", s["tt5"]!!.label)
        assertEquals("40% watched", s["mv1"]!!.label)
        assertTrue("watch states took $t ms for 5000 titles", t < 400)
    }

    @Test fun hugeSubtitleFiles() {
        val text = buildString {
            for (i in 0 until 30_000) {
                val a = i * 2_000L; val b = a + 1_500
                fun f(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
                append(i + 1).append('\n').append(f(a)).append(" --> ").append(f(b)).append('\n').append("<i>Line $i</i>\n\n")
            }
            append("garbage without times\n\n99\n00:00:01,000 --> \n\n")
        }
        lateinit var cues: List<app.kinostash.android.player.Cue>
        val parse = measureTimeMillis { cues = SubtitleParser.parse(text) }
        assertEquals(30_000, cues.size)
        assertEquals("Line 15000", SubtitleParser.at(cues, 15_000 * 2_000L + 100).single().text)
        val lookups = measureTimeMillis { repeat(100_000) { SubtitleParser.at(cues, (it * 613L) % 60_000_000) } }
        assertTrue("parse $parse ms", parse < 3_000)
        assertTrue("100k lookups $lookups ms", lookups < 1_500)
    }

    @Test fun damagedFilesDontCrash() {
        val p = TestPlatform("damaged")
        val junk = listOf("", "{", "[{\"id\":", "null", "\u0000\u0001garbage", "[1,2,3]", "{\"a\":[}")
        for (j in junk) {
            for (name in listOf("library.json", "library_categories.json", "watch_history.json", "ratings.json", "search_history.json", "last_streams.json", "series_schedule.json"))
                File(p.filesDir, name).writeText(j)
            Library(p); WatchHistory(p); Ratings(p); SearchHistory(p); app.kinostash.android.data.LastStreams(p)
            p.prefs("profiles").edit().putString("list", j).putString("current", j).commit()
            val profiles = Profiles(p)
            assertEquals(1, profiles.all.size) // falls back to the first profile
            profiles.platformFor()
        }
    }

    @Test fun manyWritersAtOnce() {
        val p = TestPlatform("writers")
        val lib = Library(p)
        val hist = WatchHistory(p)
        val threads = (0 until 8).map { t ->
            Thread {
                repeat(200) { i ->
                    val id = "tt${t}_$i"
                    lib.add(LibraryItem(id, "movie", id, null, i.toLong()))
                    // Every other one watched to the end (kept forever); the rest are resume points (capped).
                    val pos = if (i % 2 == 0) 6_000_000L else 60_000L * (1 + i % 50)
                    hist.update(WatchEntry(id, id, "movie", id, null, null, pos, 6_000_000, System.nanoTime()), force = i % 10 == 0)
                    if (i % 3 == 0) lib.remove(id)
                }
            }
        }
        val t = measureTimeMillis { threads.forEach { it.start() }; threads.forEach { it.join() } }
        assertEquals(8 * 133, lib.items.value.size)
        assertEquals(8 * 100, hist.entries.value.count { it.finished })
        assertEquals(500, hist.entries.value.count { !it.finished })
        // What was written can be read back.
        assertEquals(lib.items.value.size, Library(p).items.value.size)
        assertTrue("8 writers took $t ms", t < 40_000)
    }

    @Test fun savesAreWholeOrNothing() {
        val dir = java.nio.file.Files.createTempDirectory("atomic").toFile()
        val f = File(dir, "library.json")
        f.writeText("old")
        repeat(50) { i -> f.writeAtomic("[$i]") }
        assertEquals("[49]", f.readText())
        assertEquals(listOf("library.json"), dir.list()!!.toList()) // no temporary files left behind
        // Many threads saving the same file: it always ends up one complete version.
        val threads = (0 until 8).map { t -> Thread { repeat(50) { f.writeAtomic("x".repeat(10_000) + t) } } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertTrue(f.readText().length == 10_001)
        assertEquals(1, dir.list()!!.size)
    }
}

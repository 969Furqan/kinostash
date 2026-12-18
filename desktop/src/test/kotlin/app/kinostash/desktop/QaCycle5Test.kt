package app.kinostash.desktop

import app.kinostash.android.data.Backup
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.Library
import app.kinostash.android.data.Profiles
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import app.kinostash.android.player.PlaybackRecovery
import app.kinostash.android.player.PlaybackRecovery.Action
import app.kinostash.android.player.PlaybackRecovery.Sample
import app.kinostash.android.player.SourceFallback
import app.kinostash.android.player.SwarmStats
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QaCycle5Test {
    /** A backup made by one person restores into that person's data, leaving everyone else's alone. */
    @Test fun backupRoundTripPerProfile() {
        val device = TestPlatform("backup")
        val profiles = Profiles(device)
        val main = profiles.platformFor()
        val anna = profiles.add("Anna").let { profiles.platformFor(it) }
        WatchHistory(main).update(WatchEntry("m1", "m1", "movie", "Mine", null, null, 6_000_000, 6_000_000, 1), force = true)
        WatchHistory(anna).update(WatchEntry("a1", "a1", "movie", "Hers", null, null, 6_000_000, 6_000_000, 1), force = true)
        Library(anna).add(LibraryItem("a2", "movie", "Saved", null, 1))
        val text = Backup.export(anna)
        // Anna's things are lost…
        java.io.File(anna.profileDir, "watch_history.json").delete(); java.io.File(anna.profileDir, "library.json").delete()
        assertTrue(WatchHistory(anna).entries.value.isEmpty())
        // …and come back from her backup, into her data only.
        assertTrue(Backup.restore(anna, text))
        assertEquals(listOf("a1"), WatchHistory(anna).entries.value.map { it.videoId })
        assertEquals(listOf("a2"), Library(anna).items.value.map { it.id })
        assertEquals(listOf("m1"), WatchHistory(main).entries.value.map { it.videoId })
    }

    /**
     * Thousands of random playback situations: recovery never switches more than its limit, never
     * goes back to a copy already tried, never acts on a downloaded file, and never throws.
     */
    @Test fun recoveryFuzz() = runBlocking {
        val rnd = Random(42)
        var totalSwitches = 0; var totalReconnects = 0
        repeat(300) { round ->
            var t = 1_000_000L
            val copies = (0 until rnd.nextInt(0, 8)).map { i ->
                val q = listOf("2160p", "1080p", "720p", "480p", "")[rnd.nextInt(5)]
                if (rnd.nextBoolean()) StreamItem("A", q, "x 👤 ${rnd.nextInt(0, 500)}", "h$round$i", 0, null, emptyList(), null)
                else StreamItem("A", q, "x", null, null, "https://cdn/$round/$i.mkv", emptyList(), null)
            }
            val r = PlaybackRecovery(streams = { copies }, autoSwitch = { rnd.nextInt(10) > 0 }, pref = { QualityPref.of(VideoQuality.P1080) }, now = { t })
            val first = copies.firstOrNull() ?: StreamItem("A", "1080p", "x", "start$round", 0, null, emptyList(), null)
            val online = rnd.nextInt(6) > 0
            r.beginSource(first, online)
            val used = mutableSetOf(SourceFallback.key(first))
            var switches = 0
            var pos = 0L
            repeat(600) {
                t += 1000
                val playing = rnd.nextInt(10) > 2
                val buffering = rnd.nextInt(10) > 6
                if (playing && !buffering) pos += 1000
                if (rnd.nextInt(80) == 0) pos += rnd.nextLong(-60_000, 600_000).coerceAtLeast(-pos)
                val a = if (rnd.nextInt(150) == 0) r.onError(started = pos > 0, network = rnd.nextBoolean())
                else r.tick(Sample(playing, buffering, started = pos > 0 || rnd.nextInt(30) == 0, positionMs = pos,
                    swarm = if (rnd.nextBoolean()) SwarmStats(rnd.nextInt(0, 30), rnd.nextLong(0, 3_000_000)) else null))
                if (a is Action.Switch) {
                    assertTrue("switched though offline/downloaded", online)
                    val k = SourceFallback.key(a.stream)
                    assertTrue("went back to a copy already tried ($k)", k !in used)
                    used += k; switches++
                    assertTrue("more than ${SourceFallback.MAX_SWITCHES} switches", switches <= SourceFallback.MAX_SWITCHES)
                    r.beginSource(a.stream, true)
                    totalSwitches++
                }
                if (a is Action.Reconnect) totalReconnects++
                if (!online) assertTrue("acted on a downloaded file: $a", a == Action.None || a is Action.NoneLeft)
            }
        }
        println("FUZZ switches=$totalSwitches reconnects=$totalReconnects")
        assertTrue("the fuzz never made recovery act", totalSwitches > 20 && totalReconnects > 5)
    }
}

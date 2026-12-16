package app.kinostash.desktop

import app.kinostash.android.player.EpisodeRef
import app.kinostash.android.player.JumpDetector
import app.kinostash.android.player.SkipLearner
import app.kinostash.android.player.SkipSegment
import app.kinostash.android.player.SkipTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipIntroTest {
    @Test fun episodeIds() {
        assertEquals(EpisodeRef("tt2560140", null, 3, 5), EpisodeRef.parse("tt2560140:3:5"))
        assertEquals(EpisodeRef(null, 7442, null, 12), EpisodeRef.parse("kitsu:7442:12"))
        assertNull(EpisodeRef.parse("tt0111161")) // a movie
    }

    // Real AniSkip answer for Attack on Titan S1E1 (two copies of different lengths voted).
    private val aniskip = """{"found":true,"results":[
        {"interval":{"startTime":47.365,"endTime":137.365},"skipType":"op","episodeLength":1540.061},
        {"interval":{"startTime":1342.795,"endTime":1430.616},"skipType":"ed","episodeLength":1446.9973}]}"""

    @Test fun skipTimesMatchTheCopyBeingPlayed() {
        val full = SkipTimes.parse(aniskip, 1_540_000)
        assertEquals(listOf(SkipSegment(SkipSegment.Kind.INTRO, 47_365, 137_365)), full) // the ending was timed on a shorter copy
        assertEquals(2, SkipTimes.parse(aniskip, 0).size) // length unknown: keep both
        assertEquals(emptyList<SkipSegment>(), SkipTimes.parse("not json", 0))
    }

    private val arm = """[
        {"media":"TV","myanimelist":16498,"kitsu":7442,"themoviedb-season":1},
        {"media":"OVA","myanimelist":18397,"kitsu":7694,"themoviedb-season":0},
        {"media":"TV","myanimelist":38524,"kitsu":41982,"themoviedb-season":3},
        {"media":"TV","myanimelist":35760,"kitsu":13569,"themoviedb-season":3}]"""

    @Test fun seasonsSplitIntoParts() {
        assertEquals(listOf(16498 to 7442), SkipTimes.seasonParts(arm, 1))
        val s3 = SkipTimes.seasonParts(arm, 3)
        assertEquals(listOf(35760 to 13569, 38524 to 41982), s3) // oldest part first
        assertEquals(16498 to 5, SkipTimes.pickPart(listOf(16498 to null), 5))
        val counted = listOf(35760 to 12, 38524 to null)
        assertEquals(35760 to 12, SkipTimes.pickPart(counted, 12))
        assertEquals(38524 to 1, SkipTimes.pickPart(counted, 13)) // S3E13 is part 2's first episode
        assertNull(SkipTimes.pickPart(listOf(35760 to null, 38524 to null), 13)) // can't tell: no guess
    }

    @Test fun introSkipShape() {
        assertTrue(SkipLearner.isIntroSkip(60_000, 150_000))
        assertFalse(SkipLearner.isIntroSkip(60_000, 75_000)) // a nudge
        assertFalse(SkipLearner.isIntroSkip(20 * 60_000L, 21 * 60_000L + 30_000)) // mid-episode
    }

    private fun run(d: JumpDetector, steps: List<Pair<Long, Long>>) = steps.forEach { (pos, at) -> d.sample(pos, at) }

    @Test fun doubleTapsCountAsOneJump() {
        val jumps = mutableListOf<Pair<Long, Long>>()
        val d = JumpDetector { a, b -> jumps += a to b }
        // Plays 0:50 → 0:56, then six quick +15 s taps, then plays on.
        val steps = mutableListOf<Pair<Long, Long>>()
        var t = 0L
        for (p in 50_000L..56_000L step 500) { steps += p to t; t += 500 }
        var p = 56_000L
        repeat(6) { p += 15_000; steps += p to t; t += 500 }
        repeat(10) { p += 500; steps += p to t; t += 500 }
        run(d, steps)
        assertEquals(listOf(56_000L to 146_000L), jumps)
    }

    @Test fun resumingIsNotYourSkip() {
        val jumps = mutableListOf<Pair<Long, Long>>()
        val d = JumpDetector { a, b -> jumps += a to b }
        // Sits at 0:00 while a torrent loads, then the app resumes at 1:30.
        run(d, (0..20).map { 0L to it * 500L } + (0..10).map { 90_000L + it * 500 to 10_500L + it * 500 })
        assertTrue(jumps.isEmpty())
    }

    @Test fun noOfferBeforeTheVideoLoads() {
        runCatching { app.kinostash.android.Core.init(TestPlatform("skip")) }
        val sk = app.kinostash.android.player.SkipSession("tt1", "tt1:1:2", kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        sk.segments.value = listOf(app.kinostash.android.player.SkipSegment(app.kinostash.android.player.SkipSegment.Kind.INTRO, 5_000, 95_000, learned = true))
        // Resuming at 25:00: while it loads the player says 0:00 and doesn't know the length yet.
        assertEquals(null, sk.offer(0, 0))
        assertEquals(null, sk.offer(25 * 60_000L, 50 * 60_000L)) // loaded, past the intro
        // Inside the intro once loaded: offered.
        assertEquals(app.kinostash.android.player.SkipSegment.Kind.INTRO, sk.offer(30_000, 50 * 60_000L)?.kind)
    }
}

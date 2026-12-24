package app.kinostash.desktop

import app.kinostash.android.arrives
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import app.kinostash.android.data.nextIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHistoryTest {
    private fun e(video: String, pos: Long, dur: Long, at: Long) = WatchEntry(video, "tt1", "series", "Show", null, null, pos, dur, at)

    @Test fun dismissKeepsWatchedMarksAndWatchedIdsTrackChanges() {
        val h = WatchHistory(TestPlatform("wh"))
        h.arrives(e("tt1:1:1", 1, 1, 1))
        val now = System.currentTimeMillis() + 1_000
        h.update(e("tt1:1:2", 600_000, 2_400_000, now))
        assertEquals(setOf("tt1:1:1"), h.watchedIds.value)
        assertEquals("tt1", h.continueWatching().single().metaId)

        val before = h.watchedIds.value
        h.update(e("tt1:1:2", 700_000, 2_400_000, now + 1)) // a resume-point save
        assertTrue("watched set unchanged by progress saves", before === h.watchedIds.value || before == h.watchedIds.value)

        val gone = h.dismissContinue("tt1")
        assertTrue(h.continueWatching().isEmpty())
        assertTrue(h.isWatched("tt1:1:1"))
        assertEquals(listOf("tt1:1:2"), gone.map { it.videoId })

        h.restore(gone) // undo
        assertEquals(700_000L, h.positionFor("tt1:1:2"))
        assertEquals("tt1", h.continueWatching().single().metaId)
        h.restore(gone) // twice changes nothing
        assertEquals(1, h.entries.value.count { it.videoId == "tt1:1:2" })
    }

    private val hour = 3_600_000L
    private val order = (1..8).map { "tt1:1:$it" }
    private fun seen(n: Int, hoursAgo: Int) = e("tt1:1:$n", 40 * 60_000, 40 * 60_000, 1_000 * hour - hoursAgo * hour)

    /** What comes next follows what you watched last. (It used to be the one after the furthest you had ever seen: nothing at all, once you had looked at the last one.) */
    @Test fun whatComesNext() {
        assertEquals(null, emptyList<WatchEntry>().nextIn(order))
        assertEquals("tt1:1:4", listOf(seen(1, 9), seen(2, 8), seen(3, 7)).nextIn(order))
        assertEquals("a peek at the last one, then the first", "tt1:1:2", listOf(seen(8, 9), seen(1, 3)).nextIn(order))
        assertEquals("what's been seen is left out", "tt1:1:4", listOf(seen(3, 9), seen(2, 8), seen(1, 3)).nextIn(order))
        assertEquals("the furthest of a list marked at once", "tt1:1:4", (1..3).map { seen(it, 5).copy(updatedAt = 500 * hour - it) }.nextIn(order))
        assertEquals("a mark by hand doesn't say where you are", "tt1:1:3", listOf(seen(2, 9), seen(6, 1).asMark(byHand = true)).nextIn(order))
        assertEquals("unless there's nothing else to go by", "tt1:1:7", listOf(seen(6, 1).asMark(byHand = true)).nextIn(order))
        assertEquals("another device was at the end of the fourth", "tt1:1:5", listOf(seen(7, 9), e("tt1:1:5", 1, 600_000, 999 * hour)).nextIn(order))
        assertEquals("all of it", null, (1..8).map { seen(it, 20 - it) }.nextIn(order))
    }

    @Test fun aGlanceSaysNothing() {
        val p = TestPlatform("wh2"); val h = WatchHistory(p); val now = System.currentTimeMillis()
        val told = mutableListOf<WatchHistory.Change>(); h.onChange = { _, c -> told += c }
        h.update(e("tt1:1:3", 900_000, 2_400_000, now - hour), force = true)
        h.update(e("tt1:1:1", 9_000, 2_400_000, now), force = true) // opened the wrong one, for nine seconds
        assertEquals("tt1:1:3", h.continueWatching().single().videoId)
        assertEquals("nobody else has to know", listOf(WatchHistory.Place.MOVED), told.map { it.place })
        // One that's been watched stays that, and says where you are once you're really in it again.
        h.update(e("tt1:1:3", 2_400_000, 2_400_000, now + 1), force = true)
        h.update(e("tt1:1:3", 9_000, 2_400_000, now + 2), force = true)
        assertTrue(h.isWatched("tt1:1:3") && h.continueWatching().isEmpty())
        h.update(e("tt1:1:3", 300_000, 2_400_000, now + 3), force = true)
        assertTrue(h.isWatched("tt1:1:3")); assertEquals(300_000L, h.continueWatching().single().positionMs)
        assertTrue("also after a restart", WatchHistory(p).let { it.isWatched("tt1:1:3") && it.continueWatching().size == 1 })
    }

    /** Taken off "Continue watching": the episode you were at is the one that comes next then, from its beginning. */
    @Test fun afterTakingAShowOff() {
        val h = WatchHistory(TestPlatform("wh3")); val now = System.currentTimeMillis()
        h.update(e("tt1:1:7", 2_400_000, 2_400_000, now - 5 * hour)); h.update(e("tt1:1:2", 900_000, 2_400_000, now - hour), force = true)
        h.dismissContinue("tt1")
        assertTrue(h.continueWatching().isEmpty()); assertEquals("tt1:1:2", h.of("tt1").nextIn(order))
        assertEquals("not in the list of what you've opened", listOf("tt1:1:7"), h.opened().map { it.videoId })
    }
}

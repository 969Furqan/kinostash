package app.kinostash.desktop

import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHistoryTest {
    private fun e(video: String, pos: Long, dur: Long, at: Long) = WatchEntry(video, "tt1", "series", "Show", null, null, pos, dur, at)

    @Test fun dismissKeepsWatchedMarksAndWatchedIdsTrackChanges() {
        val h = WatchHistory(TestPlatform("wh"))
        h.setWatched(listOf(e("tt1:1:1", 1, 1, 1)), watched = true, notify = false)
        val now = System.currentTimeMillis() + 1_000
        h.update(e("tt1:1:2", 600_000, 2_400_000, now), notify = false)
        assertEquals(setOf("tt1:1:1"), h.watchedIds.value)
        assertEquals("tt1", h.continueWatching().single().metaId)

        val before = h.watchedIds.value
        h.update(e("tt1:1:2", 700_000, 2_400_000, now + 1), notify = false) // a resume-point save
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
}

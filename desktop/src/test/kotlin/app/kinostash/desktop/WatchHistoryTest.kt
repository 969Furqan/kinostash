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

    /** Only the place is written every few seconds: a long list took a TV a second each time, in the middle of the film. */
    @Test fun whilePlayingOnlyThePlaceIsWritten() {
        val p = TestPlatform("wh4"); var now = 1_000_000_000_000L; val h = WatchHistory(p, { now })
        val list = java.io.File(p.profileDir, WatchHistory.FILE); val place = java.io.File(p.profileDir, WatchHistory.PLAYING)
        fun watch(n: Int, minutes: Int, force: Boolean = false) { now += 60_000; h.update(e("tt1:1:$n", minutes * 60_000L, 2_400_000, now), force) }
        fun started() = WatchHistory(p, { now }) // (also when it was killed)
        h.setWatched(listOf(e("tt1:1:1", 1, 1, now)), true)
        watch(2, 1); val before = list.readText()
        for (m in 2..20) { watch(2, m); assertEquals(before, list.readText()); assertEquals(m * 60_000L, started().positionFor("tt1:1:2")) }
        assertTrue(started().isWatched("tt1:1:1"))
        // Something else changes: then all of it is, and nothing is left to go by twice.
        h.setWatched(listOf(e("tt1:1:9", 1, 1, now)), true)
        assertTrue(!place.exists() && started().let { it.isWatched("tt1:1:9") && it.positionFor("tt1:1:2") == 20 * 60_000L })
        // The next one begins: where you were in the one before isn't forgotten.
        watch(2, 25); watch(2, 26); watch(3, 1); watch(3, 2)
        assertEquals(listOf(26 * 60_000L, 2 * 60_000L), started().let { listOf(it.positionFor("tt1:1:2"), it.positionFor("tt1:1:3")) })
        // Taken off while it's playing: it doesn't come back with the next start.
        h.dismissContinue("tt1"); assertTrue(started().continueWatching().isEmpty())
        // At its end it's watched, whatever happens after that.
        watch(4, 1); watch(4, 2); watch(4, 38)
        assertTrue(started().isWatched("tt1:1:4"))
        // A damaged one costs only the last few seconds.
        watch(5, 3); watch(5, 4); place.writeText("{\"videoId\":\"tt1:1")
        assertEquals(3 * 60_000L, started().positionFor("tt1:1:5"))
        // The list has a newer one: it's that.
        place.writeText(org.json.JSONObject().put("videoId", "tt1:1:5").put("metaId", "tt1").put("type", "series").put("name", "x").put("positionMs", 1).put("durationMs", 9).put("updatedAt", 5).toString())
        assertEquals(3 * 60_000L, started().positionFor("tt1:1:5"))
    }

    /** It's written by somebody else, a little later: nobody waits for it, and several changes are written once. */
    @Test fun writtenAMomentLater() {
        val p = TestPlatform("wh5"); val jobs = ArrayDeque<Runnable>(); val now = System.currentTimeMillis()
        val h = WatchHistory(p, writer = { jobs += it }); val list = java.io.File(p.profileDir, WatchHistory.FILE)
        for (n in 1..5) h.setWatched(listOf(e("tt1:1:$n", 1, 1, now)), true)
        assertTrue(!list.exists() && jobs.size == 5)
        jobs.removeFirst().run(); assertEquals(5, WatchHistory(p).entries.value.size)
        list.writeText("[]"); while (jobs.isNotEmpty()) jobs.removeFirst().run()
        assertEquals("once is enough", "[]", list.readText())
        h.update(e("tt1:1:6", 600_000, 2_400_000, now)); h.flush()
        assertEquals("on its way out", 600_000L, WatchHistory(p).positionFor("tt1:1:6"))
        jobs.clear()

        // Many at once from several sides, with a writer of its own: in the end the disk has what the app has.
        val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
        val busy = WatchHistory(p, writer = writer)
        (1..4).map { t ->
            kotlin.concurrent.thread {
                val r = kotlin.random.Random(t)
                repeat(300) { i ->
                    val v = "tt$t:1:${r.nextInt(8)}"
                    when (r.nextInt(5)) {
                        0 -> busy.setWatched(listOf(e(v, 1, 1, now).copy(metaId = "tt$t")), r.nextBoolean())
                        1 -> busy.restore(busy.dismissContinue("tt$t"))
                        else -> busy.update(e(v, r.nextLong(2_400_000), 2_400_000, now + i).copy(metaId = "tt$t"), force = r.nextInt(4) == 0)
                    }
                }
            }
        }.forEach { it.join() }
        writer.shutdown(); assertTrue(writer.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS))
        busy.flush()
        // (What only the last seconds changed is where it was in it.)
        val there = WatchHistory(p)
        assertEquals(busy.entries.value.map { it.videoId to it.watched }.toSet(), there.entries.value.map { it.videoId to it.watched }.toSet())
    }

    /** What the rows of Home ask for says the same as going through everything one by one, whatever is in there. */
    @Test fun workedOutOnceSaysTheSame() {
        val r = kotlin.random.Random(7)
        repeat(300) { n ->
            val list = List(r.nextInt(60)) { i ->
                val show = r.nextInt(8); val end = 2_400_000L
                WatchEntry("t$show:1:${r.nextInt(6)}-$i", "t$show", if (show < 3) "movie" else "series", "x", null, null, when (r.nextInt(5)) { 0 -> end; 1 -> 1; 2 -> 9_000; else -> r.nextLong(end) }, if (r.nextInt(9) == 0) 1 else end, r.nextLong(1_000_000) * 1_000 + i, r.nextInt(4) == 0, r.nextInt(6) == 0)
            }
            val v = WatchHistory.View(list)
            val going = list.filter { it.counts }.sortedByDescending { it.updatedAt }.distinctBy { it.metaId }.filter { it.begun }
            assertEquals("$n", going, v.going)
            assertEquals("$n", list.sortedByDescending { it.updatedAt }.distinctBy { it.metaId }, v.latest)
            assertEquals("$n", list.filter { it.type == "series" && it.watched }.sortedByDescending { it.updatedAt }.map { it.metaId }.distinct().filter { id -> going.none { it.metaId == id } }, v.watchedShows)
            assertEquals("$n", list.count { it.type == "series" && it.watched }, v.episodes.first)
        }
        val h = WatchHistory(TestPlatform("wh6")); val before = h.view()
        assertTrue(before === h.view()); h.update(e("tt1:1:1", 600_000, 2_400_000, 5), force = true)
        assertTrue("a new one when something has changed", before !== h.view()); assertEquals("tt1:1:1", h.continueWatching().single().videoId)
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
        assertEquals("the same, with the mark a moment later", "tt1:1:5", listOf(e("tt1:1:4", 1, 1, 999 * hour + 40), e("tt1:1:5", 1, 600_000, 999 * hour)).nextIn(order))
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

package app.kinostash.desktop

import app.kinostash.android.data.ProgressiveCache
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.fanOut
import app.kinostash.android.data.settle
import app.kinostash.android.data.within
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ProgressiveTest {
    @Test fun fastSourceShowsBeforeSlowOneAndOrderIsKept() = runBlocking {
        val start = System.currentTimeMillis()
        val updates = fanOut(listOf(300L, 10L), timeoutMs = 5_000, fetch = { ms -> delay(ms); "after $ms" }, merge = { it }).toList()
        assertEquals(listOf("after 10"), updates.first().items)
        assertFalse(updates.first().complete)
        assertEquals(listOf("after 300", "after 10"), updates.last().items) // source order, not arrival order
        assertTrue(updates.last().complete)
        assertTrue(System.currentTimeMillis() - start < 2_000)
    }

    /** What comes in just when the time is up is there all the same: a press for the TV, or the only addon that has something. */
    @Test fun nothingGetsLostWhenTheTimeIsUp() = runBlocking(Dispatchers.Default) {
        val c = Channel<Int>(Channel.UNLIMITED); val n = 4_000; val end = System.currentTimeMillis() + 40_000
        launch { repeat(n) { delay(1); c.send(it) } }
        val got = ArrayList<Int>(); while (got.size < n) { assertTrue("only ${got.size} of $n came through", System.currentTimeMillis() < end); c.within(1)?.let { got += it } }
        assertEquals((0 until n).toList(), got)
    }

    @Test fun aHangingSourceIsSkipped() = runBlocking {
        val start = System.currentTimeMillis()
        val last = fanOut(listOf(10L, 60_000L), timeoutMs = 300, fetch = { ms -> delay(ms); ms }, merge = { it }).last()
        assertEquals(listOf(10L), last.items)
        assertTrue(last.complete)
        assertTrue(System.currentTimeMillis() - start < 2_000)
    }

    /** Sources answering after these times, with [take]'s say on how long to wait; the result and how long it took. */
    private fun settled(vararg answers: Pair<Long, String>, since: Long = 0, moreMs: Long = 60, waitMs: (List<String>) -> Long?): Pair<List<String>, Long> = runBlocking {
        val start = System.currentTimeMillis()
        val got = fanOut(answers.toList(), timeoutMs = 3_000, fetch = { (ms, s) -> delay(ms); s }, merge = { it }).settle(start - since, moreMs, waitMs)
        got.items to System.currentTimeMillis() - start
    }

    @Test fun aSlowSourceGetsAFairWaitAndNoMore() {
        val wait = { l: List<String> -> if (l.isEmpty()) null else if ("good" in l) 200L else 700L }
        // Hanging: the good one is taken after its wait, another after a longer one.
        settled(10L to "good", 60_000L to "x", waitMs = wait).let { (got, ms) -> assertEquals(listOf("good"), got); assertTrue("$ms", ms in 190..600) }
        settled(10L to "so-so", 60_000L to "x", waitMs = wait).let { (got, ms) -> assertEquals(listOf("so-so"), got); assertTrue("$ms", ms in 690..1_500) }
        // Slow, but in time; and one that comes after a good one isn't waited for.
        settled(10L to "so-so", 300L to "good", 60_000L to "x", waitMs = wait).let { (got, ms) -> assertEquals(listOf("so-so", "good"), got); assertTrue("$ms", ms in 290..650) }
        // All in: no waiting.
        settled(10L to "so-so", 30L to "other", waitMs = wait).let { (got, ms) -> assertEquals(listOf("so-so", "other"), got); assertTrue("$ms", ms < 400) }
        // Nothing yet: it waits for the first one, however long the addons were asked ago, and a moment for those right behind it.
        settled(500L to "good", 530L to "better", 60_000L to "x", since = 10_000, waitMs = wait).let { (got, ms) -> assertEquals(listOf("good", "better"), got); assertTrue("$ms", ms in 490..1_000) }
        // Just the one it was looking for: at once.
        settled(100L to "mine", 60_000L to "x", waitMs = { if ("mine" in it) 0 else null }).let { (got, ms) -> assertEquals(listOf("mine"), got); assertTrue("$ms", ms < 350) }
        // Nobody has anything: everyone's answer is waited for.
        settled(10L to "bad", 300L to "bad", waitMs = { null }).let { (got, ms) -> assertEquals(2, got.size); assertTrue("$ms", ms in 290..700) }
    }

    @Test fun failingSourceDoesNotBreakTheOthers() = runBlocking {
        val last = fanOut(listOf(1, 2), timeoutMs = 1_000, fetch = { if (it == 1) error("down") else "ok" }, merge = { it }).last()
        assertEquals(listOf("ok"), last.items)
    }

    @Test fun cacheReusesFinishedAndRunningResults() = runBlocking {
        val cache = ProgressiveCache<String>(CoroutineScope(SupervisorJob() + Dispatchers.Default), max = 4, ttlMs = 60_000)
        val calls = AtomicInteger()
        fun start() = fanOut(listOf(1), 1_000, fetch = { calls.incrementAndGet(); delay(100); "r" }, merge = { it })
        cache.prefetch("k") { start() }       // a prefetch...
        val got = cache.get("k") { start() }.last() // ...and the screen asking share one request
        assertEquals(listOf("r"), got.items)
        assertEquals(listOf("r"), cache.peek("k"))
        cache.get("k") { start() }.last()
        assertEquals(1, calls.get())
    }

    @Test fun whatThereIsCanBeShownWhileMoreComesInOrLongAfter() = runBlocking {
        val cache = ProgressiveCache<String>(CoroutineScope(SupervisorJob() + Dispatchers.Default), max = 4, ttlMs = 250)
        assertNull(cache.latest("k"))
        val all = cache.get("k") { fanOut(listOf(10L, 600L), 2_000, fetch = { ms -> delay(ms); "after $ms" }, merge = { it }) }
        val asking = launch { all.collect {} }
        while (cache.latest("k") == null) delay(5)
        assertEquals(listOf("after 10"), cache.latest("k")!!.items)
        assertFalse(cache.latest("k")!!.complete)
        assertNull(cache.peek("k"))
        asking.join()
        // Too old to be reused by now, but still something to show.
        assertNull(cache.peek("k"))
        assertEquals(listOf("after 10", "after 600"), cache.latest("k")!!.items)
        cache.clear()
        assertNull(cache.latest("k"))
    }

    @Test fun emptyResultsAreNotReused() = runBlocking {
        val cache = ProgressiveCache<String>(CoroutineScope(SupervisorJob() + Dispatchers.Default), max = 4, ttlMs = 60_000)
        val calls = AtomicInteger()
        repeat(2) { cache.get("k") { calls.incrementAndGet(); flowOf(app.kinostash.android.data.Partial(emptyList<String>(), true)) }.last() }
        assertEquals(2, calls.get())
    }
}

class StreamAggregatorTest {
    private fun s(addon: String, hash: String?, idx: Int?, desc: String, trackers: List<String> = emptyList(), url: String? = null, file: String? = null) =
        StreamItem(addon, "$addon\n1080p", desc, hash, idx, url, trackers, file)

    @Test fun sameTorrentFromTwoAddonsIsOneEntryWithAllTrackers() {
        val out = StreamAggregator.aggregate(listOf(
            s("Torrentio", "aa", 1, "Show 1080p 👤 50 💾 2 GB", listOf("tracker:udp://a")),
            s("TorrentsDB", "aa", null, "Show 1080p 👤 80 💾 2 GB", listOf("tracker:udp://b")),
        ))
        assertEquals(1, out.size)
        val m = out[0]
        assertEquals("Torrentio + TorrentsDB", m.addonName)
        assertEquals(1, m.fileIdx)
        assertEquals(80, m.seeders)
        assertEquals(setOf("tracker:udp://a", "tracker:udp://b"), m.trackers.toSet())
    }

    @Test fun differentFilesOfOnePackStaySeparate() {
        val out = StreamAggregator.aggregate(listOf(s("A", "bb", 1, "E1 1080p"), s("B", "bb", 2, "E2 1080p")))
        assertEquals(2, out.size)
    }

    @Test fun camsAreHiddenUnlessAsked() {
        val list = listOf(s("A", "c1", 0, "Movie.2026.HDCAM.x264 1080p"), s("A", "c2", 0, "Movie.2026.1080p.WEB-DL"), s("A", "c3", 0, "Movie 2026 TeleSync 720p"))
        assertEquals(listOf("c2"), StreamAggregator.aggregate(list).map { it.infoHash })
        assertEquals(3, StreamAggregator.aggregate(list, hideJunk = false).size)
        assertFalse(StreamAggregator.isJunk(s("A", "x", 0, "Movie.2026.1080p.BluRay.DTS-HD.MA.5.1")))
    }

    @Test fun sortedByQualityThenSeeders() {
        val out = StreamAggregator.aggregate(listOf(
            StreamItem("A", "720p", "x 👤 500", "h1", 0, null, emptyList(), null),
            StreamItem("A", "2160p", "x 👤 5", "h2", 0, null, emptyList(), null),
            StreamItem("A", "2160p", "x 👤 50", "h3", 0, null, emptyList(), null),
        ))
        assertEquals(listOf("h3", "h2", "h1"), out.map { it.infoHash })
    }

    @Test fun extrasAndSamplesAreJunk() {
        org.junit.Assert.assertTrue(StreamAggregator.isJunk(s("T", "a", 1, "x", file = "The Shawshank Redemption (1994) Featurettes 2160p.mkv")))
        org.junit.Assert.assertTrue(StreamAggregator.isJunk(s("T", "a", 1, "Movie.2010.1080p.sample.mkv")))
        org.junit.Assert.assertFalse(StreamAggregator.isJunk(s("T", "a", 1, "The.Shawshank.Redemption.1994.2160p.BluRay.REMUX")))
    }

    @Test fun tagsDescribePictureAndSound() {
        val t = s("T", "a", 1, "The.Shawshank.Redemption.1994.UHD.BluRay.2160p.DTS-HD.MA.5.1.DV.HEVC.HYBRID.REMUX.Atmos").tags
        org.junit.Assert.assertEquals(listOf("DV", "REMUX", "HEVC", "Atmos"), t)
        org.junit.Assert.assertEquals(listOf("HDR10+", "10-bit"), s("T", "a", 1, "Film 2160p HDR10+ 10bit").tags)
    }
}

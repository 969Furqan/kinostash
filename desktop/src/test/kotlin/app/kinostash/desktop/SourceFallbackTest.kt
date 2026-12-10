package app.kinostash.desktop

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.SourceFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceFallbackTest {
    private fun s(hash: String, q: String, seeds: Int) = StreamItem("A", q, "x 👤 $seeds", hash, 0, null, emptyList(), null)
    private val pref = QualityPref.entries.first()

    @Test fun neverPicksATriedCopy() {
        val a = s("a", "1080p", 900); val b = s("b", "1080p", 100); val c = s("c", "720p", 50)
        val f = SourceFallback()
        val first = f.choose(listOf(a, b, c), a, pref)
        assertTrue(first != null && first.infoHash != "a")
        val second = f.choose(listOf(a, b, c), first, pref)
        assertTrue(second != null && second.infoHash != "a" && second.infoHash != first!!.infoHash)
        assertNull(f.choose(listOf(a, b, c), second, pref))
    }

    @Test fun prefersTheSameQuality() {
        val cur = s("a", "1080p", 10)
        val pick = SourceFallback().choose(listOf(cur, s("b", "2160p", 2000), s("c", "1080p", 40)), cur, pref)
        assertEquals("c", pick?.infoHash)
    }

    @Test fun stopsAfterThreeSwitches() {
        val all = (1..10).map { s("h$it", "1080p", 100 - it) }
        val f = SourceFallback()
        var cur: StreamItem? = all[0]
        repeat(SourceFallback.MAX_SWITCHES) { cur = f.choose(all, cur, pref); assertTrue(cur != null) }
        assertNull(f.choose(all, cur, pref))
    }

    @Test fun sameCopyReconnectsOnlyOnceInAWhile() {
        var t = 1_000_000L
        val f = SourceFallback { t }
        assertTrue(f.retrySame())
        t += 60_000; assertFalse(f.retrySame())
        t += SourceFallback.SAME_RETRY_GAP_MS; assertTrue(f.retrySame())
    }

    @Test fun startTimeout() {
        assertFalse(SourceFallback.startTimedOut(20_000, torrent = false, speed = 0))
        assertTrue(SourceFallback.startTimedOut(31_000, torrent = false, speed = 0))
        assertFalse(SourceFallback.startTimedOut(40_000, torrent = true, speed = 0))
        assertTrue(SourceFallback.startTimedOut(46_000, torrent = true, speed = 10_000))
        // Data is flowing well: just a slow start.
        assertFalse(SourceFallback.startTimedOut(90_000, torrent = true, speed = 500_000))
    }

    private fun link(id: String, q: String) = StreamItem("A", q, "x", null, null, "https://cdn.example/$id.mkv", emptyList(), null)

    @Test fun aStuckCopyGoesToABetterSharedOne() {
        val cur = s("a", "1080p", 30)
        val pick = SourceFallback().choose(listOf(cur, s("b", "1080p", 40), s("c", "1080p", 400), s("d", "2160p", 2000)), cur, pref, SourceFallback.Reason.STALLED)
        assertEquals("c", pick?.infoHash)
    }

    @Test fun aSlowTorrentGoesToADirectLinkOfTheSameQualityFirst() {
        val cur = s("a", "1080p", 30); val direct = link("d", "1080p")
        assertEquals(direct, SourceFallback().choose(listOf(cur, s("b", "720p", 900), direct), cur, pref, SourceFallback.Reason.TOO_SLOW))
    }

    @Test fun aSlowCopyGoesToTheHighestLowerQuality() {
        val cur = s("a", "2160p", 30)
        val pick = SourceFallback().choose(listOf(cur, s("b", "720p", 900), s("c", "1080p", 300), s("e", "2160p", 3000)), cur, pref, SourceFallback.Reason.TOO_SLOW)
        assertEquals("c", pick?.infoHash)
    }

    @Test fun nothingLighterMeansNoSwitch() {
        val cur = s("a", "480p", 30)
        val f = SourceFallback()
        assertNull(f.choose(listOf(cur, s("b", "1080p", 900)), cur, pref, SourceFallback.Reason.TOO_SLOW))
        assertEquals(0, f.switches)
    }

    @Test fun usesTheRankerItIsGiven() {
        val cur = s("a", "1080p", 30); val b = s("b", "1080p", 40); val c = s("c", "1080p", 400)
        val lowestSeeds = object : app.kinostash.android.player.CopyRanker {
            override fun best(copies: List<StreamItem>, pref: QualityPref) = copies.minByOrNull { it.seeders ?: 0 }
            override fun rank(quality: String?) = app.kinostash.android.data.VideoQuality.of(quality)?.ordinal
        }
        assertEquals(b, SourceFallback(ranker = lowestSeeds).choose(listOf(cur, b, c), cur, pref))
    }

    @Test fun note() {
        assertEquals("Switched to another copy (1080p · 214 seeders)", SourceFallback.switchedNote(s("a", "1080p", 214)))
    }
}

class QualityTest {
    private fun s(name: String) = StreamItem("A", name, "x", "h$name", 0, null, emptyList(), null)
    @Test fun recognises1440p() {
        assertEquals("1440p", s("Movie 1440p WEB").quality)
        assertEquals("1440p", s("Movie 2K HDR").quality)
        assertEquals("2160p", s("Movie 4K").quality)
        assertEquals("1440p", app.kinostash.android.data.VideoQuality.label("1440p"))
    }
    @Test fun preferring1440pFallsBackDownThenUp() {
        assertEquals(listOf("1440p", "1080p", "720p", "480p", "2160p", null), app.kinostash.android.data.StreamPicker.qualityOrder(QualityPref.of(app.kinostash.android.data.VideoQuality.P1440)))
    }
}

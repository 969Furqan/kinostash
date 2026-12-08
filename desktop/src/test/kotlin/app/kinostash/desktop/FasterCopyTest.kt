package app.kinostash.desktop

import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.FasterCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FasterCopyTest {
    private fun torrent(hash: String, q: String, seeds: Int) =
        StreamItem("Torrentio", "Torrentio $q", "Film $q\n👤 $seeds 💾 2 GB", hash, 0, null, emptyList(), null)

    private val item = DownloadItem("d", "Film", "1080P · 2 GB · Torrentio", null, "movie", "tt1", "tt1", "http://x", "aaa", 0, null)

    @Test fun picksBestSeededOtherCopyOfSameQuality() {
        val streams = listOf(torrent("aaa", "1080p", 900), torrent("bbb", "1080p", 40), torrent("ccc", "2160p", 500), torrent("ddd", "1080p", 120))
        assertEquals("ddd", FasterCopy.pick(streams, item)?.infoHash)
    }

    @Test fun otherQualityOnlyWhenNoneMatches() {
        assertEquals("ccc", FasterCopy.pick(listOf(torrent("ccc", "2160p", 500), torrent("eee", "1080p", 3)), item)?.infoHash)
        assertNull(FasterCopy.pick(listOf(torrent("aaa", "1080p", 900), torrent("eee", "720p", 5)), item))
    }

    @Test fun stuckOnlyAfterGraceWhenSlowWithFewPeers() {
        assertFalse(FasterCopy.isStuck(60_000, 0, 0)) // too early to judge
        assertTrue(FasterCopy.isStuck(FasterCopy.GRACE_MS, 1024 * 1024, 2)) // ~6 KB/s
        assertFalse(FasterCopy.isStuck(FasterCopy.GRACE_MS, 1024L * 1024 * 1024, 2)) // fast
        assertFalse(FasterCopy.isStuck(FasterCopy.GRACE_MS, 0, 12)) // plenty of peers, give it time
    }

    @Test fun deadOnlyWithNoBytesAndNoPeersAfterAWhile() {
        assertFalse(FasterCopy.isDead(30_000, 0, 0)) // still looking
        assertTrue(FasterCopy.isDead(FasterCopy.DEAD_MS, 0, 0))
        assertFalse(FasterCopy.isDead(FasterCopy.DEAD_MS, 0, -1)) // torrent server didn't answer: unknown
        assertFalse(FasterCopy.isDead(FasterCopy.DEAD_MS, 0, 1)) // someone is sharing it
        assertFalse(FasterCopy.isDead(FasterCopy.DEAD_MS, 4096, 0)) // it got going earlier
    }
}

package app.kinostash.desktop

import app.kinostash.android.downloads.PeerRefresh
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

class PeerRefreshTest {
    private var t = 1_000L
    private val r = PeerRefresh { t }

    /** Samples every 3 s for [seconds]; how many refreshes fired. */
    private fun run(seconds: Int, speed: Long, peers: Int, bytes: Long = 5_000_000): Int =
        (0 until seconds / 3).count { t += 3_000; r.sample(speed, peers, bytes) }

    @Test fun crawlingWithFewPeersRefreshesOnce() {
        assertEquals(0, run(72, speed = 0, peers = 2))
        assertEquals(1, run(6, speed = 0, peers = 2))
        // Not again within five minutes, however slow.
        assertEquals(0, run(200, speed = 0, peers = 2))
        assertEquals(1, run(120, speed = 0, peers = 2))
    }

    @Test fun healthyOrUnstartedDownloadsAreLeftAlone() {
        assertEquals(0, run(600, speed = 2_000_000, peers = 2))
        assertEquals(0, run(600, speed = 0, peers = 30))
        assertEquals(0, run(600, speed = 0, peers = 0, bytes = 0))
    }

    @Test fun aBurstOfSpeedResetsTheClock() {
        run(60, speed = 0, peers = 3)
        t += 3_000; assertFalse(r.sample(500_000, 3, 5_000_000))
        assertEquals(0, run(60, speed = 0, peers = 3))
    }
}

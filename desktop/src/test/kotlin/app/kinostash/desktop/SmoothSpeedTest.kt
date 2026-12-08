package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothSpeedTest {
    @Test fun firstReadingShownAsIs() = assertEquals(500L, DownloadEngine.smoothSpeed(0, 500))
    @Test fun stallShowsZeroAtOnce() = assertEquals(0L, DownloadEngine.smoothSpeed(800, 0))
    @Test fun oneSpikeDoesNotJumpTheNumber() {
        val s = DownloadEngine.smoothSpeed(1_000_000, 4_000_000)
        assertTrue(s in 1_000_001..2_500_000)
    }
}

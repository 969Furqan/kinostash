package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.ui.isHeldBack
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldBackTest {
    private val base = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null).copy(status = DownloadStatus.QUEUED)

    @Test fun onlyHoursOrChargingWaitsCanStartNow() {
        assertTrue(base.copy(error = DownloadEngine.WINDOW_NOTE).isHeldBack)
        assertTrue(base.copy(error = DownloadEngine.CHARGING_NOTE).isHeldBack)
        assertFalse(base.copy(error = DownloadEngine.STREAMING_NOTE).isHeldBack)
        assertFalse(base.isHeldBack)
        assertFalse(base.copy(status = DownloadStatus.PAUSED, error = DownloadEngine.WINDOW_NOTE).isHeldBack)
    }
}

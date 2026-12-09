package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingNoteTest {
    @Test fun waitingToChargeReadsPlainly() {
        val d = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null)
            .copy(status = DownloadStatus.QUEUED, error = DownloadEngine.CHARGING_NOTE)
        assertEquals("Plug in", DownloadStatusText.tag(d).first)
        assertTrue(DownloadStatusText.detail(d).startsWith("Downloads only while charging"))
    }
}

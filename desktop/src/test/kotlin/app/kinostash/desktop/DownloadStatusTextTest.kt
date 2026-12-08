package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStatusTextTest {
    private val base = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null)

    @Test fun timeLeftFromSpeed() {
        val d = base.copy(status = DownloadStatus.DOWNLOADING, bytesTotal = 1_000L * 1024 * 1024, bytesDone = 400L * 1024 * 1024, speed = 2L * 1024 * 1024)
        assertEquals("5 min left", DownloadStatusText.timeLeft(d))
        assertNull(DownloadStatusText.timeLeft(d.copy(speed = 1000))) // too slow to estimate
        assertTrue(DownloadStatusText.detail(d).contains("5 min left"))
    }

    @Test fun errorsInPlainWords() {
        assertEquals("The source refused the download (its link may have expired)", DownloadStatusText.friendlyError("HTTP 403"))
        assertEquals("The connection dropped · retrying", DownloadStatusText.friendlyError("Retrying… (Connection ended early (5/10))"))
        assertEquals("The source's server had a problem", DownloadStatusText.friendlyError("HTTP 502"))
        assertEquals("odd thing", DownloadStatusText.friendlyError("odd thing"))
    }

    @Test fun tagsSayWhatsHappening() {
        assertEquals("On hold", DownloadStatusText.tag(base.copy(error = DownloadEngine.STREAMING_NOTE)).first)
        assertEquals("Retrying", DownloadStatusText.tag(base.copy(error = "Retrying… (x)")).first)
        assertEquals("Ready", DownloadStatusText.tag(base.copy(status = DownloadStatus.COMPLETED)).first)
        assertEquals("Starting", DownloadStatusText.tag(base.copy(status = DownloadStatus.DOWNLOADING)).first)
    }
}

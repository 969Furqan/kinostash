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
    @Test fun tidySubtitle() {
        val d = DownloadItem("x", "T", "2160P · 1.4 GB · Torrentio", null, "movie", "tt1", "tt1", "http://x", null, null, null)
        assertEquals("4K · 1.4 GB · Torrentio", DownloadStatusText.subtitle(d))
        assertEquals("4K · Torrentio", DownloadStatusText.subtitle(d, dropSize = true))
    }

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
        assertEquals("Reconnecting", DownloadStatusText.tag(base.copy(error = DownloadEngine.REFRESH_NOTE)).first)
        assertEquals("Ready", DownloadStatusText.tag(base.copy(status = DownloadStatus.COMPLETED)).first)
        assertEquals("Starting", DownloadStatusText.tag(base.copy(status = DownloadStatus.DOWNLOADING)).first)
    }

    @Test fun overallAcrossDownloads() {
        val mb = 1024L * 1024
        val a = base.copy(id = "a", status = DownloadStatus.DOWNLOADING, bytesTotal = 600 * mb, bytesDone = 100 * mb, speed = 1 * mb)
        val b = base.copy(id = "b", status = DownloadStatus.QUEUED, bytesTotal = 400 * mb, bytesDone = 0)
        val c = base.copy(id = "c", status = DownloadStatus.COMPLETED, bytesTotal = 900 * mb, bytesDone = 900 * mb)
        val o = DownloadStatusText.overall(listOf(a, b, c))!!
        assertEquals(2, o.count)
        assertEquals(0.1f, o.progress, 0.001f)
        assertEquals("15 min left", o.timeLeft) // 900 MB at 1 MB/s
        assertEquals("2 downloading · 1.0 MB/s · about 15 min left", o.line)
        assertEquals("1 downloading · 1.0 MB/s · under a minute left", DownloadStatusText.overall(listOf(a.copy(bytesDone = 580 * mb)))!!.line)
        assertNull(DownloadStatusText.overall(listOf(c)))
    }

    @Test fun longQueuesSayWhenTheyllBeDone() {
        val now = java.time.LocalDateTime.of(2026, 12, 9, 21, 12, 30)
        assertNull(DownloadStatusText.doneBy(now, 50 * 60L))
        assertEquals("22:15", DownloadStatusText.doneBy(now, 3600L)) // 22:12 rounded up
        assertEquals("tomorrow 01:15", DownloadStatusText.doneBy(now, 4 * 3600L))
        assertEquals("Fri 21:15", DownloadStatusText.doneBy(now, 47 * 3600L + 3600))
        val mb = 1024L * 1024
        val big = base.copy(id = "a", status = DownloadStatus.DOWNLOADING, bytesTotal = 7200 * mb, bytesDone = 0, speed = 1 * mb)
        val o = DownloadStatusText.overall(listOf(big), now)!!
        assertEquals("2 h left", o.timeLeft)
        assertEquals("1 downloading · 1.0 MB/s · about 2 h left · done by 23:15", o.line)
    }
}

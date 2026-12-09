package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveToFrontTest {
    private fun d(id: String, status: DownloadStatus, at: Long, error: String? = null) =
        DownloadItem(id, "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null).copy(status = status, addedAt = at, error = error)

    @Test fun queuedBehindAnotherCanJumpAhead() {
        val a = d("a", DownloadStatus.DOWNLOADING, 1); val b = d("b", DownloadStatus.QUEUED, 2)
        assertTrue(OfflineDownloads.canMoveToFront(b, listOf(a, b)))
    }
    @Test fun alreadyFirstOrNotWaitingCannot() {
        val a = d("a", DownloadStatus.QUEUED, 1); val b = d("b", DownloadStatus.DOWNLOADING, 2)
        assertFalse(OfflineDownloads.canMoveToFront(a, listOf(a, b)))
        assertFalse(OfflineDownloads.canMoveToFront(b, listOf(a, b)))
        assertFalse(OfflineDownloads.canMoveToFront(d("c", DownloadStatus.PAUSED, 3), listOf(a, b)))
    }
    @Test fun heldForAReasonCannot() {
        val a = d("a", DownloadStatus.DOWNLOADING, 1); val b = d("b", DownloadStatus.QUEUED, 2, error = "Needs 1 GB more free space")
        assertFalse(OfflineDownloads.canMoveToFront(b, listOf(a, b)))
    }
}

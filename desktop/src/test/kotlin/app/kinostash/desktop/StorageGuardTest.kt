package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.StorageGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StorageGuardTest {
    private val GB = 1024L * 1024 * 1024
    private fun item(total: Long, done: Long) = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null).copy(bytesTotal = total, bytesDone = done)

    @Test fun fitsWithReserve() = assertNull(StorageGuard.shortfall(item(2 * GB, 0), 3 * GB))
    @Test fun missingIncludesReserve() =
        assertEquals(GB + StorageGuard.RESERVE, StorageGuard.shortfall(item(4 * GB, GB), 2 * GB))
    @Test fun preallocatedFileNotCountedTwice() = assertNull(StorageGuard.shortfall(item(4 * GB, GB), GB, onDisk = 4 * GB))
    @Test fun unknownSizeOnlyNeedsReserve() {
        assertNull(StorageGuard.shortfall(item(0, 0), GB))
        assertTrue(StorageGuard.shortfall(item(0, 0), 10) != null)
    }
    @Test fun noteRoundTripsAndReads() {
        val n = StorageGuard.note(GB)
        assertTrue(StorageGuard.isNote(n))
        assertFalse(StorageGuard.isNote("Retrying… (HTTP 500)"))
        val waiting = item(4 * GB, GB).copy(status = app.kinostash.android.downloads.DownloadStatus.QUEUED, error = n)
        assertEquals("Needs space", DownloadStatusText.tag(waiting).first)
        assertTrue(DownloadStatusText.detail(waiting).startsWith("Needs 1"))
    }
    @Test fun recognisesDiskFull() {
        assertTrue(StorageGuard.isDiskFull(IOException("write failed", IOException("No space left on device"))))
        assertTrue(StorageGuard.isDiskFull(IOException("There is not enough space on the disk")))
        assertFalse(StorageGuard.isDiskFull(IOException("Connection reset")))
    }
}

package app.kinostash.desktop

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadCheck
import app.kinostash.android.downloads.FasterCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DownloadCheckTest {
    private fun bytes(vararg b: Int) = ByteArray(512).also { a -> b.forEachIndexed { i, v -> a[i] = v.toByte() } }

    @Test fun videoContainersPass() {
        assertNull(DownloadCheck.problem(bytes(0x1A, 0x45, 0xDF, 0xA3)))
        assertNull(DownloadCheck.problem(bytes(0, 0, 0, 0x20, 'f'.code, 't'.code, 'y'.code, 'p'.code)))
        assertTrue(DownloadCheck.isVideo(ByteArray(400).also { it[0] = 0x47; it[188] = 0x47 }))
    }

    @Test fun errorPagesFail() {
        val html = "<!DOCTYPE html><html><head><title>404 Not Found</title></head><body>Not found</body></html>".padEnd(512, ' ').toByteArray()
        assertEquals("The source sent a web page instead of the video", DownloadCheck.problem(html))
        assertNotNull(DownloadCheck.problem("{\"error\":\"expired\"}".padEnd(400, ' ').toByteArray()))
    }

    @Test fun unknownBinaryPasses() {
        assertNull(DownloadCheck.problem(ByteArray(512) { (it * 37 % 256).toByte() }))
    }

    @Test fun tinyFileFails() {
        val f = File.createTempFile("kscheck", ".part").apply { writeBytes(ByteArray(1000)); deleteOnExit() }
        assertTrue(DownloadCheck.problem(f)!!.startsWith("The file was too small"))
    }

    @Test fun deadLinksArePermanent() {
        assertTrue(DownloadCheck.isPermanent("HTTP 404"))
        assertTrue(DownloadCheck.isPermanent("HTTP 403"))
        assertFalse(DownloadCheck.isPermanent("HTTP 503"))
        assertFalse(DownloadCheck.isPermanent("timeout"))
    }

    @Test fun replacementSkipsTriedCopies() {
        val a = StreamItem("A", "1080p", "x 👤 900", "aa", 0, null, emptyList(), null)
        val b = StreamItem("A", "1080p", "x 👤 50", "bb", 0, null, emptyList(), null)
        val tried = setOf(app.kinostash.android.downloads.OfflineDownloads.sourceUrlOf(a)!!)
        assertEquals("bb", FasterCopy.pickReplacement(listOf(a, b), tried, QualityPref.BEST, null)?.infoHash)
        assertNull(FasterCopy.pickReplacement(listOf(a), tried, QualityPref.BEST, null))
    }
}

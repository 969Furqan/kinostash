package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.PlaybackProblem
import app.kinostash.android.data.PlaybackProblem.Fix
import app.kinostash.android.data.ProblemLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemLogTest {
    @Test fun reportsCarryNoTokensMagnetsOrHashes() {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val r = ProblemLog.redact("GET https://api.real-debrid.com/dl/SECRETTOKEN/file.mkv?key=abc failed; magnet:?xt=urn:btih:$hash&dn=x; http://127.0.0.1:11470/$hash/0")
        assertFalse(r.contains("SECRETTOKEN")); assertFalse(r.contains("key=abc")); assertFalse(r.contains(hash))
        assertTrue(r.contains("https://api.real-debrid.com/…"))
        assertTrue(r.contains("magnet:…"))
    }

    @Test fun keepsTheNewestAndReportsThemFirst() {
        Core.init(TestPlatform("problems"))
        ProblemLog.clear()
        repeat(ProblemLog.MAX_ENTRIES + 5) { ProblemLog.record("Test", "problem $it") }
        assertEquals(ProblemLog.MAX_ENTRIES, ProblemLog.count())
        val report = ProblemLog.report("TestOS")
        assertTrue(report.indexOf("problem ${ProblemLog.MAX_ENTRIES + 4}") < report.indexOf("problem 10"))
        assertFalse(report.contains("problem 0\n"))
        ProblemLog.clear()
        assertEquals(0, ProblemLog.count())
    }

    @Test fun plainWordsAndTheRightButtons() {
        // The error you hit on a slow anime torrent.
        val stalled = PlaybackProblem.explain("ERROR_CODE_IO_UNSPECIFIED", null, torrent = true, local = false)
        assertEquals("This copy stopped sending data", stalled.title)
        assertEquals(listOf(Fix.RETRY, Fix.OTHER_SOURCE), stalled.fixes)
        assertEquals(listOf(Fix.OTHER_SOURCE), PlaybackProblem.explain("ERROR_CODE_IO_BAD_HTTP_STATUS", 404, torrent = false, local = false).fixes)
        assertEquals(Fix.OTHER_SOURCE, PlaybackProblem.explain("ERROR_CODE_DECODING_FORMAT_UNSUPPORTED", null, torrent = true, local = false).fixes.first())
        assertEquals("The downloaded file is missing", PlaybackProblem.explain("ERROR_CODE_IO_FILE_NOT_FOUND", null, torrent = false, local = true).title)
        assertEquals(Fix.EXTERNAL, PlaybackProblem.explain("ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED", null, torrent = false, local = false).fixes.first())
        assertTrue(PlaybackProblem.explain("ERROR_CODE_IO_BAD_HTTP_STATUS", 403, torrent = false, local = false).code.endsWith("HTTP 403"))
    }
}

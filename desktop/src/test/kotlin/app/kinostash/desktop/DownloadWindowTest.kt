package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class DownloadWindowTest {
    private fun at(h: Int, m: Int = 0) = LocalTime.of(h, m)

    @Test fun windowWithinADay() {
        assertTrue(DownloadWindow.allows(1, 7, at(1)))
        assertTrue(DownloadWindow.allows(1, 7, at(6, 59)))
        assertFalse(DownloadWindow.allows(1, 7, at(7)))
        assertFalse(DownloadWindow.allows(1, 7, at(0, 30)))
    }

    @Test fun windowPastMidnight() {
        assertTrue(DownloadWindow.allows(23, 6, at(23, 30)))
        assertTrue(DownloadWindow.allows(23, 6, at(3)))
        assertFalse(DownloadWindow.allows(23, 6, at(6)))
        assertFalse(DownloadWindow.allows(23, 6, at(12)))
    }

    @Test fun sameHourMeansAnyTime() {
        assertTrue(DownloadWindow.allows(5, 5, at(14)))
        assertEquals("01:00–07:00", DownloadWindow.label(1, 7))
        assertEquals("23:00", DownloadWindow.clock(-1))
    }
}

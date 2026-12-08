package app.kinostash.desktop

import java.awt.Rectangle
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class WindowMemoryTest {
    private val laptop = listOf(Rectangle(0, 0, 1920, 1080))

    @Test fun onScreenWindowIsReused() = assertTrue(SavedWindow(100, 80, 1200, 800, false).fitsOn(laptop))

    @Test fun windowOnAMonitorThatsGoneIsNot() {
        assertFalse(SavedWindow(2200, 100, 1200, 800, false).fitsOn(laptop))
        assertTrue(SavedWindow(2200, 100, 1200, 800, false).fitsOn(laptop + Rectangle(1920, 0, 2560, 1440)))
    }

    @Test fun titleBarMostlyOffScreenOrTinyWindowIsNot() {
        assertFalse(SavedWindow(1850, 100, 1200, 800, false).fitsOn(laptop)) // only 70 px of the title bar visible
        assertFalse(SavedWindow(100, 100, 200, 150, false).fitsOn(laptop))
    }
}

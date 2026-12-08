package app.kinostash.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppIconTest {
    @Test fun windowIconLoads() {
        val size = AppIcon.intrinsicSize
        assertEquals(256f, size.width); assertEquals(256f, size.height)
    }

    @Test fun installerIconHasSmallAndLargeSizes() {
        val ico = File("icons/kinostash.ico").readBytes()
        val count = (ico[4].toInt() and 0xFF) or ((ico[5].toInt() and 0xFF) shl 8)
        assertTrue("images in .ico: $count", count >= 5)
    }
}

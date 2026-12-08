package app.kinostash.desktop

import app.kinostash.android.ui.TitleTint
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleTintTest {
    private fun hsv(c: androidx.compose.ui.graphics.Color): FloatArray =
        java.awt.Color.RGBtoHSB((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), null)

    @Test fun redPosterGivesRed() {
        val px = IntArray(864) { if (it % 3 == 0) 0xFF101010.toInt() else 0xFFC0201A.toInt() }
        val c = TitleTint.pick(px)!!
        val h = hsv(c)[0] * 360
        assertTrue("hue $h", h < 15 || h > 345)
        assertTrue(hsv(c)[2] > 0.85f)
    }

    @Test fun mostCommonVividHueWins() {
        val px = IntArray(900) { when { it < 500 -> 0xFF1E50C8.toInt(); it < 600 -> 0xFFE0C020.toInt(); else -> 0xFF202020.toInt() } }
        val h = hsv(TitleTint.pick(px)!!)[0] * 360
        assertTrue("hue $h", h in 200f..240f)
    }

    @Test fun greyArtGivesNone() {
        assertNull(TitleTint.pick(IntArray(864) { if (it % 2 == 0) 0xFF808080.toInt() else 0xFF0A0A0A.toInt() }))
        assertNull(TitleTint.pick(IntArray(0)))
        // A speck of colour on a grey poster is not enough.
        assertNull(TitleTint.pick(IntArray(1000) { if (it < 20) 0xFFFF0000.toInt() else 0xFF505050.toInt() }))
    }

    @Test fun dullColourLiftedToReadable() {
        val c = TitleTint.pick(IntArray(500) { 0xFF4A3A30.toInt() + 0 })
        if (c != null) assertTrue(hsv(c)[1] >= 0.44f && hsv(c)[2] > 0.85f)
    }
}

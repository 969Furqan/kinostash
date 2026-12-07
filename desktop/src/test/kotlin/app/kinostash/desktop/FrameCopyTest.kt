package app.kinostash.desktop

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/** The player writes VLC's frames straight into bitmap memory; check what's drawn is what was written. */
class FrameCopyTest {
    @Test fun writesLandInTheBitmap() {
        val w = 64; val h = 36
        val b = Bitmap().apply { allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)) }
        val mem: ByteBuffer = DesktopPlayer.pixelMemory(b, w, h)!!
        // A frame from "VLC": opaque red (BGRA bytes).
        val frame = ByteBuffer.allocateDirect(w * h * 4)
        repeat(w * h) { frame.put(0).put(0).put(0xFF.toByte()).put(0xFF.toByte()) }
        frame.rewind()
        mem.clear(); mem.put(frame); b.notifyPixelsChanged()
        assertEquals(0xFFFF0000.toInt(), b.getColor(10, 10))
        // And an image made for drawing sees it too.
        val img = Image.makeFromBitmap(b)
        val px = Bitmap().apply { allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)) }
        assertTrue(img.readPixels(px, 0, 0))
        assertEquals(0xFFFF0000.toInt(), px.getColor(w - 1, h - 1))
    }

    @Test fun framesNeverExceedTheScreen() {
        val (w, h) = DesktopPlayer.frameSize(3840, 2160)
        assertTrue(w <= 3840 && h <= 2160)
        assertEquals(0, w % 2); assertEquals(0, h % 2)
        assertEquals(DesktopPlayer.frameSize(640, 360), 640 to 360)
    }
}

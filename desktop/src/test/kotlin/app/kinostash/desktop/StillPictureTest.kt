package app.kinostash.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class StillPictureTest {
    @Test fun theSameOrNot() {
        fun picture(n: Int, at: Int = -1) = ByteBuffer.allocateDirect(n).also { b -> for (i in 0 until n) b.put(i, (i % 7).toByte()); if (at >= 0) b.put(at, 99) }
        assertTrue(StillPicture.same(picture(4000), picture(4000)))
        assertFalse(StillPicture.same(picture(4000), picture(4000, at = 0)))
        assertFalse(StillPicture.same(picture(4000), picture(4000, at = 3999)))
        assertTrue("padded at its end", StillPicture.same(picture(4000), picture(4096)))
        // Wherever they've been read up to, and that stays as it was.
        val a = picture(4000).apply { position(100) }; val b = picture(4000).apply { position(4000) }
        assertTrue(StillPicture.same(a, b)); assertEquals(100, a.position()); assertEquals(4000, b.position())
        assertFalse(StillPicture.same(ByteBuffer.allocate(0), picture(10)))
    }

    @Test fun itRestsOnlyWhenNothingIsAskedOfIt() {
        var now = 10_000L
        val s = StillPicture { now }
        fun took(act: () -> Unit): Long { val t = System.nanoTime(); act(); return (System.nanoTime() - t) / 1_000_000 }
        s.wake()
        assertTrue("just asked for something", took { s.rest() } < 100)
        now += StillPicture.SETTLES_MS
        assertTrue("then it rests", took { s.rest() } >= StillPicture.REST_MS - 20)
        // Asked in the middle of it: back at work at once, and no rest right after.
        val t = thread { Thread.sleep(80); s.wake() }
        assertTrue(took { s.rest() } in 60..300); t.join()
        assertTrue(took { s.rest() } < 100)
    }
}

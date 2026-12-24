package app.kinostash.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
import androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
import androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.player.styled.CrashGuard
import app.kinostash.android.player.styled.Frame
import app.kinostash.android.player.styled.Lately
import app.kinostash.android.player.styled.StyledRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

/** What goes into showing anime subtitles, piece by piece. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StyledPiecesTest {
    private fun place(w: Int, h: Int, videoW: Int, videoH: Int, way: Int, ratio: Float = 1f) =
        Frame.of(w, h, videoW, videoH, ratio, way, 1f)?.run { listOf(x, y, width, height) to listOf(top, bottom, left, right) }

    @Test fun theyGoWhereTheFilmIs() {
        val none = listOf(0, 0, 0, 0)
        assertEquals("a wide phone", listOf(160, 0, 1280, 720) to none, place(1600, 720, 1920, 1080, RESIZE_MODE_FIT))
        assertEquals("upright", listOf(0, 597, 720, 405) to none, place(720, 1600, 1920, 1080, RESIZE_MODE_FIT))
        assertEquals("cut to fill a wide phone", listOf(0, 0, 1600, 720) to listOf(90, 90, 0, 0), place(1600, 720, 1920, 1080, RESIZE_MODE_ZOOM))
        assertEquals("cinema on a TV", listOf(0, 138, 1920, 803) to none, place(1920, 1080, 1920, 803, RESIZE_MODE_FIT))
        assertEquals("cinema, cut to fill it", listOf(0, 0, 1920, 1080) to listOf(0, 0, 331, 331), place(1920, 1080, 1920, 803, RESIZE_MODE_ZOOM))
        assertEquals("stretched", listOf(0, 0, 1600, 720) to none, place(1600, 720, 640, 480, RESIZE_MODE_FILL))
        assertEquals("dots wider than high, as on DVDs", listOf(0, 0, 1280, 720) to none, place(1280, 720, 720, 576, RESIZE_MODE_FIT, 64f / 45))
        assertEquals("as good as the same shape", listOf(0, 0, 1920, 1080) to none, place(1920, 1080, 1920, 1088, RESIZE_MODE_FIT))
        assertNull(place(0, 720, 1920, 1080, RESIZE_MODE_FIT)); assertNull(place(1600, 720, 0, 0, RESIZE_MODE_FIT))
    }

    @Test fun drawnSmallerButStillTheSame() {
        val big = Frame.of(3840, 1600, 1920, 1080, 1f, RESIZE_MODE_ZOOM, 1f)!!
        val small = big.within(1920 * 1080)
        assertTrue(small.width * small.height <= 1920 * 1080 * 1.001)
        assertEquals(big.width.toFloat() / big.height, small.width.toFloat() / small.height, 0.01f)
        assertEquals(big.top.toFloat() / big.height, small.top.toFloat() / small.height, 0.002f)
        val fits = Frame.of(1280, 720, 1920, 1080, 1f, RESIZE_MODE_FIT, 1f)!!
        assertTrue(fits === fits.within(1920 * 1080))
    }

    @Test fun howLongALineStays() {
        fun length(s: String) = StyledRenderer.length(s.toByteArray(), 0, s.length)
        assertEquals(2_300L, length("Dialogue: 0:00:00:00,0:00:02:30,0,0,Default,,0,0,0,,Hi"))
        assertEquals(3_723_450L, length("Dialogue: 0:00:00:00,1:02:03:45,0,0,Default,,0,0,0,,Hi"))
        assertNull(length("Dialogue: 0:00:00:00,0:00:02:30,")); assertNull(length("")); assertNull(length("Something else that's long enough, but no line"))
    }

    // --- When the app goes down over one ------------------------------------------------------------

    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private fun endedBy(reason: Int) = shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
        ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setReason(reason).setTimestamp(System.currentTimeMillis()).build(),
    )

    @Test fun aFilmThatTookTheAppDownGetsPlainSubtitles() {
        val first = CrashGuard(app)
        assertFalse(first.film("tt1 a")); first.on()
        endedBy(ApplicationExitInfo.REASON_CRASH_NATIVE)
        val next = CrashGuard(app) // the app is opened again
        assertTrue("that film", next.film("tt1 a"))
        assertFalse("another one", next.film("tt2 b"))
        next.on(); next.off() // it went well
        endedBy(ApplicationExitInfo.REASON_CRASH_NATIVE) // and something else took it down
        val third = CrashGuard(app)
        assertFalse(third.film("tt2 b")); assertTrue("for good", third.film("tt1 a"))
    }

    @Test fun closedOnTheWayIsNoReason() {
        CrashGuard(app).run { film("tt3 c"); on() }
        endedBy(ApplicationExitInfo.REASON_USER_REQUESTED)
        assertFalse(CrashGuard(app).film("tt3 c"))
    }

    @Test @Config(sdk = [28]) fun whereAndroidDoesntSayWhyItTakesTwoTimes() {
        CrashGuard(app).run { film("tt4 d"); on() }
        CrashGuard(app).run { assertFalse(film("tt4 d")); on() }
        assertTrue(CrashGuard(app).film("tt4 d"))
    }

    // --- Lines read lately --------------------------------------------------------------------------

    /** Lines every second, from [at] on; [size] bytes each. */
    private class Lines(var at: Int, val until: Int, val size: Int = 10) : SampleStream {
        override fun isReady() = true
        override fun maybeThrowError() = Unit
        override fun skipData(positionUs: Long) = 0
        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            if (at > until) { buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM); return C.RESULT_BUFFER_READ }
            buffer.timeUs = at * 1_000_000L; buffer.setFlags(C.BUFFER_FLAG_KEY_FRAME)
            buffer.ensureSpaceForWrite(size); buffer.data!!.put(ByteArray(size) { at.toByte() })
            at++
            return C.RESULT_BUFFER_READ
        }
    }
    private fun read(s: Lately, n: Int): List<Int> {
        val b = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        return (1..n).mapNotNull {
            b.clear()
            val r = s.readData(FormatHolder(), b, 0)
            if (r != C.RESULT_BUFFER_READ) return@mapNotNull null
            if (b.isEndOfStream) return@mapNotNull -1
            b.flip(); assertEquals((b.timeUs / 1_000_000).toByte(), b.data!!.get()); assertTrue(b.isKeyFrame)
            (b.timeUs / 1_000_000).toInt()
        }
    }

    @Test fun afterAJumpTheLinesFromJustBeforeComeAgain() {
        val lines = Lines(0, 30); var later = 3_000_000L
        val s = Lately(lines, Format.Builder().build()) { later }
        assertEquals((0..30).toList() + -1, read(s, 33)) // (the first time it says what kind of track it is)
        lines.at = 20; s.jumped()
        assertEquals((8..22).toList(), read(s, 15)) // as long as a line may stay, and the three seconds
        lines.at = 5; s.jumped()
        assertEquals((0..6).toList(), read(s, 7))
        later = 0; lines.at = 20; s.jumped()
        assertEquals("on time: from there on", listOf(20, 21), read(s, 2))
        later = -2_000_000; lines.at = 20; s.jumped()
        assertEquals("earlier: the same", listOf(20, 21), read(s, 2))
    }

    @Test fun notMoreIsKeptThanItNeeds() {
        val lines = Lines(0, 10_000, 100_000); val s = Lately(lines, Format.Builder().build()) { 500_000_000L }
        read(s, 200)
        lines.at = 200; s.jumped()
        assertEquals("four megabytes", 200 - 41, read(s, 1).single())
        val one = Lines(0, 10, 6_000_000); val t = Lately(one, Format.Builder().build()) { 1_000_000L }
        assertEquals(listOf(0, 1), read(t, 3))
    }
}

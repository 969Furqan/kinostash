package app.kinostash.android

import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.media3.common.C
import app.kinostash.android.player.own.Native
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** A film nothing here has a decoder for (there are none at all), in the phone's player: the app decodes it itself. (With KS_DECODERS, see [OwnDecodersTest].) */
class PlayerOwnDecodersTest : PlayerRig() {
    private var bytes = ByteArray(0)
    private val lib = System.getenv("KS_DECODERS")

    @Before fun setUp() { assumeTrue(lib != null); System.setProperty("kinostash.decoders", lib!!); assertTrue(Native.there) }

    override fun film(file: String, range: String?): MockResponse {
        val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
        return MockResponse().setResponseCode(206).setBody(Buffer().write(bytes, from, bytes.size - from)).addHeader("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
    }

    private fun make(vararg how: String) {
        val f = File.createTempFile("own", ".mkv")
        check(ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=322x182:rate=24", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "20", *how, f.path)).inheritIO().start().waitFor() == 0)
        bytes = f.readBytes(); f.delete()
    }

    @Test fun aDonghua() {
        make("-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:keyint=48", "-pix_fmt", "yuv420p10le", "-c:a", "eac3", "-ac", "2")
        play("film.mkv"); val p = player.player!!
        until("it plays") { p.isPlaying && p.currentPosition > 500 }
        p.setVideoSurface(Surface(SurfaceTexture(0))) // (the app's own view has none here)
        assertNull(player.error.value)
        assertEquals(listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), p.currentTracks.groups.filter { it.isSelected && it.isSupported }.map { it.type })
        val c = p.videoDecoderCounters!!
        until("with its picture") { c.apply { ensureUpdated() }.renderedOutputBufferCount > 20 }
        assertEquals(322, p.videoSize.width); assertEquals(182, p.videoSize.height)
        // Somewhere else, and on from there.
        p.seekTo(12_000); until("on from there") { p.isPlaying && p.currentPosition > 13_000 }
        assertNull(player.error.value)
        println("RESULT rendered ${c.renderedOutputBufferCount}, dropped ${c.droppedBufferCount}, skipped ${c.skippedOutputBufferCount}, sound ${p.audioDecoderCounters?.renderedOutputBufferCount}")
    }
}

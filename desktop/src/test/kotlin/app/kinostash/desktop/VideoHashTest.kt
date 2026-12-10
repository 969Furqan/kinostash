package app.kinostash.desktop

import app.kinostash.android.data.VideoHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class VideoHashTest {
    @Test fun sizeOnlyForZeros() {
        val z = ByteArray(VideoHash.CHUNK)
        assertEquals("0000000000020000", VideoHash.compute(z, z, 131_072))
    }

    @Test fun readsLittleEndianLongsAndWraps() {
        val first = ByteArray(VideoHash.CHUNK).also { it[0] = 1 } // little-endian 1
        val last = ByteArray(VideoHash.CHUNK).also { a -> for (i in 0 until 8) a[i] = 0xFF.toByte() } // -1
        assertEquals("%016x".format(131_072L), VideoHash.compute(first, last, 131_072))
        val big = ByteArray(VideoHash.CHUNK).also { it[7] = 0x80.toByte() } // 0x8000000000000000
        assertEquals("0000000000020000", VideoHash.compute(big, big, 131_072)) // two halves overflow away
    }

    @Test fun fileMatchesChunks() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val f = File.createTempFile("vhash", ".mkv").apply { writeBytes(bytes); deleteOnExit() }
        val expected = VideoHash.compute(bytes.copyOfRange(0, VideoHash.CHUNK), bytes.copyOfRange(bytes.size - VideoHash.CHUNK, bytes.size), bytes.size.toLong())
        assertEquals(VideoHash.Info(expected, 200_000), VideoHash.ofFile(f))
        assertNull(VideoHash.ofFile(File.createTempFile("vhash", ".mkv").apply { writeBytes(ByteArray(10)); deleteOnExit() }))
    }

    @Test fun requestExtra() {
        assertEquals("videoHash=00000000000abcde&videoSize=42&filename=My%20Show.S01E01.mkv",
            VideoHash.extra(VideoHash.Info("00000000000abcde", 42), "My Show.S01E01.mkv"))
        assertEquals("filename=a.mkv", VideoHash.extra(null, "a.mkv"))
        assertEquals("", VideoHash.extra(null, null))
    }
}

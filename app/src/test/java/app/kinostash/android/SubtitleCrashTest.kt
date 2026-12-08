package app.kinostash.android

import app.kinostash.android.player.SubtitleCrash
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleCrashTest {
    private fun thrownAt(cls: String) = IllegalArgumentException("Out of range: -128").apply {
        stackTrace = arrayOf(StackTraceElement(cls, "parse", "X.java", 1))
    }

    @Test fun subtitleParserCrashIsRecognised() {
        val inner = thrownAt("androidx.media3.extractor.text.ssa.SsaParser")
        assertTrue(SubtitleCrash.isSubtitleCrash(RuntimeException("Unexpected", inner)))
    }

    @Test fun videoAndNetworkErrorsAreNot() {
        assertFalse(SubtitleCrash.isSubtitleCrash(thrownAt("androidx.media3.extractor.mkv.MatroskaExtractor")))
        val io = java.io.IOException("reset").apply { stackTrace = arrayOf(StackTraceElement("androidx.media3.exoplayer.text.X", "a", "X.java", 1)) }
        assertFalse(SubtitleCrash.isSubtitleCrash(io))
    }
}

package app.kinostash.android

import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.player.Cue
import app.kinostash.android.player.SubtitleFiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineSubtitlesTest {
    @Test fun languageCodesMatchAcrossFormats() {
        assertTrue(OfflineSubtitles.sameLanguage("en", "eng"))
        assertTrue(OfflineSubtitles.sameLanguage("ENG", "en"))
        assertTrue(!OfflineSubtitles.sameLanguage("en", "fre"))
    }

    @Test fun savedSubtitlesAreFoundAndPlayableOffline() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val dir = File(OfflineDownloads.itemDir("dl1"), "subs").apply { mkdirs() }
        File(dir, "en.1.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n")
        val saved = OfflineSubtitles.saved("dl1")
        assertEquals(1, saved.size)
        assertTrue(OfflineSubtitles.hasSaved("dl1", "eng"))
        assertEquals(listOf(Cue(1_000, 2_000, "Hello")), SubtitleFiles.cues(saved[0]))
        // Better-timed ones saved later under the same name are the ones shown.
        File(dir, "en.1.srt").writeText("1\n00:00:01,500 --> 00:00:02,500\nHello\n")
        assertEquals(1_500, SubtitleFiles.cues(saved[0])!!.single().startMs)
    }
}

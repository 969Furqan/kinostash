package app.kinostash.android

import androidx.media3.common.C
import app.kinostash.android.player.TrackMemory
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The phone's player with real files: which subtitles come on, that choosing an addon's never
 * reloads the video, and what carries over to another copy. The two test videos have Spanish
 * subtitles on by default; one has English ones too.
 */
class PlayerSubtitlesTest : PlayerRig() {
    override fun answer(path: String): MockResponse? = when {
        path == "/manifest.json" -> reply("""{"id":"test.subs","name":"Subs","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""")
        path.startsWith("/subtitles/") -> reply("""{"subtitles":[{"id":"1","url":"$base/broken.srt","lang":"eng"},{"id":"2","url":"$base/en.srt","lang":"eng"},{"id":"3","url":"$base/fr.srt","lang":"fre"}]}""")
        path == "/broken.srt" -> reply("<html>Busy</html>")
        path == "/en.srt" -> reply("1\n00:00:00,000 --> 00:03:00,000\nADDON ENGLISH\n")
        path == "/fr.srt" -> reply("1\n00:00:00,000 --> 00:03:00,000\nADDON FRENCH\n")
        else -> null
    }

    @Before fun setUp() {
        runBlocking { Core.addons.install("$base/manifest.json") }
        Core.settings.subtitleLanguage = "en"
    }

    private fun texts() = player.tracks(C.TRACK_TYPE_TEXT)

    @Test fun addonSubtitlesTakeTheFilesPlaceWhenItLacksYourLanguage() {
        play("spanish-only.mkv")
        until("the addon's English lines") { shown() == listOf("ADDON ENGLISH") }
        pass(1_000)
        assertEquals(listOf("ADDON ENGLISH"), shown()) // not the file's Spanish ones on top
        assertEquals("English · addon", texts().single { it.selected }.label) // the broken one isn't listed
        assertEquals(2, texts().size)
    }

    @Test fun theFilesOwnComeFirst() {
        play("own-subtitles.mkv")
        until("the file's English lines") { shown() == listOf("OWN ENGLISH") }
        pass(2_000)
        assertEquals(listOf("OWN ENGLISH"), shown())
        assertTrue(texts().none { it.addon != null }) // no need to load any
    }

    @Test fun offMeansOff() {
        Core.settings.subtitleLanguage = ""
        play("spanish-only.mkv")
        until("playing") { player.positionMs.longValue > 1_000 }
        assertEquals(emptyList<String>(), shown())
        assertTrue(texts().none { it.selected })
    }

    @Test fun choosingAnAddonSubtitleDoesntTouchTheVideo() {
        play("own-subtitles.mkv")
        until("the file's English lines") { shown() == listOf("OWN ENGLISH") }
        until("the addons' list") { player.availableSubs.value.size == 3 }
        val before = player.player!!.currentPosition
        player.loadAddonSubtitle("fre")
        until("the French lines") { shown() == listOf("ADDON FRENCH") }
        assertTrue(player.player!!.currentPosition >= before)
        assertEquals("fre", TrackMemory.subtitles(title))
        // Its delay follows at once: three minutes later there's nothing to show yet.
        repeat(6) { player.changeSubtitleDelay(30_000) }
        until("nothing yet") { shown().isEmpty() }
        repeat(6) { player.changeSubtitleDelay(-30_000) }
        until("the French lines again") { shown() == listOf("ADDON FRENCH") }
        // One of the file's own, then off.
        player.selectTrack(C.TRACK_TYPE_TEXT, texts().first { it.label == "Spanish" })
        until("the file's Spanish lines") { shown() == listOf("PROPIO") }
        pass(1_000)
        assertEquals(listOf("PROPIO"), shown())
        player.selectTrack(C.TRACK_TYPE_TEXT, null)
        until("nothing") { shown().isEmpty() }
        pass(1_000)
        assertEquals(emptyList<String>(), shown())
        assertEquals(0, reloads)
    }

    @Test fun anotherCopyKeepsYourSubtitles() {
        play("own-subtitles.mkv")
        until("the addons' list") { player.availableSubs.value.size == 3 && texts().size == 2 }
        player.loadAddonSubtitle("fre")
        until("the French lines") { shown() == listOf("ADDON FRENCH") }
        player.switchSource(copy("spanish-only.mkv"))
        until("the other copy") { reloads == 1 && player.isPlaying.value && texts().count { it.addon == null } == 1 }
        pass(1_000)
        assertEquals(listOf("ADDON FRENCH"), shown())
        assertEquals("French · addon", texts().single { it.selected }.label)
        assertFalse(player.player!!.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT))
    }

    @Test fun anotherCopyWithoutYourLanguageGetsAnAddons() {
        play("own-subtitles.mkv")
        until("the file's English lines") { shown() == listOf("OWN ENGLISH") }
        player.selectTrack(C.TRACK_TYPE_TEXT, texts().first { it.label == "English" })
        until("the addons' list") { player.availableSubs.value.size == 3 }
        player.switchSource(copy("spanish-only.mkv"))
        until("the addon's English lines") { shown() == listOf("ADDON ENGLISH") }
    }
}

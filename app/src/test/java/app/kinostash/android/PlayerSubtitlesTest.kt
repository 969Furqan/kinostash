package app.kinostash.android

import androidx.media3.common.C
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.server.ServerUrls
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
        path == "/fit/manifest.json" -> reply("""{"id":"test.fit","name":"Fit","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""")
        path.startsWith("/fit/subtitles/") -> reply((listOf(listOf("DVD", "eng", "Film.2020.DVDRip.XviD-aXXo"), listOf("LATE", "eng", "Film.2020.BluRay.x264-LATE"), listOf("GOOD", "eng", "Film.2020.720p.BluRay.x264-GOOD"),
            listOf("FR", "fre", "Film.2020.BluRay-FR"), listOf("DE", "ger", "Film.2020.BluRay-DE")) + listOfNotNull(listOf("EXACT", "eng", "Film", "h").takeIf { "videoHash=" in path }))
            .joinToString(",", "{\"subtitles\":[", "]}") { s -> """{"id":"${s[0]}","url":"$base/fit/srt/${s[0]}","lang":"${s[1]}","movieReleaseName":"${s[2]}","m":"${s.getOrElse(3) { "i" }}"}""" })
        path.startsWith("/fit/srt/") -> path.substringAfterLast('/').let { name ->
            fun at(ms: Int) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
            reply((0 until 120).joinToString("\n\n") { n -> val ms = n * 1_500 + (n * 37 % 11) * 40 + (if (name == "DVD") n * 13 else if (name == "LATE") 700 else 0); "${n + 1}\n${at(ms)} --> ${at(ms + 1_000)}\n$name $n" })
        }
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

    /** A torrent from the streaming server; its first and last pieces (the fingerprint) take a while to come. */
    override fun film(file: String, range: String?) = if (!file.startsWith("0?")) video(file, range) else {
        if (range?.substringAfterLast('-')?.toIntOrNull() != null) pieces.await(15, java.util.concurrent.TimeUnit.SECONDS)
        video("spanish-only.mkv", range)
    }
    private val pieces = java.util.concurrent.CountDownLatch(1)

    /** Of the ones made for such a copy the badly timed one gives way, and at last the one made for this very file comes on. */
    @Test fun theSubtitleThatFitsThisCopy() {
        runBlocking { Core.addons.addons.value.toList().forEach(Core.addons::remove); Core.addons.install("$base/fit/manifest.json") }
        val before = Core.server; Core.server = FakeServer(); ServerUrls.base = "$base/video"
        try {
            hand(request("x").copy(stream = StreamItem("Test", "Test 1080p", "", "ab".repeat(20), 0, null, emptyList(), "Film.2020.1080p.BluRay.x264-XYZ.mkv"))); open(null)
            val seen = LinkedHashSet<String>()
            fun see(what: String, name: String) = until(what) { shown().firstOrNull()?.let { seen += it.substringBefore(' ') }; name in seen }
            see("the one that's timed well", "GOOD")
            pass(1_000)
            assertEquals("English · BluRay GOOD", texts().single { it.selected }.label)
            pieces.countDown()
            see("the one made for this very file", "EXACT")
            assertTrue("$seen", "DVD" !in seen && seen.last() == "EXACT")
            assertEquals("English · made for this file", texts().single { it.selected }.label)
        } finally { Core.server = before; ServerUrls.base = ServerUrls.BASE_URL }
    }

    /** A link's fingerprint is there from the start. One you pick instead stays. */
    @Test fun oneYouPickStays() {
        runBlocking { Core.addons.addons.value.toList().forEach(Core.addons::remove); Core.addons.install("$base/fit/manifest.json") }
        hand(request("spanish-only.mkv").copy(stream = copy("spanish-only.mkv").copy(filename = "Film.2020.1080p.BluRay.x264-ABC.mkv"))); open(null)
        until("the one made for this very file") { shown().any { it.startsWith("EXACT") } }
        player.selectTrack(C.TRACK_TYPE_TEXT, texts().first { "LATE" in it.label })
        until("yours") { shown().any { it.startsWith("LATE") } }
        pass(7_000)
        assertEquals("English · BluRay LATE", texts().single { it.selected }.label)
        assertEquals("EXACT", player.availableSubs.value.first().id)
    }

    /** Of several sound tracks: the original's, unless you want another in general, chose one for this title, or picked a copy in one. */
    @Test fun theSoundYouWant() {
        fun wanted() = player.player!!.trackSelectionParameters.preferredAudioLanguages.toList()
        TrackMemory.rememberOriginal(title, listOf("jpn"), 100)
        play("own-subtitles.mkv") // (English comes first in it)
        assertEquals(listOf("ja"), wanted())
        controller!!.pause().stop().destroy()
        Core.settings.soundLanguage = "de"
        try {
            play("own-subtitles.mkv")
            assertEquals(listOf("de", "ja"), wanted())
            until("playing") { player.isPlaying.value }
            player.switchSource(copy("spanish-only.mkv").copy(description = "Film 2020 Castellano 1080p"), byHand = true)
            assertEquals(listOf("es", "ja"), wanted())
            until("the other copy") { reloads >= 1 && player.isPlaying.value }
            player.switchSource(copy("own-subtitles.mkv").copy(description = "Film 2020 GERMAN 1080p"), byHand = true)
            assertEquals("back to your setting", listOf("de", "ja"), wanted())
        } finally { Core.settings.soundLanguage = "" }
    }
}

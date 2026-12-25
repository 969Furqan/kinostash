package app.kinostash.android

import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.TrackMemory
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The phone's player with real files in a language you don't speak: subtitles that don't say what they're in, and a copy with none you can read. */
class NothingToReadTest : PlayerRig() {
    /** What the addon has: names, and their files. */
    @Volatile private var has = listOf<Pair<String, String>>()
    @Volatile private var subtitles = "[]"

    override fun answer(path: String): MockResponse? = when {
        path == "/manifest.json" -> reply("""{"id":"test.read","name":"Read","version":"1","resources":["stream","subtitles"],"types":["movie"],"catalogs":[]}""")
        path.startsWith("/stream/") -> reply(has.joinToString(",", "{\"streams\":[", "]}") { (name, file) -> """{"name":"Test 1080p","title":"$name","url":"$base/video/$file"}""" })
        path.startsWith("/subtitles/") -> reply("{\"subtitles\":$subtitles}")
        path == "/en.srt" -> reply("1\n00:00:00,000 --> 00:03:00,000\nADDON ENGLISH\n")
        else -> null
    }

    @Before fun setUp() {
        runBlocking { Core.addons.addons.value.toList().forEach(Core.addons::remove); Core.addons.install("$base/manifest.json") }
        Core.settings.subtitleLanguage = "en"
        TrackMemory.rememberOriginal(title, listOf("zho"), 100)
    }

    private fun named(name: String, file: String) = StreamItem("Read", "Test 1080p", name, null, null, "$base/video/$file", emptyList(), null)
    private fun watch(name: String, file: String) { hand(request(file).copy(stream = named(name, file))); open(null) }
    /** The copy that's on now plays. */
    private fun plays() { val from = player.positionMs.longValue; until("playing") { player.isPlaying.value && player.positionMs.longValue > from + 300 } }
    /** Whether there's anything to read is clear six seconds in. (After eight without a picture, and there's no screen here, the player would look for another decoder.) */
    private fun decided() = pass(6_300)
    private fun how() = "at ${player.positionMs.longValue} ms of ${player.durationMs.longValue}, playing ${player.isPlaying.value}, buffering ${player.isBuffering.value}, ${player.error.value}, ${player.status.value}, " +
        "${player.tracks(androidx.media3.common.C.TRACK_TYPE_TEXT).map { it.label to it.selected }}, state ${player.player?.playbackState}, buffered ${player.player?.bufferedPosition}, reloads $reloads"

    @Test fun oneThatDoesntSayComesOn() {
        watch("Show 1080p", "unnamed.mkv")
        until("the film's lines") { shown() == listOf("OWN ENGLISH") }
        decided(); assertEquals(how(), listOf("OWN ENGLISH"), shown()); assertNull("they may well be right", player.unread.offer.value)
    }

    @Test fun unlessTheCopyIsForOthers() {
        watch("[GM-Team][国漫][Show][2026][05][GB][1080P]", "unnamed.mkv")
        plays(); pass(2_000); assertEquals(emptyList<String>(), shown())
        // Another copy, that isn't.
        player.switchSource(named("Show 1080p", "unnamed.mkv")); until("the film's lines") { shown() == listOf("OWN ENGLISH") }
    }

    @Test fun anAddonsAreSurer() {
        subtitles = """[{"id":"1","url":"$base/en.srt","lang":"eng"}]"""
        watch("Show 1080p", "unnamed.mkv")
        until("the addon's lines") { shown() == listOf("ADDON ENGLISH") }
        decided(); assertEquals(listOf("ADDON ENGLISH"), shown()); assertNull(player.unread.offer.value)
    }

    @Test fun anotherCopyIsOffered() {
        has = listOf("Show 1080p" to "spanish-only.mkv", "[GM-Team][国漫][Show] 1080p" to "part0.ts", "Show 1080p EngSubs" to "own-subtitles.mkv")
        watch("Show 1080p", "spanish-only.mkv"); plays(); decided()
        assertTrue("by then, so where it isn't there by then it's not coming: ${how()}", player.unread.offer.value != null)
        assertEquals("Show 1080p EngSubs" to "English", player.unread.offer.value!!.description to player.unread.language)
        player.pickSource(player.unread.offer.value!!)
        until("the lines of that one") { shown() == listOf("OWN ENGLISH") }
        decided(); assertNull(player.unread.offer.value)
    }

    @Test fun notWhenTheresNoNeed() {
        has = listOf("Show 1080p EngSubs" to "own-subtitles.mkv", "Show 1080p" to "no-subtitles.mkv", "Show 1080p HardSubs English" to "no-subtitles.mkv")
        // They're in the picture, going by its name.
        watch("Show 1080p HardSubs English", "no-subtitles.mkv"); plays(); decided(); assertNull(player.unread.offer.value)
        // Nobody says so of this one.
        player.switchSource(named("Show 1080p", "no-subtitles.mkv")); until("the offer") { player.unread.offer.value != null }
        // You speak it, or don't want any.
        TrackMemory.rememberOriginal(title, listOf("eng"), 200); player.switchSource(named("Show 1080p ", "no-subtitles.mkv")); assertNull(player.unread.offer.value)
        plays(); decided(); assertTrue(how(), player.isPlaying.value); assertNull(player.unread.offer.value)
    }

    @Test fun noneIfYouDontWantAny() {
        has = listOf("Show 1080p EngSubs" to "own-subtitles.mkv"); Core.settings.subtitleLanguage = ""
        watch("Show 1080p", "no-subtitles.mkv"); plays(); decided(); assertNull(player.unread.offer.value)
    }
}

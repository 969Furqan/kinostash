package app.kinostash.android

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.VideoSize
import app.kinostash.android.Mkv.attachments
import app.kinostash.android.Mkv.cluster
import app.kinostash.android.Mkv.file
import app.kinostash.android.Mkv.film
import app.kinostash.android.Mkv.line
import app.kinostash.android.Mkv.mkvWithIndex
import app.kinostash.android.Mkv.packing
import app.kinostash.android.Mkv.picture
import app.kinostash.android.Mkv.track
import app.kinostash.android.Mkv.zlib
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.player.styled.StyledView
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The film's own subtitles in the phone's player: earlier and later, packed ones, and an anime's: in plain letters where libass isn't
 * there, else as they were made. (That with the real libass, where KS_STYLED says where our layer over it is, built for this computer.)
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerStyledTest : PlayerRig() {
    private var bytes = ByteArray(0)
    private val lib = System.getenv("KS_STYLED")
    private val dejavu = File("/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf")

    @Before fun setUp() {
        Core.settings.subtitleLanguage = "en"; Core.settings.subtitleOwnLook = true; Core.settings.subtitleSizePercent = 100
        if (lib != null) { System.setProperty("kinostash.styled", lib); System.setProperty("kinostash.fonts", "/usr/share/fonts/truetype/dejavu") }
        else System.setProperty("kinostash.styled", "/nowhere")
        runBlocking { Core.addons.install("$base/manifest.json") }
    }

    override fun answer(path: String): MockResponse? = when {
        path == "/manifest.json" -> reply("""{"id":"test.styled","name":"Subs","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""")
        path.startsWith("/subtitles/") -> reply("""{"subtitles":[{"id":"1","url":"$base/fr.ass","lang":"fre"}]}""")
        path == "/fr.ass" -> reply(Mkv.ASS_HEADER.replace("Test font", "DejaVu Serif") + "Dialogue: 0,0:00:00.00,0:01:00.00,Default,,0,0,0,,{\\an7\\pos(0,0)\\c&H0000FF&}ADDON\n")
        else -> null
    }
    override fun film(file: String, range: String?): MockResponse {
        val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
        return MockResponse().setResponseCode(206).setBody(Buffer().write(bytes, from, bytes.size - from)).addHeader("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
    }

    private fun lines(words: (Int) -> ByteArray) = (0 until 60).map { s -> cluster(s * 1_000L, picture(0), line(2, 0, 1_000, words(s)), picture(500)) }
    private fun ass(n: Int, words: String) = "$n,0,Default,,0,0,0,,$words".toByteArray()

    @Test fun theFilmsOwnSubtitlesCanBeEarlierAndLater() {
        bytes = mkvWithIndex(listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/UTF8", null, "eng", packing(0))), ByteArray(0), lines { zlib("LINE $it".toByteArray()) })
        play("film.mkv")
        until("a line") { shown().singleOrNull()?.startsWith("LINE") == true }
        player.seekTo(10_500); player.pause()
        until("the line there") { shown() == listOf("LINE 10") }
        player.changeSubtitleDelay(3_000) // three seconds later: it's the turn of the one from three seconds ago
        player.seekTo(20_500); until("three seconds later") { shown() == listOf("LINE 17") }
        player.changeSubtitleDelay(-6_000)
        player.seekTo(30_500); until("three seconds earlier") { shown() == listOf("LINE 33") }
        player.changeSubtitleDelay(3_000)
        player.seekTo(40_500); until("on time") { shown() == listOf("LINE 40") }
        assertEquals(1, reloads.coerceAtLeast(1))
    }

    @Test fun animeSubtitlesInPlainLettersWithoutLibass() {
        assumeTrue(lib == null)
        bytes = mkvWithIndex(listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/ASS", Mkv.ASS_HEADER.toByteArray())), attachments(file("a.ttf", byteArrayOf(0, 1, 0, 0, 5))), lines { ass(it, "{\\pos(10,10)}WORDS $it") })
        play("film.mkv")
        until("the words") { shown().singleOrNull()?.startsWith("WORDS") == true }
        assertTrue(player.haveOwnLook)
        assertFalse(player.styled.can)
    }

    // --- With libass -------------------------------------------------------------------------------

    private fun view(): StyledView {
        fun find(v: android.view.View): StyledView? = v as? StyledView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(player.window.decorView)!!
    }
    /** The film's picture at [ms] is about to be on (there's no real decoder here). */
    private fun onScreen(ms: Long) = player.styled.onVideoFrameAboutToBeRendered(ms * 1_000, System.nanoTime(), Format.Builder().setWidth(640).setHeight(360).build(), null)
    /** (Robolectric's bitmaps have red and blue the other way round in memory; Android's are checked on a real one, .github/android-ui-check.) */
    private var blue = false
    /** What's drawn over the film: how many dots there are of each colour, within a part of it (0..1). */
    private fun dots(left: Float = 0f, top: Float = 0f, right: Float = 1f, bottom: Float = 1f): Map<String, Int> {
        val v = view(); val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        val all = IntArray(b.width * b.height); b.getPixels(all, 0, b.width, 0, 0, b.width, b.height)
        val seen = HashMap<String, Int>()
        for (y in (b.height * top).toInt() until (b.height * bottom).toInt()) for (x in (b.width * left).toInt() until (b.width * right).toInt()) {
            val c = all[y * b.width + x]; if (c ushr 24 < 200) continue
            val r = c shr 16 and 255; val g = c shr 8 and 255; val bl = c and 255
            val name = when { r > 180 && g > 180 && bl > 180 -> "white"; r > 180 && g < 90 && bl < 90 -> "red"; bl > 180 && g < 90 && r < 90 -> { blue = true; "red" }; g > 150 && r < 110 && bl < 110 -> "green"; else -> continue }
            seen.merge(name, 1, Int::plus)
        }
        return seen
    }
    private fun untilDrawn(what: String, ms: () -> Long, ok: () -> Boolean) = until(what) { onScreen(ms()); pass(100); ok() }

    private fun anime() {
        assumeTrue(lib != null && dejavu.exists())
        bytes = mkvWithIndex(
            listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/ASS", Mkv.ASS_HEADER.replace("Test font", "DejaVu Serif").toByteArray(), "eng", packing(null))),
            attachments(file("a.ttf", dejavu.readBytes())), lines { zlib(ass(it, if (it % 2 == 0) "{\\an7\\pos(0,0)\\c&H00FF00&}GREEN" else "{\\an3}WHITE")) },
        )
        play("film.mkv")
        player.styled.video = VideoSize(640, 360)
    }

    @Test fun animeSubtitlesAsTheyWereMade() {
        anime()
        untilDrawn("the green sign, top left", { 4_500 }) { (dots(0f, 0f, 0.6f, 0.6f)["green"] ?: 0) > 50 && dots().keys == setOf("green") }
        untilDrawn("the white words, bottom right", { 5_500 }) { (dots(0.4f, 0.5f, 1f, 1f)["white"] ?: 0) > 50 && dots().keys == setOf("white") }
        assertEquals(emptyList<String>(), shown()) // and not in plain letters as well
        player.changeSubtitleDelay(1_000)
        untilDrawn("the sign, a second later", { 5_500 }) { dots().keys == setOf("green") }
        player.changeSubtitleDelay(-1_000)
        // In plain letters, and back.
        player.keepOwnLook(false)
        until("plain letters") { onScreen(5_500); shown().any { it.startsWith("GREEN") || it.startsWith("WHITE") } }
        until("nothing drawn any more") { onScreen(5_500); dots().isEmpty() }
        player.keepOwnLook(true)
        untilDrawn("drawn again", { player.player!!.currentPosition }) { dots().isNotEmpty() && shown().isEmpty() }
        // Off, and on again.
        player.selectTrack(C.TRACK_TYPE_TEXT, null)
        until("off") { onScreen(5_500); dots().isEmpty() }
    }

    @Test fun whatYouPickedStaysAfterAReconnect() {
        assumeTrue(lib != null && dejavu.exists())
        val head = Mkv.ASS_HEADER.replace("Test font", "DejaVu Serif").toByteArray()
        fun sign(n: Int, colour: String) = ass(n, "{\\an7\\pos(0,0)\\c&H$colour&}SIGN")
        bytes = mkvWithIndex(
            listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/ASS", head), track(3, Mkv.SUBTITLES, "S_TEXT/ASS", head)), attachments(file("a.ttf", dejavu.readBytes())),
            (0 until 60).map { s -> cluster(s * 1_000L, picture(0), line(2, 0, 1_000, sign(s, "00FF00")), line(3, 0, 1_000, sign(s, "FFFFFF"))) },
        )
        play("film.mkv"); player.styled.video = VideoSize(640, 360)
        untilDrawn("the first one", { 4_500 }) { dots().keys == setOf("green") }
        player.selectTrack(C.TRACK_TYPE_TEXT, player.tracks(C.TRACK_TYPE_TEXT)[1]) // (both are English: the whole of it, and signs and songs only)
        untilDrawn("the second one", { player.player!!.currentPosition }) { dots().keys == setOf("white") }
        val loaded = reloads
        player.retry()
        until("loaded again") { reloads > loaded }
        untilDrawn("the second one again", { player.player!!.currentPosition }) { dots().keys == setOf("white") }
        assertEquals(listOf(false, true), player.tracks(C.TRACK_TYPE_TEXT).map { it.selected })
    }

    @Test fun anAddonsFileKeepsItsLookToo() {
        anime()
        untilDrawn("the film's own", { 4_500 }) { dots().keys == setOf("green") }
        until("the addon's French one") { player.availableSubs.value.isNotEmpty() }
        player.loadAddonSubtitle("fre")
        untilDrawn("the addon's, red", { 4_500 }) { dots().keys == setOf("red") }
        assertTrue(player.styled.fileShown)
        assertEquals(emptyList<String>(), shown())
        player.keepOwnLook(false)
        until("in plain letters") { onScreen(4_500); shown() == listOf("ADDON") && dots().isEmpty() }
        player.keepOwnLook(true)
        untilDrawn("as it was made", { 4_500 }) { dots().keys == setOf("red") && shown().isEmpty() }
        val own = player.tracks(C.TRACK_TYPE_TEXT).first { it.addon == null }
        player.selectTrack(C.TRACK_TYPE_TEXT, own)
        untilDrawn("the film's own again", { player.player!!.currentPosition }) { dots().keys.let { it == setOf("green") || it == setOf("white") } }
        assertFalse(player.styled.fileShown)
        assertTrue(blue)
    }
}

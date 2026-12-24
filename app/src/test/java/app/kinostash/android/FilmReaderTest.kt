package app.kinostash.android

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.CueDecoder
import app.kinostash.android.Mkv.attachments
import app.kinostash.android.Mkv.cluster
import app.kinostash.android.Mkv.file
import app.kinostash.android.Mkv.film
import app.kinostash.android.Mkv.line
import app.kinostash.android.Mkv.mkv
import app.kinostash.android.Mkv.packing
import app.kinostash.android.Mkv.picture
import app.kinostash.android.Mkv.track
import app.kinostash.android.Mkv.zlib
import app.kinostash.android.player.styled.FilmFonts
import app.kinostash.android.player.styled.FilmReader
import app.kinostash.android.player.styled.MkvReader
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Reading .mkv files: the fonts in them, subtitles as they are, and ones packed the way old tools did. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FilmReaderTest {
    private val folder: File = Files.createTempDirectory("ks-fonts").toFile()
    private val fonts = FilmFonts(File(folder, "film"), 10_000_000)
    @After fun tidy() { folder.deleteRecursively() }

    private class Track : TrackOutput {
        var format: Format? = null
        val samples = ArrayList<Triple<Long, Int, ByteArray>>() // when, flags, what
        private val data = ByteArrayOutputStream()
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val b = ByteArray(length); val n = input.read(b, 0, length)
            if (n < 0) { if (allowEndOfInput) return n; throw java.io.EOFException() }
            data.write(b, 0, n); return n
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { val b = ByteArray(length); data.readBytes(b, 0, length); this.data.write(b) }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val all = data.toByteArray(); samples += Triple(timeUs / 1000, flags, all.copyOfRange(all.size - offset - size, all.size - offset))
        }
        /** The words, of lines that were read already. */
        fun words() = samples.map { (at, _, b) -> CueDecoder().decode(at * 1000, b, 0, b.size).cues.joinToString("|") { it.text.toString() } }
        fun lines() = samples.map { String(it.third) }
    }
    private class Out : ExtractorOutput {
        val tracks = LinkedHashMap<Int, Track>()
        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { Track() }
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }

    /** Reads [bytes] as the player does; the connection breaks at each of [breaks] and is picked up there again. */
    private fun read(bytes: ByteArray, vararg breaks: Int): Out {
        val out = Out(); val reader = MkvReader(fonts); reader.init(out)
        val left = breaks.sorted().toMutableList()
        var at = 0L
        assertTrue(reader.sniff(DefaultExtractorInput(source(bytes, 0, mutableListOf()), 0, bytes.size.toLong())))
        reader.seek(0, 0)
        while (true) {
            val input = DefaultExtractorInput(source(bytes, at.toInt(), left), at, bytes.size.toLong())
            try {
                val jump = PositionHolder()
                while (true) when (reader.read(input, jump)) {
                    Extractor.RESULT_CONTINUE -> Unit
                    Extractor.RESULT_SEEK -> { at = jump.position; break }
                    else -> return out
                }
            } catch (_: IOException) { at = input.position }
        }
    }
    private fun source(bytes: ByteArray, from: Int, breaks: MutableList<Int>) = object : DataReader {
        var at = from
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at == bytes.size) return C.RESULT_END_OF_INPUT
            breaks.firstOrNull()?.takeIf { at >= it }?.let { breaks.removeAt(0); throw IOException("gone") }
            val n = minOf(length, bytes.size - at, 700, (breaks.firstOrNull() ?: Int.MAX_VALUE) - at)
            bytes.copyInto(buffer, offset, at, at + n); at += n
            return n
        }
    }

    private fun font(size: Int, seed: Int = 1) = byteArrayOf(0, 1, 0, 0) + ByteArray(size - 4) { (it * 31 + seed).toByte() }
    private val header = Mkv.ASS_HEADER.toByteArray()
    private fun ass(n: Int, words: String) = "$n,0,Default,,0,0,0,,$words".toByteArray()

    @Test fun assComesAsItIsWithTheFontsInTheFilm() {
        val a = font(200_000); val b = "OTTO".toByteArray() + ByteArray(5_000) { 7 }
        val film = mkv(
            listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/ASS", header)),
            attachments(file("A.ttf", a), file("cover.jpg", byteArrayOf(-1, -40, -1, -32) + ByteArray(90_000), "image/jpeg"), file("B.otf", b, "application/octet-stream"), file("A.ttf", a)),
            cluster(0, picture(0), line(2, 100, 1_500, ass(0, "{\\pos(10,20)}Sign, with a comma"))), cluster(2_000, picture(0), line(2, 40, 2_000, ass(1, "Next")), picture(80)),
        )
        val out = read(film)
        val t = out.tracks[2]!!
        assertEquals(MimeTypes.TEXT_SSA, t.format!!.sampleMimeType)
        assertArrayEquals(header, t.format!!.initializationData[1])
        assertTrue(t.format!!.customData === fonts)
        assertEquals(listOf("Dialogue: 0:00:00:00,0:00:01:50,0,0,Default,,0,0,0,,{\\pos(10,20)}Sign, with a comma", "Dialogue: 0:00:00:00,0:00:02:00,1,0,Default,,0,0,0,,Next"), t.lines())
        assertEquals(listOf(100L, 2_040L), t.samples.map { it.first })
        assertEquals(3, out.tracks[1]!!.samples.size)
        val kept = fonts.listen(null)
        assertEquals(listOf("A.ttf", "B.otf"), kept.map { it.name })
        assertArrayEquals(a, kept[0].file.readBytes()); assertArrayEquals(b, kept[1].file.readBytes())
    }

    @Test fun aBrokenConnectionInTheMiddleOfAFontOrALine() {
        val a = font(300_000); val b = font(150_000, 5)
        val film = mkv(
            listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/ASS", header, "eng", packing(0))), attachments(file("A.ttf", a), file("B.ttf", b)),
            cluster(0, *(0 until 40).flatMap { listOf(picture(it * 40), line(2, it * 40, 40, zlib(ass(it, "Line number $it")))) }.toTypedArray()),
        )
        val whole = read(film).tracks[2]!!.lines()
        assertEquals(40, whole.size)
        val r = java.util.Random(7)
        repeat(30) { n ->
            val again = FilmFonts(File(folder, "again$n"), 10_000_000)
            val out = Out(); val breaks = IntArray(1 + r.nextInt(12)) { r.nextInt(film.size) }
            // (With a new place for the fonts each time.)
            val reader = MkvReader(again); reader.init(out)
            var at = 0L; val left = breaks.sorted().toMutableList()
            loop@ while (true) {
                val input = DefaultExtractorInput(source(film, at.toInt(), left), at, film.size.toLong())
                try { while (true) if (reader.read(input, PositionHolder()) == Extractor.RESULT_END_OF_INPUT) break@loop } catch (_: IOException) { at = input.position }
            }
            assertEquals("breaks at ${breaks.sorted()}", whole, out.tracks[2]!!.lines())
            assertEquals(40, out.tracks[1]!!.samples.size)
            val kept = again.listen(null)
            assertEquals("breaks at ${breaks.sorted()}", listOf("A.ttf", "B.ttf"), kept.map { it.name })
            assertArrayEquals(a, kept[0].file.readBytes()); assertArrayEquals(b, kept[1].file.readBytes())
        }
    }

    @Test fun packedSubtitlesAreUnpacked() {
        val srt = track(3, Mkv.SUBTITLES, "S_TEXT/UTF8", null, "eng", packing(0)) // said outright: the whole film was refused for it
        val ass = track(2, Mkv.SUBTITLES, "S_TEXT/ASS", header, "eng", packing(null)) // not said: the packed bytes were shown
        val high = track(300, Mkv.SUBTITLES, "S_TEXT/UTF8", null, "fre", packing(0))
        val out = read(mkv(listOf(film(), ass, srt, high), cluster(0, picture(0),
            line(2, 0, 1_000, zlib(ass(0, "Packed ".repeat(60)))), line(3, 10, 1_000, zlib("Hello there\nyou".toByteArray())), line(300, 20, 1_000, zlib("Salut".toByteArray())),
            line(3, 1_200, 1_000, "Not packed, after all".toByteArray()), line(3, 2_400, 500, zlib("Damaged words that are long enough".toByteArray()).also { it.fill(9, 6, it.size) }), line(3, 3_000, 500, zlib("Goes on".toByteArray())))))
        assertEquals("Dialogue: 0:00:00:00,0:00:01:00,0,0,Default,,0,0,0,,${"Packed ".repeat(60)}", out.tracks[2]!!.lines().single())
        assertEquals(listOf("Hello there\nyou", "Not packed, after all", "Goes on"), out.tracks[3]!!.words())
        assertEquals(listOf("Salut"), out.tracks[300]!!.words())
        assertEquals("fr", out.tracks[300]!!.format!!.language)
        assertEquals(1, out.tracks[1]!!.samples.size)
    }

    @Test fun subtitlesNobodyCanUnpackDontKeepTheFilmFromPlaying() {
        val out = read(mkv(listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/UTF8", null, "eng", packing(1)), track(3, Mkv.SUBTITLES, "S_TEXT/UTF8")),
            cluster(0, picture(0), line(2, 0, 1_000, "BZh91AY".toByteArray()), line(3, 0, 1_000, "Plain".toByteArray()), picture(40))))
        assertEquals(setOf(1, 3), out.tracks.keys)
        assertEquals(listOf("Plain"), out.tracks[3]!!.words())
        assertEquals(2, out.tracks[1]!!.samples.size)
    }

    @Test fun aStrippedBeginningIsPutBack() {
        val out = read(mkv(listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/UTF8", null, "eng", packing(3, "He".toByteArray()))), cluster(0, picture(0), line(2, 0, 1_000, "llo".toByteArray()))))
        assertEquals(2, out.tracks.size) // (Media3 does that for sound and pictures; what matters is that the film is read)
        assertEquals(1, out.tracks[1]!!.samples.size)
    }

    @Test fun noMoreFontsThanThereIsRoomFor() {
        val few = FilmFonts(File(folder, "few"), 250_000)
        val out = Out(); val film = mkv(listOf(film(), track(2, Mkv.SUBTITLES, "S_TEXT/ASS", header)), attachments(file("A", font(200_000)), file("B", font(100_000)), file("C", font(40_000))), cluster(0, picture(0)))
        val reader = MkvReader(few); reader.init(out)
        val input = DefaultExtractorInput(source(film, 0, mutableListOf()), 0, film.size.toLong())
        while (reader.read(input, PositionHolder()) != Extractor.RESULT_END_OF_INPUT) Unit
        assertEquals(listOf("A", "C"), few.listen(null).map { it.name })
        few.delete(); assertTrue(!File(folder, "few").exists())
    }

    @Test fun onlyMkvFilesAreReadInOurWay() {
        val all = FilmReader { fonts }.createExtractors(android.net.Uri.parse("http://x/film.mkv"), emptyMap())
        assertEquals(1, all.count { it is MkvReader })
        assertTrue(all.size > 10)
        assertNotNull(MkvReader.unpack(zlib(ByteArray(10)), 0)); assertNull(MkvReader.unpack(zlib(ByteArray(1000)).copyOf(6), 0))
        assertArrayEquals(byteArrayOf(1, 2, 3), MkvReader.unpack(byteArrayOf(9, 1, 2, 3), 1))
    }
}

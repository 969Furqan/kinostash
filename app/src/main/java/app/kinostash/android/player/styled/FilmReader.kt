package app.kinostash.android.player.styled

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Inflater

/** Reads films like Media3 does by itself, but .mkv files with [MkvReader]. [fonts]: a new place for the fonts of one. */
@UnstableApi
internal class FilmReader(private val fonts: () -> FilmFonts) : ExtractorsFactory {
    private val usual = DefaultExtractorsFactory()

    override fun createExtractors(): Array<Extractor> = own(usual.createExtractors())
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> = own(usual.createExtractors(uri, responseHeaders))
    private fun own(all: Array<Extractor>): Array<Extractor> = Array(all.size) { i -> all[i].let { if (it is MatroskaExtractor) MkvReader(fonts()) else it } }

    // (Which subtitles are read while the film is, and how, is up to us.)
    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory = this
}

/**
 * .mkv and .webm files. On top of what Media3's reader does:
 *  - the fonts in it are kept for its subtitles, and go along with those as the [Format.customData] of their track;
 *  - ASS subtitles are handed on as they are;
 *  - subtitles packed with zlib are unpacked. Tools did that for years, to those of Blu-rays and DVDs still; Media3 refuses the whole
 *    film for it, or shows what's packed as if it were the words.
 */
@UnstableApi
internal class MkvReader(private val fonts: FilmFonts) : Extractor {
    private val reader = Reader()

    override fun sniff(input: ExtractorInput) = reader.sniff(input)
    override fun getSniffFailureDetails() = reader.sniffFailureDetails
    override fun read(input: ExtractorInput, seekPosition: PositionHolder) = reader.read(input, seekPosition)
    override fun seek(position: Long, timeUs: Long) = reader.seek(position, timeUs)
    override fun release() = reader.release()
    override fun getUnderlyingImplementation(): Extractor = reader

    override fun init(output: ExtractorOutput) = reader.init(object : ExtractorOutput by output {
        private val tracks = HashMap<Int, TrackOutput>()
        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) {
            val to = output.track(id, type)
            if (type == C.TRACK_TYPE_TEXT) object : ForwardingTrackOutput(to) {
                override fun format(format: Format) = super.format(if (format.sampleMimeType == MimeTypes.TEXT_SSA) format.buildUpon().setCustomData(fonts).build() else format)
            } else to
        }
    })

    private inner class Reader : MatroskaExtractor(OWN_SUBTITLES) {
        private var name = ""
        /** The font being written, and how much of it there is; the reading can break off in the middle and go on there. */
        private var file: File? = null
        private var got = -1
        private val piece = ByteArray(64 * 1024)

        /** The track that's being described is packed with this; -1: not packed. */
        private var packing = -1L
        /** The numbers of the tracks that are. */
        private val packed = HashSet<Int>()
        /** In the middle of a block that Media3's reader has begun with. */
        private var begun = false

        override fun seek(position: Long, timeUs: Long) {
            file?.delete()
            got = -1; file = null; begun = false
            super.seek(position, timeUs)
        }

        override fun getElementType(id: Int): Int = when (id) {
            ATTACHMENTS, ATTACHED_FILE -> EbmlProcessor.ELEMENT_TYPE_MASTER
            FILE_NAME -> EbmlProcessor.ELEMENT_TYPE_STRING
            FILE_DATA -> EbmlProcessor.ELEMENT_TYPE_BINARY
            else -> super.getElementType(id)
        }

        override fun isLevel1Element(id: Int) = id == ATTACHMENTS || super.isLevel1Element(id)

        override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
            when (id) {
                ATTACHMENTS -> return
                ATTACHED_FILE -> { name = ""; return }
                TRACK_ENTRY -> packing = -1
                COMPRESSION -> packing = ZLIB // (that's what it is when it doesn't say)
            }
            super.startMasterElement(id, contentPosition, contentSize)
        }

        override fun endMasterElement(id: Int) {
            when (id) {
                ATTACHMENTS, ATTACHED_FILE -> return
                // (Only subtitles are ever packed like that, or as good as.)
                TRACK_ENTRY -> if (packing >= 0 && packing != STRIPPED) getCurrentTrack(id).let { t ->
                    if (packing == ZLIB) packed += t.number else t.codecId = "?" // no way to read it: not among the choices
                }
            }
            super.endMasterElement(id)
        }

        override fun integerElement(id: Int, value: Long) {
            if (id == ALGORITHM) { packing = value; if (value != STRIPPED) return }
            super.integerElement(id, value)
        }

        override fun stringElement(id: Int, value: String) {
            if (id == FILE_NAME) name = value else super.stringElement(id, value)
        }

        override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
            when {
                id == FILE_DATA -> attached(contentSize, input)
                (id == BLOCK || id == SIMPLE_BLOCK) && packed.isNotEmpty() && !begun && contentSize in 5..MOST_PACKED -> block(id, contentSize, input)
                id == BLOCK || id == SIMPLE_BLOCK -> { begun = true; super.binaryElement(id, contentSize, input); begun = false }
                else -> super.binaryElement(id, contentSize, input)
            }
        }

        /** A file that comes with the film: a font is kept, a cover isn't. */
        private fun attached(size: Int, input: ExtractorInput) {
            if (got < 0) {
                val head = ByteArray(4)
                val font = size > 4 && input.peekFully(head, 0, 4, true) && FONTS.any { it.contentEquals(head) }
                input.resetPeekPosition()
                file = if (font) fonts.room(name, size) else null
                got = 0
            }
            var to = file
            var out = to?.let { f -> runCatching { FileOutputStream(f, true) }.getOrNull() }
            try {
                while (got < size) {
                    val n = input.read(piece, 0, minOf(piece.size, size - got))
                    if (n == C.RESULT_END_OF_INPUT) throw java.io.EOFException()
                    got += n
                    // (No room left on the device: then without it.)
                    if (out != null) runCatching { out!!.write(piece, 0, n) }.onFailure { runCatching { out?.close() }; out = null; to?.delete(); to = null; file = null }
                }
            } finally {
                runCatching { out?.close() }
            }
            got = -1; file = null
            to?.let { if (it.length() == size.toLong()) fonts.add(name, it, size) else it.delete() }
        }

        /** A block, maybe of a track that's packed: then Media3's reader gets it unpacked. */
        private fun block(id: Int, size: Int, input: ExtractorInput) {
            val head = ByteArray(8)
            input.peekFully(head, 0, minOf(8, size)); input.resetPeekPosition()
            val length = Integer.numberOfLeadingZeros(head[0].toInt() and 0xFF) - 24 + 1 // how many bytes the track's number takes
            var number = if (length in 1..4) head[0].toInt() and (0xFF shr length) else -1
            for (i in 1 until minOf(length, 4)) number = number shl 8 or (head[i].toInt() and 0xFF)
            if (number !in packed || length + 3 >= size) { begun = true; super.binaryElement(id, size, input); begun = false; return }
            val all = ByteArray(size)
            input.readFully(all, 0, size)
            val words = unpack(all, length + 3) ?: return
            val whole = all.copyOf(length + 3) + words
            super.binaryElement(id, whole.size, DefaultExtractorInput(Bytes(whole), 0, whole.size.toLong()))
        }
    }

    private class Bytes(private val all: ByteArray) : DataReader {
        private var at = 0
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at == all.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, all.size - at)
            all.copyInto(buffer, offset, at, at + n); at += n
            return n
        }
    }

    companion object {
        private const val ATTACHMENTS = 0x1941A469
        private const val ATTACHED_FILE = 0x61A7
        private const val FILE_NAME = 0x466E
        private const val FILE_DATA = 0x465C
        private const val TRACK_ENTRY = 0xAE
        private const val COMPRESSION = 0x5034
        private const val ALGORITHM = 0x4254
        private const val BLOCK = 0xA1
        private const val SIMPLE_BLOCK = 0xA3
        private const val SUBTITLES = 0x11
        private const val ZLIB = 0L
        private const val STRIPPED = 3L
        private const val MOST_PACKED = 8 * 1024 * 1024
        private const val MOST_UNPACKED = 32 * 1024 * 1024

        /** How a font file begins: TrueType (Windows', Apple's), OpenType, a collection of them. */
        private val FONTS = listOf(byteArrayOf(0, 1, 0, 0), "true".toByteArray(), "OTTO".toByteArray(), "ttcf".toByteArray())

        /** All of Media3's, but ASS stays as it is until it's shown. */
        private val OWN_SUBTITLES = object : SubtitleParser.Factory {
            private val usual = DefaultSubtitleParserFactory()
            override fun supportsFormat(format: Format) = format.sampleMimeType != MimeTypes.TEXT_SSA && usual.supportsFormat(format)
            override fun getCueReplacementBehavior(format: Format) = usual.getCueReplacementBehavior(format)
            override fun create(format: Format) = usual.create(format)
        }

        /** What's in [bytes] from [from] on, unpacked; as it is when it isn't packed after all, null when it's damaged. */
        internal fun unpack(bytes: ByteArray, from: Int): ByteArray? {
            val head = if (bytes.size - from < 2) 1 else (bytes[from].toInt() and 0xFF shl 8) or (bytes[from + 1].toInt() and 0xFF)
            if (bytes[from].toInt() and 0x0F != 8 || head % 31 != 0) return bytes.copyOfRange(from, bytes.size)
            val inflater = Inflater()
            try {
                inflater.setInput(bytes, from, bytes.size - from)
                val out = ByteArrayOutputStream((bytes.size - from) * 3)
                val some = ByteArray(8 * 1024)
                while (!inflater.finished()) {
                    val n = inflater.inflate(some)
                    if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                    out.write(some, 0, n)
                    if (out.size() > MOST_UNPACKED) return null
                }
                return out.toByteArray()
            } catch (_: java.util.zip.DataFormatException) {
                return null
            } finally {
                inflater.end()
            }
        }
    }
}

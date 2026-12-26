package app.kinostash.android.player.styled

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractorInput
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

/** Reads films like Media3 does by itself, but .mkv files with [MkvReader]. [fonts]: a new place for the fonts of one; [damaged]: a place in one that can't be read; [breaksOff]: behind this moment of it (µs) nothing can (null: that isn't so, or not known). */
@UnstableApi
internal class FilmReader(private val fonts: () -> FilmFonts, private val damaged: () -> Unit = {}, private val breaksOff: (Long?) -> Unit = {}) : ExtractorsFactory {
    private val usual = DefaultExtractorsFactory()

    override fun createExtractors(): Array<Extractor> = own(usual.createExtractors())
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> = own(usual.createExtractors(uri, responseHeaders))
    private fun own(all: Array<Extractor>): Array<Extractor> = Array(all.size) { i -> all[i].let { if (it is MatroskaExtractor) MkvReader(fonts(), damaged, breaksOff) else it } }

    // (Which subtitles are read while the film is, and how, is up to us.)
    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory = this
}

/**
 * .mkv and .webm files. On top of what Media3's reader does:
 *  - the fonts in it are kept for its subtitles, and go along with those as the [Format.customData] of their track;
 *  - ASS subtitles are handed on as they are;
 *  - subtitles packed with zlib are unpacked. Tools did that for years, to those of Blu-rays and DVDs still; Media3 refuses the whole
 *    film for it, or shows what's packed as if it were the words;
 *  - a damaged place isn't the end of the film. It goes on with the next cluster (they're a few seconds long at most). Media3's reader
 *    stops with an error there, or takes whatever it finds for the size of something, and reads on for gigabytes.
 */
@UnstableApi
internal class MkvReader(private val fonts: FilmFonts, private val damaged: () -> Unit = {}, private val breaksOff: (Long?) -> Unit = {}) : Extractor {
    private val reader = Reader()
    /** In the middle of a damaged place: looking for where it goes on. */
    private var lost = false
    /** The last moment of the film that there was sound or a picture for. */
    private var last = 0L

    override fun sniff(input: ExtractorInput) = reader.sniff(input)
    override fun getSniffFailureDetails() = reader.sniffFailureDetails
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!lost) try { return reader.read(Watched(input), seekPosition).also { if (it == Extractor.RESULT_SEEK) reader.elsewhere() } } catch (e: Exception) {
            // (What comes before the first picture has to be right. And trouble with the network is something else.)
            if (!reader.inFilm || e !is RuntimeException && e !is ParserException) throw e
            lost = true; damaged()
        }
        return find(input)
    }
    override fun seek(position: Long, timeUs: Long) { lost = false; last = timeUs; breaksOff(null); reader.seek(position, timeUs) }

    /** Goes on at the next cluster, if there's one in what comes next; else that isn't of any use. */
    private fun find(input: ExtractorInput): Int {
        input.resetPeekPosition()
        var n = 0
        while (n < next.size) { val k = input.peek(next, n, next.size - n); if (k == C.RESULT_END_OF_INPUT) break; n += k }
        var at = 0
        while (at <= n - HEAD && !isCluster(at)) at++
        input.resetPeekPosition()
        if (at > n - HEAD) {
            input.skipFully(if (n < next.size) n else n - HEAD)
            if (n == next.size) return Extractor.RESULT_CONTINUE
            // (Nothing is wrong for Media3 when a film just ends: the player's clock would run on without a picture, up to where it should have ended.)
            breaksOff(last)
            return Extractor.RESULT_END_OF_INPUT
        }
        input.skipFully(at)
        lost = false
        reader.seek(input.position, C.TIME_UNSET)
        return Extractor.RESULT_CONTINUE
    }
    private val next by lazy { ByteArray(64 * 1024) }

    /** The beginning of a cluster, and not only the same four bytes somewhere in a picture: its size, and what they begin with. */
    private fun isCluster(at: Int): Boolean {
        if (next[at] != 0x1F.toByte() || next[at + 1] != 0x43.toByte() || next[at + 2] != 0xB6.toByte() || next[at + 3] != 0x75.toByte() || next[at + 4] == 0.toByte()) return false
        val size = Integer.numberOfLeadingZeros(next[at + 4].toInt() and 0xFF) - 24 + 1
        return (next[at + 4 + size].toInt() and 0xFF) in CLUSTER_BEGINS
    }

    /** Something's there that can't be. */
    private class Derailed : RuntimeException()

    /** Nothing that's skipped goes on beyond the cluster it's in, and what nobody knows is followed by something that's known. */
    private inner class Watched(input: ExtractorInput) : ForwardingExtractorInput(input) {
        override fun skipFully(length: Int) {
            reader.fits(position, length.toLong(), getLength())
            if (reader.odd) {
                reader.odd = false
                if (length > MOST_ODD) throw Derailed()
                val id = ByteArray(4)
                resetPeekPosition()
                val more = advancePeekPosition(length, true) && peekFully(id, 0, 4, true)
                resetPeekPosition()
                if (more && !reader.isKnown(id)) throw Derailed()
            }
            super.skipFully(length)
        }
    }

    /** A block ends where it says; the sizes in it can be wrong, too. */
    private class Block(input: ExtractorInput, private val end: Long) : ForwardingExtractorInput(input) {
        private fun check(length: Int) { if (length < 0 || position + length > end) throw Derailed() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, minOf(length.toLong(), (end - position).also { if (it <= 0) throw Derailed() }).toInt())
        override fun readFully(target: ByteArray, offset: Int, length: Int) { check(length); super.readFully(target, offset, length) }
        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean { check(length); return super.readFully(target, offset, length, allowEndOfInput) }
        override fun skipFully(length: Int) { check(length); super.skipFully(length) }
        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean { check(length); return super.skipFully(length, allowEndOfInput) }
    }
    override fun release() = reader.release()
    override fun getUnderlyingImplementation(): Extractor = reader

    override fun init(output: ExtractorOutput) {
        breaksOff(null)
        reader.init(object : ExtractorOutput by output {
            private val tracks = HashMap<Int, TrackOutput>()
            override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) {
                val to = output.track(id, type)
                if (type == C.TRACK_TYPE_TEXT) object : ForwardingTrackOutput(to) {
                    override fun format(format: Format) = super.format(if (format.sampleMimeType == MimeTypes.TEXT_SSA) format.buildUpon().setCustomData(fonts).build() else format)
                } else if (type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_AUDIO) object : ForwardingTrackOutput(to) {
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        if (timeUs > last) last = timeUs
                        super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    }
                } else to
            }
        })
    }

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
        /** In the middle of a block that Media3's reader has begun with, and where that ends. */
        private var begun = false
        private var blockEnd = 0L

        /** The film itself has begun: from here on, only certain things can come where they do. */
        var inFilm = false
            private set
        /** What it's in the middle of, and where the cluster ends that it's in. */
        private val within = ArrayList<Int>()
        private var clusterEnd = Long.MAX_VALUE
        /** Something nobody knows is about to be skipped. */
        var odd = false
        /** The cluster doesn't say how long it is, as when a film is sent on while it's being made; or it isn't known that it's in one. */
        private var open = false
        /** When the cluster begins, as it's written there. */
        private var clusterTime = 0L

        /** Media3's reader goes to where the index is, and comes back into the middle of the first cluster. */
        fun elsewhere() { open = true; clusterEnd = Long.MAX_VALUE }

        override fun seek(position: Long, timeUs: Long) {
            file?.delete()
            got = -1; file = null; begun = false
            within.clear(); clusterEnd = Long.MAX_VALUE; odd = false; open = false
            super.seek(position, timeUs)
        }

        override fun getElementType(id: Int): Int = when (id) {
            ATTACHMENTS, ATTACHED_FILE -> EbmlProcessor.ELEMENT_TYPE_MASTER
            FILE_NAME -> EbmlProcessor.ELEMENT_TYPE_STRING
            FILE_DATA -> EbmlProcessor.ELEMENT_TYPE_BINARY
            else -> super.getElementType(id)
        }.also { type ->
            if (!inFilm || mayCome(id)) odd = false
            else if (type == EbmlProcessor.ELEMENT_TYPE_UNKNOWN) odd = true else throw Derailed()
        }

        private fun mayCome(id: Int) = when (within.lastOrNull()) {
            null, SEGMENT -> id in AT_THE_TOP || open && (id in IN_A_CLUSTER || id in IN_A_GROUP)
            CLUSTER -> id in IN_A_CLUSTER || id in AT_THE_TOP
            in GROUPS -> id in IN_A_GROUP
            else -> true
        }

        /** An element that begins with these bytes could come after one in the film. */
        fun isKnown(bytes: ByteArray): Boolean {
            val size = Integer.numberOfLeadingZeros(bytes[0].toInt() and 0xFF) - 24 + 1
            if (size > 4) return false
            var id = 0
            for (i in 0 until size) id = id shl 8 or (bytes[i].toInt() and 0xFF)
            return id in AT_THE_TOP || id in IN_A_CLUSTER || id in IN_A_GROUP
        }

        /** Something [size] long at [at] has to be all in the cluster, and in the file ([length], if that's known). */
        fun fits(at: Long, size: Long, length: Long) {
            if (inFilm && (size < 0 || at + size > clusterEnd || length > 0 && at + size > length)) throw Derailed()
        }

        override fun isLevel1Element(id: Int) = id == ATTACHMENTS || super.isLevel1Element(id)

        override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
            within += id
            if (id == CLUSTER) {
                inFilm = true
                open = contentSize in OPEN
                clusterEnd = if (open) Long.MAX_VALUE else contentPosition + contentSize
            } else if (id in GROUPS) fits(contentPosition, contentSize, -1)
            when (id) {
                ATTACHMENTS -> return
                ATTACHED_FILE -> { name = ""; return }
                TRACK_ENTRY -> packing = -1
                COMPRESSION -> packing = ZLIB // (that's what it is when it doesn't say)
            }
            super.startMasterElement(id, contentPosition, contentSize)
        }

        override fun endMasterElement(id: Int) {
            within.removeLastOrNull()
            if (id == CLUSTER) clusterEnd = Long.MAX_VALUE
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
            if (id == CLUSTER_TIME) clusterTime = value
            super.integerElement(id, value)
        }

        override fun stringElement(id: Int, value: String) {
            if (id == FILE_NAME) name = value else super.stringElement(id, value)
        }

        override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
            when {
                id == FILE_DATA -> attached(contentSize, input)
                id == BLOCK || id == SIMPLE_BLOCK -> {
                    if (!begun) { fits(input.position, contentSize.toLong(), input.length); blockEnd = input.position + contentSize }
                    val all = Block(input, blockEnd)
                    try {
                        if (packed.isNotEmpty() && !begun && contentSize in 5..MOST_PACKED) block(id, contentSize, all)
                        else { begun = true; super.binaryElement(id, contentSize, all) }
                    } catch (e: Exception) {
                        if (!inFilm || e !is RuntimeException && e !is ParserException) throw e
                        leaveOut(input)
                    }
                    begun = false
                }
                else -> super.binaryElement(id, contentSize, input)
            }
        }

        /** What's in the block is damaged, the rest may well be all right: it goes on after it. */
        private fun leaveOut(input: ExtractorInput) {
            begun = true
            // (Media3's reader is in the middle of it, and only begins afresh when it's told that it's somewhere else.)
            super.seek(input.position, C.TIME_UNSET)
            super.integerElement(CLUSTER_TIME, clusterTime)
            within.clear(); open = true
            input.skipFully((blockEnd - input.position).toInt())
            damaged()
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
            try { super.binaryElement(id, whole.size, DefaultExtractorInput(Bytes(whole), 0, whole.size.toLong())) } catch (_: java.io.EOFException) { throw Derailed() }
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
        private const val SEGMENT = 0x18538067
        private const val CLUSTER = 0x1F43B675
        private const val CLUSTER_TIME = 0xE7
        /** What can come in a film besides: where a cluster can, … (its header, what's where, chapters, tags; nothing, a checksum) */
        private val AT_THE_TOP = hashSetOf(0x1A45DFA3, SEGMENT, 0x114D9B74, 0x1549A966, 0x1654AE6B, 0x1043A770, CLUSTER, 0x1C53BB6B, ATTACHMENTS, 0x1254C367, 0x1B538667, 0xEC, 0xBF)
        /** … in one, … (its time and place, blocks) */
        private val IN_A_CLUSTER = hashSetOf(0xE7, 0x5854, 0x58D7, 0xA7, 0xAB, SIMPLE_BLOCK, 0xA0, 0xAF, 0xEC, 0xBF)
        /** … and with a block. (How long it is, what it refers to, what comes on top of it.) */
        private val IN_A_GROUP = hashSetOf(BLOCK, 0xA2, 0x75A1, 0xA6, 0xA5, 0xEE, 0x9B, 0xFA, 0xFB, 0xFD, 0xA4, 0x75A2, 0x8E, 0xE8, 0xCC, 0xCD, 0xCB, 0xCE, 0xCF, 0xC8, 0xC9, 0xCA, 0xEC, 0xBF)
        private val GROUPS = hashSetOf(0xA0, 0x75A1, 0xA6)
        /** A cluster begins with its time, or with a checksum, nothing, where it is, how long the one before was. */
        private val CLUSTER_BEGINS = hashSetOf(0xE7, 0xBF, 0xEC, 0xA7, 0xAB)
        /** Its name, its size, and the first thing in it. */
        private const val HEAD = 4 + 8 + 1
        /** Nothing but ones: "as long as it takes". */
        private val OPEN = (1..8).map { (1L shl 7 * it) - 1 }.toHashSet()
        /** Whatever's bigger, and nobody knows what it is, is damage. */
        private const val MOST_ODD = 1024 * 1024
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

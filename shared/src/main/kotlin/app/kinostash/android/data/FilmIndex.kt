package app.kinostash.android.data

/**
 * Where in a video file the moments of the film are, from the index the file itself has: the cues of an
 * MKV or WebM, the sample tables of an MP4. Read with a few small requests, not the whole file.
 */
class FilmIndex private constructor(
    val size: Long,
    /** Moments with a key picture (from which a player can start), in ms, and where in the file each begins. */
    private val times: LongArray,
    private val offsets: LongArray,
    /** Other parts a player may read before it starts: fonts for the subtitles, chapters, tags. */
    val extras: List<LongRange> = emptyList(),
) {
    /** Where to start reading to play from [ms]: the key picture at or before it. */
    fun offsetAt(ms: Long): Long = floor(times, ms).let { i -> if (i < 0) 0 else offsets[i] }

    /** The first moment that can be played with what begins at [offset] (several key pictures can, in one part of the file). */
    fun firstAt(offset: Long): Long { var i = floor(offsets, offset); if (i < 0) return 0; while (i > 0 && offsets[i - 1] == offsets[i]) i--; return times[i] }

    /** How far the film goes with everything up to [offset] in: the last key picture that begins before it. */
    fun timeAt(offset: Long): Long = floor(offsets, offset).let { i -> if (offset >= size) Long.MAX_VALUE else if (i < 0) 0 else times[i] }

    private fun floor(a: LongArray, v: Long): Int {
        var lo = 0; var hi = a.size - 1; var at = -1
        while (lo <= hi) { val mid = (lo + hi) ushr 1; if (a[mid] <= v) { at = mid; lo = mid + 1 } else hi = mid - 1 }
        return at
    }

    /** Reads up to [count] bytes from [from] (fewer only at the end of the file). */
    fun interface Reader { suspend fun read(from: Long, count: Int): ByteArray }

    companion object {
        const val HEAD = 256 * 1024
        private const val MAX_INDEX = 48L * 1024 * 1024
        private const val MAX_SAMPLES = 20_000_000L

        /** The index of the file [r] reads, [size] bytes long; null when it has none we can read. */
        suspend fun of(size: Long, r: Reader): FilmIndex? {
            val head = r.read(0, minOf(size, HEAD.toLong()).toInt())
            return try {
                when {
                    head.size < 16 -> null
                    Bytes(head).u32(0) == EBML -> Matroska(size, r, head).read()
                    Bytes(head).text(4) in MP4_STARTS -> Mp4(size, r, head).read()
                    else -> null
                }
            } catch (e: IndexOutOfBoundsException) {
                null // damaged: it says there's more than there is
            }
        }

        /** Without an index: as if every second took the same room, once every ten seconds. */
        fun even(size: Long, durationMs: Long): FilmIndex {
            val n = (durationMs / 10_000).toInt().coerceIn(1, 100_000)
            return FilmIndex(size, LongArray(n) { durationMs * it / n }, LongArray(n) { size / n * it })
        }

        private fun sorted(size: Long, points: List<Pair<Long, Long>>, extras: List<LongRange> = emptyList()): FilmIndex? {
            // (Several tracks can have a cue for the same moment: the one furthest in front counts.)
            val byTime = points.filter { it.second in 0 until size }.groupBy({ it.first }, { it.second }).toSortedMap()
            if (byTime.isEmpty()) return null
            val times = LongArray(byTime.size); val offsets = LongArray(byTime.size)
            var i = 0; var last = 0L
            for ((t, o) in byTime) { last = maxOf(last, o.min()); times[i] = t; offsets[i] = last; i++ }
            return FilmIndex(size, times, offsets, extras)
        }

        private const val EBML = 0x1A45DFA3L
        private val MP4_STARTS = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "styp")
    }

    /** Numbers and names in a piece of a file. */
    private class Bytes(val b: ByteArray) {
        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun uint(i: Int, n: Int): Long { var v = 0L; for (k in 0 until n) v = (v shl 8) or u8(i + k).toLong(); return v }
        fun u32(i: Int) = uint(i, 4)
        fun u64(i: Int) = uint(i, 8)
        fun text(i: Int) = if (i + 4 <= b.size) String(b, i, 4, Charsets.ISO_8859_1) else ""
    }

    /** MKV and WebM: "SeekHead" near the start says where "Cues" is, which lists key pictures and their places. */
    private class Matroska(val size: Long, val r: Reader, val head: ByteArray) {
        /** One element: its [id], where its content starts, and how long that is (null: until the file's end). */
        private class El(val id: Long, val start: Int, val length: Long?)

        private var segment = 0L
        private var scaleNs = 1_000_000L
        private val places = HashMap<Long, Long>()

        /** The element at [at] in [b], or null when it isn't all there. */
        private fun el(b: Bytes, at: Int): El? {
            if (at >= b.b.size) return null
            val idLength = Integer.numberOfLeadingZeros(b.u8(at)) - 23
            if (idLength !in 1..4 || at + idLength >= b.b.size) return null
            val s = at + idLength
            val length = Integer.numberOfLeadingZeros(b.u8(s)) - 23
            if (length !in 1..8 || s + length > b.b.size) return null
            val v = b.uint(s, length) and ((1L shl (7 * length)) - 1)
            return El(b.uint(at, idLength), s + length, v.takeIf { it != (1L shl (7 * length)) - 1 })
        }

        private inline fun each(b: Bytes, from: Int, to: Int, block: (El) -> Unit) {
            var at = from
            while (at < to) {
                val e = el(b, at) ?: return
                block(e)
                val next = e.start + (e.length ?: return)
                if (next > to) return
                at = next.toInt()
            }
        }

        private fun number(b: Bytes, e: El): Long = e.length?.takeIf { it in 1..8 && e.start + it <= b.b.size }?.let { b.uint(e.start, it.toInt()) } ?: 0

        private fun end(b: Bytes, e: El) = minOf(b.b.size.toLong(), e.start + (e.length ?: Long.MAX_VALUE / 2)).toInt()

        private fun seekHead(b: Bytes, e: El) = each(b, e.start, end(b, e)) { seek ->
            if (seek.id == SEEK) {
                var id = 0L; var place = -1L
                each(b, seek.start, end(b, seek)) { if (it.id == SEEK_ID) id = number(b, it) else if (it.id == SEEK_POSITION) place = number(b, it) }
                if (id != 0L && place >= 0) places.putIfAbsent(id, segment + place)
            }
        }

        private fun info(b: Bytes, e: El) = each(b, e.start, end(b, e)) { if (it.id == SCALE) number(b, it).takeIf { n -> n > 0 }?.let { n -> scaleNs = n } }

        /** The element at [place] in the file with its content, if it's what [id] says and no longer than [most]. */
        private suspend fun fetch(id: Long, place: Long, most: Long = MAX_INDEX): Pair<Bytes, El>? {
            if (place !in 0 until size - 2) return null
            val start = Bytes(r.read(place, minOf(64L, size - place).toInt()))
            val e = el(start, 0)?.takeIf { it.id == id } ?: return null
            val length = e.length?.takeIf { it <= most && place + e.start + it <= size } ?: return null
            val all = Bytes(r.read(place, (e.start + length).toInt()))
            return if (all.b.size.toLong() == e.start + length) all to e else null
        }

        suspend fun read(): FilmIndex? {
            val b = Bytes(head)
            val ebml = el(b, 0)?.takeIf { it.length != null } ?: return null
            val seg = el(b, (ebml.start + ebml.length!!).toInt())?.takeIf { it.id == SEGMENT } ?: return null
            segment = seg.start.toLong()
            each(b, seg.start, b.b.size) { e ->
                when (e.id) {
                    SEEK_HEAD -> seekHead(b, e)
                    INFO -> info(b, e)
                    CUES, ATTACHMENTS, CHAPTERS, TAGS -> places[e.id] = headStart(b, e)
                    CLUSTER -> return@each
                }
            }
            // Some files have a second list of places, further on.
            places[SEEK_HEAD]?.let { fetch(SEEK_HEAD, it, 1L shl 20) }?.let { (all, e) -> seekHead(all, e) }
            if (scaleNs == 1_000_000L) places[INFO]?.let { fetch(INFO, it, 1L shl 20) }?.let { (all, e) -> info(all, e) }
            val (all, cues) = places[CUES]?.let { fetch(CUES, it) } ?: return null
            val points = ArrayList<Pair<Long, Long>>()
            each(all, cues.start, end(all, cues)) { point ->
                if (point.id == CUE_POINT) {
                    var time = -1L
                    each(all, point.start, end(all, point)) { p ->
                        if (p.id == CUE_TIME) time = number(all, p)
                        else if (p.id == CUE_TRACK && time >= 0) each(all, p.start, end(all, p)) { if (it.id == CUE_CLUSTER) points += (time * scaleNs / 1_000_000) to (segment + number(all, it)) }
                    }
                }
            }
            val extras = listOf(ATTACHMENTS, CHAPTERS, TAGS).mapNotNull { id ->
                val place = places[id]?.takeIf { it in 0 until size - 2 } ?: return@mapNotNull null
                val e = el(Bytes(r.read(place, minOf(64L, size - place).toInt())), 0)?.takeIf { it.id == id } ?: return@mapNotNull null
                e.length?.let { place..minOf(size, place + e.start + it) - 1 }
            }
            return sorted(size, points, extras)
        }

        /** Where element [e] of the file's head begins (its id and length come before its content). */
        private fun headStart(b: Bytes, e: El): Long {
            var at = e.start - 1
            while (at >= 0) { if (el(b, at)?.let { it.id == e.id && it.start == e.start } == true) return at.toLong(); at-- }
            return e.start.toLong()
        }

        private companion object {
            const val SEGMENT = 0x18538067L; const val CLUSTER = 0x1F43B675L
            const val SEEK_HEAD = 0x114D9B74L; const val SEEK = 0x4DBBL; const val SEEK_ID = 0x53ABL; const val SEEK_POSITION = 0x53ACL
            const val INFO = 0x1549A966L; const val SCALE = 0x2AD7B1L
            const val CUES = 0x1C53BB6BL; const val CUE_POINT = 0xBBL; const val CUE_TIME = 0xB3L; const val CUE_TRACK = 0xB7L; const val CUE_CLUSTER = 0xF1L
            const val ATTACHMENTS = 0x1941A469L; const val CHAPTERS = 0x1043A770L; const val TAGS = 0x1254C367L
        }
    }

    /** MP4: "moov", at the start or the end, has tables that say when each picture is shown and where it is. */
    private class Mp4(val size: Long, val r: Reader, val head: ByteArray) {
        private class Box(val type: String, val start: Int, val end: Int)

        private fun boxes(b: Bytes, from: Int, to: Int): List<Box> {
            val found = ArrayList<Box>()
            var at = from
            while (at + 8 <= to) {
                var length = b.u32(at); var header = 8
                if (length == 1L && at + 16 <= to) { length = b.u64(at + 8); header = 16 } else if (length == 0L) length = (to - at).toLong()
                if (length < header || at + length > to) break
                found += Box(b.text(at + 4), at + header, (at + length).toInt())
                at += length.toInt()
            }
            return found
        }

        private fun Bytes.box(p: Box, type: String) = boxes(this, p.start, p.end).firstOrNull { it.type == type }

        suspend fun read(): FilmIndex? {
            // The file's own parts, one after the other: only their lengths are needed to get to the next.
            var at = 0L; var hops = 0
            while (at + 16 <= size && hops++ < 64) {
                val b = Bytes(if (at + 16 <= head.size) head.copyOfRange(at.toInt(), at.toInt() + 16) else r.read(at, 16))
                if (b.b.size < 16) return null
                var length = b.u32(0)
                if (length == 1L) length = b.u64(8) else if (length == 0L) length = size - at
                if (length < 8) return null
                if (b.text(4) == "moov") {
                    if (length > MAX_INDEX || at + length > size) return null
                    val all = Bytes(r.read(at, length.toInt()))
                    return if (all.b.size.toLong() == length) moov(all) else null
                }
                at += length
            }
            return null
        }

        private fun moov(b: Bytes): FilmIndex? {
            val moov = Box("moov", if (b.u32(0) == 1L) 16 else 8, b.b.size)
            for (trak in boxes(b, moov.start, moov.end)) {
                if (trak.type != "trak") continue
                val mdia = b.box(trak, "mdia") ?: continue
                if (b.box(mdia, "hdlr")?.let { b.text(it.start + 8) } != "vide") continue
                val mdhd = b.box(mdia, "mdhd") ?: continue
                val scale = b.u32(mdhd.start + if (b.u8(mdhd.start) == 1) 20 else 12).takeIf { it > 0 } ?: continue
                val stbl = b.box(mdia, "minf")?.let { b.box(it, "stbl") } ?: continue
                return keys(b, stbl, scale)
            }
            return null
        }

        /** Each key picture's moment, and the start of the stretch of the file it's in. */
        private fun keys(b: Bytes, stbl: Box, scale: Long): FilmIndex? {
            val stts = b.box(stbl, "stts") ?: return null
            val stsc = b.box(stbl, "stsc") ?: return null
            val places = b.box(stbl, "stco") ?: b.box(stbl, "co64") ?: return null
            val wide = places.type == "co64"
            val chunks = b.u32(places.start + 4).toInt()
            if (chunks <= 0 || places.start + 8 + chunks.toLong() * (if (wide) 8 else 4) > places.end) return null
            fun place(chunk: Int) = if (wide) b.u64(places.start + 8 + chunk * 8) else b.u32(places.start + 8 + chunk * 4)
            val sync = b.box(stbl, "stss")
            val syncs = sync?.let { b.u32(it.start + 4).toInt() } ?: 0
            var nextSync = 0
            fun syncAt(i: Int) = if (i < syncs) b.u32(sync!!.start + 8 + i * 4) - 1 else Long.MAX_VALUE

            val runs = b.u32(stsc.start + 4).toInt(); var run = 0
            val steps = b.u32(stts.start + 4).toInt(); var step = 0
            var left = if (steps > 0) b.u32(stts.start + 8) else 0
            var time = 0L; var sample = 0L
            val points = ArrayList<Pair<Long, Long>>()
            for (chunk in 0 until chunks) {
                while (run + 1 < runs && b.u32(stsc.start + 8 + (run + 1) * 12) - 1 <= chunk) run++
                val inChunk = b.u32(stsc.start + 8 + run * 12 + 4)
                if (sync == null) points += (time * 1000 / scale) to place(chunk)
                for (k in 0 until inChunk) {
                    if (sync != null && sample == syncAt(nextSync)) { points += (time * 1000 / scale) to place(chunk); nextSync++ }
                    while (left == 0L && step + 1 < steps) { step++; left = b.u32(stts.start + 8 + step * 8) }
                    if (left == 0L) break
                    time += b.u32(stts.start + 8 + step * 8 + 4); left--
                    if (++sample > MAX_SAMPLES) return null
                }
            }
            return sorted(size, points)
        }
    }
}

package app.kinostash.android.data

import app.kinostash.android.player.own.Native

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
    /** Its pictures, when they can be taken out one by one. */
    val video: Video? = null,
) {
    /**
     * The key pictures: each can be shown without any other. [kind]: how they're packed (see [app.kinostash.android.player.own.Native]);
     * [extra]: what a decoder has to know about all of them; [times]: when each comes, in ms. [wide] and [high]: how big they are (0: unknown).
     */
    class Video internal constructor(val kind: Int, val extra: ByteArray?, val times: LongArray, val wide: Int, val high: Int, private val take: suspend (Int, Reader) -> ByteArray?) {
        /** The one to show for [ms]: at that moment, or the last before it. */
        fun at(ms: Long): Int = floor(times, ms).coerceAtLeast(0)
        suspend fun picture(i: Int, r: Reader): ByteArray? = try { take(i, r) } catch (e: IndexOutOfBoundsException) { null }
    }

    /** Where to start reading to play from [ms]: the key picture at or before it. */
    fun offsetAt(ms: Long): Long = floor(times, ms).let { i -> if (i < 0) 0 else offsets[i] }

    /** The first moment that can be played with what begins at [offset] (several key pictures can, in one part of the file). */
    fun firstAt(offset: Long): Long { var i = floor(offsets, offset); if (i < 0) return 0; while (i > 0 && offsets[i - 1] == offsets[i]) i--; return times[i] }

    /** How far the film goes with everything up to [offset] in: the last key picture that begins before it. */
    fun timeAt(offset: Long): Long = floor(offsets, offset).let { i -> if (offset >= size) Long.MAX_VALUE else if (i < 0) 0 else times[i] }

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

        private fun floor(a: LongArray, v: Long): Int {
            var lo = 0; var hi = a.size - 1; var at = -1
            while (lo <= hi) { val mid = (lo + hi) ushr 1; if (a[mid] <= v) { at = mid; lo = mid + 1 } else hi = mid - 1 }
            return at
        }

        private fun sorted(size: Long, points: List<Pair<Long, Long>>, extras: List<LongRange> = emptyList(), video: Video? = null): FilmIndex? {
            // (Several tracks can have a cue for the same moment: the one furthest in front counts.)
            val byTime = points.filter { it.second in 0 until size }.groupBy({ it.first }, { it.second }).toSortedMap()
            if (byTime.isEmpty()) return null
            val times = LongArray(byTime.size); val offsets = LongArray(byTime.size)
            var i = 0; var last = 0L
            for ((t, o) in byTime) { last = maxOf(last, o.min()); times[i] = t; offsets[i] = last; i++ }
            return FilmIndex(size, times, offsets, extras, video)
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
        private var pictures: Track? = null

        /** The track with the pictures. [begins]: what each of them begins with, left out of all (some files save room that way). */
        private class Track(val number: Long, val kind: Int, val extra: ByteArray?, val begins: ByteArray, val wide: Int = 0, val high: Int = 0)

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

        private fun content(b: Bytes, e: El): ByteArray? = e.length?.takeIf { e.start + it <= b.b.size }?.let { b.b.copyOfRange(e.start, e.start + it.toInt()) }

        private fun tracks(b: Bytes, e: El) = each(b, e.start, end(b, e)) { t ->
            if (t.id == TRACK && pictures == null) {
                var number = 0L; var type = 0L; var codec = ""; var extra: ByteArray? = null; var begins: ByteArray? = ByteArray(0); var wide = 0L; var high = 0L
                each(b, t.start, end(b, t)) { p ->
                    when (p.id) {
                        TRACK_NUMBER -> number = number(b, p)
                        TRACK_TYPE -> type = number(b, p)
                        CODEC -> codec = content(b, p)?.toString(Charsets.ISO_8859_1).orEmpty().trimEnd('\u0000')
                        PRIVATE -> extra = content(b, p)
                        VIDEO -> each(b, p.start, end(b, p)) { if (it.id == WIDE) wide = number(b, it) else if (it.id == HIGH) high = number(b, it) }
                        ENCODINGS -> each(b, p.start, end(b, p)) { one ->
                            var how = 0L; var with: ByteArray? = null; var secret = false
                            each(b, one.start, end(b, one)) { x ->
                                if (x.id == ENCODING_TYPE) secret = number(b, x) != 0L
                                else if (x.id == COMPRESSION) each(b, x.start, end(b, x)) { if (it.id == ALGORITHM) how = number(b, it) else if (it.id == SETTINGS) with = content(b, it) }
                            }
                            begins = with?.takeIf { how == LEFT_OUT && !secret }
                        }
                    }
                }
                val kind = when (codec) { "V_MPEG4/ISO/AVC" -> Native.H264; "V_MPEGH/ISO/HEVC" -> Native.HEVC; "V_MPEG4/ISO/ASP", "V_MPEG4/ISO/SP", "V_MPEG4/ISO/AP" -> Native.MPEG4; "V_MPEG2", "V_MPEG1" -> Native.MPEG2; else -> 0 }
                if (type == 1L) pictures = Track(number, kind, extra, begins ?: ByteArray(0), wide.toInt(), high.toInt()).takeIf { kind != 0 && begins != null } ?: Track(-1, 0, null, ByteArray(0))
            }
        }

        /** The key picture that comes at [ticks] (as the file counts), from the part of the file that begins at [place]. */
        private suspend fun picture(r: Reader, t: Track, place: Long, ticks: Long): ByteArray? {
            var b = Bytes(r.read(place, minOf(FIRST, size - place).toInt()))
            /** Everything up to [upTo] is in; what isn't yet is read. */
            suspend fun has(upTo: Long): Boolean {
                if (upTo <= b.b.size) return true
                if (upTo > MOST || place + upTo > size) return false
                b = Bytes(b.b + r.read(place + b.b.size, maxOf(upTo - b.b.size, minOf(NEXT, size - place - b.b.size)).toInt()))
                return upTo <= b.b.size
            }
            val cluster = el(b, 0)?.takeIf { it.id == CLUSTER } ?: return null
            var at = cluster.start.toLong(); val end = minOf(size - place, cluster.length?.let { at + it } ?: Long.MAX_VALUE)
            var base = 0L
            /** What's in the block at [start] up to [end], when it's one of the pictures, and not one from before. */
            fun block(start: Int, end: Int): ByteArray? {
                val n = Integer.numberOfLeadingZeros(b.u8(start)) - 23
                if (n !in 1..4 || b.uint(start, n) and ((1L shl (7 * n)) - 1) != t.number) return null
                val time = base + b.uint(start + n, 2).toShort()
                return if (time < ticks || b.u8(start + n + 2) and 0x06 != 0) null else t.begins + b.b.copyOfRange(start + n + 3, end)
            }
            while (at + 2 < end) {
                has(minOf(at + 32, end))
                val e = el(b, at.toInt()) ?: return null
                val next = e.start + (e.length ?: return null)
                when (e.id) {
                    CLUSTER_TIME -> base = number(b, e)
                    SIMPLE_BLOCK -> {
                        val n = Integer.numberOfLeadingZeros(b.u8(e.start)) - 23
                        // (Whether it is one is said before it: no need to read the others.)
                        if (n in 1..4 && b.u8(e.start + n + 2) and 0x80 != 0 && b.uint(e.start, n) and ((1L shl (7 * n)) - 1) == t.number) { if (!has(next)) return null; block(e.start, next.toInt())?.let { return it } }
                    }
                    GROUP -> {
                        val first = el(b, e.start)
                        if (first?.id == BLOCK && b.u8(first.start) and 0x7F == t.number.toInt()) {
                            if (!has(next)) return null
                            var found: El? = null; var other = false
                            each(b, e.start, next.toInt()) { if (it.id == BLOCK) found = it else if (it.id == REFERENCE) other = true }
                            val f = found
                            if (f?.length != null && !other) block(f.start, (f.start + f.length).toInt())?.let { return it }
                        }
                    }
                }
                at = next
            }
            return null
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
                    TRACKS -> if (end(b, e).toLong() == e.start + (e.length ?: 0)) tracks(b, e) else places[TRACKS] = headStart(b, e)
                    CUES, ATTACHMENTS, CHAPTERS, TAGS -> places[e.id] = headStart(b, e)
                    CLUSTER -> return@each
                }
            }
            // Some files have a second list of places, further on.
            places[SEEK_HEAD]?.let { fetch(SEEK_HEAD, it, 1L shl 20) }?.let { (all, e) -> seekHead(all, e) }
            if (scaleNs == 1_000_000L) places[INFO]?.let { fetch(INFO, it, 1L shl 20) }?.let { (all, e) -> info(all, e) }
            if (pictures == null) places[TRACKS]?.let { fetch(TRACKS, it, 8L shl 20) }?.let { (all, e) -> tracks(all, e) }
            val (all, cues) = places[CUES]?.let { fetch(CUES, it) } ?: return null
            val points = ArrayList<Pair<Long, Long>>()
            val ones = java.util.TreeMap<Long, Long>() // the pictures' own
            each(all, cues.start, end(all, cues)) { point ->
                if (point.id == CUE_POINT) {
                    var time = -1L
                    each(all, point.start, end(all, point)) { p ->
                        if (p.id == CUE_TIME) time = number(all, p)
                        else if (p.id == CUE_TRACK && time >= 0) {
                            var of = -1L; var place = -1L
                            each(all, p.start, end(all, p)) { if (it.id == CUE_CLUSTER) place = segment + number(all, it) else if (it.id == CUE_TRACK_NUMBER) of = number(all, it) }
                            if (place >= 0) { points += (time * scaleNs / 1_000_000) to place; if (of == pictures?.number) ones[time] = place }
                        }
                    }
                }
            }
            val extras = listOf(ATTACHMENTS, CHAPTERS, TAGS).mapNotNull { id ->
                val place = places[id]?.takeIf { it in 0 until size - 2 } ?: return@mapNotNull null
                val e = el(Bytes(r.read(place, minOf(64L, size - place).toInt())), 0)?.takeIf { it.id == id } ?: return@mapNotNull null
                e.length?.let { place..minOf(size, place + e.start + it) - 1 }
            }
            val video = pictures?.takeIf { it.kind != 0 && ones.isNotEmpty() }?.let { t ->
                val ticks = ones.keys.toLongArray(); val at = ones.values.toLongArray()
                Video(t.kind, t.extra, LongArray(ticks.size) { ticks[it] * scaleNs / 1_000_000 }, t.wide, t.high) { i, r -> picture(r, t, at[i], ticks[i]) }
            }
            return sorted(size, points, extras, video)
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
            const val CUE_TRACK_NUMBER = 0xF7L
            const val TRACKS = 0x1654AE6BL; const val TRACK = 0xAEL; const val TRACK_NUMBER = 0xD7L; const val TRACK_TYPE = 0x83L; const val CODEC = 0x86L; const val PRIVATE = 0x63A2L
            const val VIDEO = 0xE0L; const val WIDE = 0xB0L; const val HIGH = 0xBAL
            const val ENCODINGS = 0x6D80L; const val ENCODING_TYPE = 0x5033L; const val COMPRESSION = 0x5034L; const val ALGORITHM = 0x4254L; const val SETTINGS = 0x4255L; const val LEFT_OUT = 3L
            const val CLUSTER_TIME = 0xE7L; const val SIMPLE_BLOCK = 0xA3L; const val GROUP = 0xA0L; const val BLOCK = 0xA1L; const val REFERENCE = 0xFBL
            /** How much is read at first (a picture is a few hundred KB mostly), how much more at least, and in all. */
            const val FIRST = 320L * 1024; const val NEXT = 128L * 1024; const val MOST = 24L * 1024 * 1024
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
            // How big each picture is, and what they're packed in.
            val sizes = b.box(stbl, "stsz"); val same = sizes?.let { b.u32(it.start + 4) } ?: 0; val sized = sizes?.let { minOf(b.u32(it.start + 8), if (same > 0) Long.MAX_VALUE else (it.end - it.start - 12L) / 4) } ?: 0
            fun size(i: Long) = if (i >= sized) 0L else if (same > 0) same else b.u32(sizes!!.start + 12 + i.toInt() * 4)
            val entry = b.box(stbl, "stsd")?.let { boxes(b, it.start + 8, it.end).firstOrNull() }?.takeIf { it.type in PICTURES }
            val how = entry?.let { boxes(b, it.start + 78, it.end).firstOrNull { x -> x.type == "avcC" || x.type == "hvcC" } }
            val ones = ArrayList<LongArray>() // when, where, how big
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
                var from = place(chunk)
                if (sync == null) points += (time * 1000 / scale) to from
                for (k in 0 until inChunk) {
                    val bytes = size(sample)
                    if (sync != null && sample == syncAt(nextSync)) { points += (time * 1000 / scale) to place(chunk); nextSync++; if (bytes in 1..MOST) ones += longArrayOf(time * 1000 / scale, from, bytes) }
                    else if (sync == null && k == 0L && bytes in 1..MOST) ones += longArrayOf(time * 1000 / scale, from, bytes)
                    from += bytes
                    while (left == 0L && step + 1 < steps) { step++; left = b.u32(stts.start + 8 + step * 8) }
                    if (left == 0L) break
                    time += b.u32(stts.start + 8 + step * 8 + 4); left--
                    if (++sample > MAX_SAMPLES) return null
                }
            }
            val video = how?.takeIf { ones.isNotEmpty() }?.let { h ->
                Video(if (h.type == "avcC") Native.H264 else Native.HEVC, b.b.copyOfRange(h.start, h.end), LongArray(ones.size) { ones[it][0] }, (b.u32(entry.start + 24) shr 16).toInt(), (b.u32(entry.start + 24) and 0xFFFF).toInt()) { i, r -> r.read(ones[i][1], ones[i][2].toInt()).takeIf { it.size.toLong() == ones[i][2] } }
            }
            return sorted(size, points, video = video)
        }

        private companion object {
            /** (Not Dolby Vision's own: its colours need more than that.) */
            val PICTURES = setOf("avc1", "avc3", "hvc1", "hev1")
            const val MOST = 24L * 1024 * 1024
        }
    }
}

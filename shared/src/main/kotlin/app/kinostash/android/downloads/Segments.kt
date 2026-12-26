package app.kinostash.android.downloads

import app.kinostash.android.platform.writeAtomic

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A direct (HTTP) download split into byte ranges fetched in parallel. Many hosts (debrid services
 * especially) limit the speed of each connection, so several at once can be much faster. Progress
 * per range is kept next to the partial file, so a paused or interrupted download resumes.
 */
class Segments(
    val total: Long, initial: List<Range>,
    /** The file only takes the room of what's been written to it (see [createWithHoles]). */
    val holes: Boolean = false,
) {
    /** Of a torrent: the pieces that have been compared with their checksums (see [Mending]). Lock it to use it. */
    val right = java.util.BitSet()

    /** (Read by others at any time: it's replaced as a whole, and never looks more complete than it is.) */
    @Volatile private var list: List<Range> = initial.toList()
    val ranges: List<Range> get() = list

    /**
     * Bytes [start, end] inclusive; [done] of them are already written. [end] can move down when
     * another connection takes over the back half (see [steal]); lock the range to change either.
     */
    class Range(val start: Long, @Volatile var end: Long, @Volatile var done: Long = 0) {
        /** A connection is at it. */
        @Volatile var taken = false
        val size get() = end - start + 1
        val complete get() = done >= size
        val next get() = start + done
    }

    val doneBytes: Long get() = ranges.sumOf { minOf(it.done, it.size) }
    val complete: Boolean get() = ranges.all { it.complete }

    /** Something for a connection that's free: the biggest part nobody is at, else half of what the slowest one still has (see [steal]). Null: nothing's worth it. */
    fun next(): Range? = synchronized(this) {
        list.filter { !it.taken && !it.complete }.maxByOrNull { it.size - it.done }?.also { it.taken = true } ?: steal()
    }

    /**
     * The same while somebody watches it from [at] on: the first of what's missing there that nobody is at, no more than [most] bytes of
     * it; at the end of the file it goes on with what's missing before. A connection that's on its way there stops where this one begins.
     */
    fun nextFrom(at: Long, most: Long): Range? = synchronized(this) {
        tidy()
        val all = list.sortedBy { it.start }
        for (r in all.filter { it.end >= at } + all.filter { it.end < at }) {
            if (r.complete) continue
            val from = if (at in r.next..r.end) at else r.next
            // (Somebody is at it, and gets there in a moment.)
            if (r.taken && (from - r.next < NEAR || r.end - from < NEAR)) continue
            return cut(r, from, if (r.end - from < most) r.end else from + most - 1).also { it.taken = true }
        }
        null
    }

    /** What's missing in [r] from [from] to [to], as a part of its own. */
    private fun cut(r: Range, from: Long, to: Long): Range = synchronized(r) {
        val end = r.end
        val rest = if (to < end) listOf(Range(to + 1, end)) else emptyList()
        // Nothing of it is there: it becomes that part itself.
        if (r.done == 0L && from == r.start) { list = list + rest; r.end = to; return r }
        val part = Range(from, to)
        list = list + part + rest
        r.end = from - 1
        part
    }

    /** A connection doesn't go on with [r]. */
    fun leave(r: Range) = synchronized(this) { r.taken = false }

    /** Neighbours nobody is at become one again when the first of them is all there: with time there would be hundreds. */
    private fun tidy() {
        val all = list.sortedBy { it.start }.toMutableList(); var i = 0
        while (i < all.size - 1) {
            val a = all[i]; val b = all[i + 1]
            if (a.taken || b.taken || !a.complete) { i++; continue }
            all[i] = Range(a.start, b.end, a.size + b.done); all.removeAt(i + 1)
        }
        if (all.size != list.size) list = all
    }

    /** How much is there from [at] on without a gap. */
    fun there(at: Long): Long {
        var to = at
        for (r in list.sortedBy { it.start }) {
            if (r.end < to) continue
            if (r.start > to || r.next <= to) break
            to = minOf(r.next, r.end + 1)
            if (to <= r.end) break
        }
        return to - at
    }

    /** What's at [at] is there in a moment, as a connection is on its way to it. */
    fun comes(at: Long): Boolean = list.any { it.taken && at >= it.next && at <= it.end && at - it.next < NEAR }

    /**
     * A connection that has finished its part helps the slowest one: it takes the back half of the
     * range with the most left, so a single slow connection doesn't hold up the end of the download.
     * Null when what's left everywhere is too small to be worth a new connection.
     */
    fun steal(minLeft: Long = MIN_STEAL): Range? = synchronized(this) {
        val victim = list.filter { !it.complete }.maxByOrNull { it.size - it.done } ?: return null
        synchronized(victim) {
            val left = victim.size - victim.done
            if (left < minLeft) return null
            val mid = victim.next + left / 2
            val part = Range(mid, victim.end).also { it.taken = true }
            list = list + part
            victim.end = mid - 1
            part
        }
    }

    /**
     * Notes what's there of [part]. Not before that's really on the disk: what was only on its way there is lost when the phone goes off,
     * and with a note that said otherwise, the finished film would have holes.
     */
    fun save(file: File, part: File? = null) = runCatching {
        // A consistent picture: not halfway through a steal (which moves one range's end and adds another).
        val compared = synchronized(right) { right.toByteArray() }
        val snap = synchronized(this) { list.sortedBy { it.start }.map { r -> synchronized(r) { Triple(r.start, r.end, r.done) } } }
        val arr = JSONArray()
        snap.forEach { (a, b, d) -> arr.put(JSONArray().put(a).put(b).put(d)) }
        part?.onTheDisk()
        file.writeAtomic(JSONObject().put("total", total).put("ranges", arr).put("holes", holes).put("right", compared.joinToString("") { "%02x".format(it) }).toString())
    }

    companion object {
        /** Worth splitting only for big files (small ones finish quickly anyway). */
        const val MIN_SIZE = 32L * 1024 * 1024
        const val CONNECTIONS = 4
        /** Only split what's left of a range when both halves are still big. */
        const val MIN_STEAL = 8L * 1024 * 1024
        /** Less than this away from where a connection is at: it's there in a moment. */
        const val NEAR = 512L * 1024

        /** [total] bytes in [n] nearly equal ranges. */
        fun plan(total: Long, n: Int = CONNECTIONS, holes: Boolean = false): Segments {
            require(total > 0 && n > 0)
            val parts = minOf(n.toLong(), total).toInt()
            val size = total / parts
            val ranges = (0 until parts).map { i ->
                val start = i * size
                Range(start, if (i == parts - 1) total - 1 else start + size - 1)
            }
            return Segments(total, ranges, holes)
        }

        /**
         * A new file that only takes the room of what's written to it, wherever in it that is. Windows doesn't do that unasked: it fills
         * everything before a far-off piece with nothing first. 256 MB in four places of a film of 3 GB made the disk write 2.8 GB,
         * and it stood still for up to 6 seconds.
         */
        fun createWithHoles(file: File): Boolean = runCatching {
            java.nio.file.Files.newByteChannel(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.SPARSE).close()
        }.isSuccess

        /** Saved progress for a file of [total] bytes, or null when missing or for another size. */
        fun load(file: File, total: Long): Segments? = runCatching {
            if (!file.exists()) return null
            val o = JSONObject(file.readText())
            if (o.getLong("total") != total) return null
            val arr = o.getJSONArray("ranges")
            val ranges = (0 until arr.length()).map { i -> arr.getJSONArray(i).let { Range(it.getLong(0), it.getLong(1), it.getLong(2)) } }
            // The ranges must cover the file exactly, in order.
            if (ranges.isEmpty() || ranges.first().start != 0L || ranges.last().end != total - 1) return null
            if (ranges.zipWithNext().any { (a, b) -> b.start != a.end + 1 }) return null
            Segments(total, ranges, o.optBoolean("holes")).also { s -> s.right.or(java.util.BitSet.valueOf(o.optString("right").chunked(2).map { it.toInt(16).toByte() }.toByteArray())) }
        }.getOrNull()

        /** Whatever has been written to this file is on the disk once this returns. */
        fun File.onTheDisk() { if (exists()) java.io.RandomAccessFile(this, "rw").use { it.fd.sync() } }

        /** The room a partial download takes already: all it needs where that was reserved (up to 1.22.0), else what's been downloaded. */
        fun takes(part: File, segmentsFile: File): Long = when {
            !part.exists() -> 0
            segmentsFile.exists() && runCatching { JSONObject(segmentsFile.readText()).optBoolean("holes") }.getOrDefault(false) -> progressOf(part, segmentsFile)
            else -> part.length()
        }

        /** Bytes saved so far for a partial download (split or not). */
        fun progressOf(part: File, segmentsFile: File): Long {
            if (!part.exists()) return 0
            if (!segmentsFile.exists()) return part.length()
            return runCatching { JSONObject(segmentsFile.readText()).getLong("total") }.getOrNull()
                ?.let { load(segmentsFile, it)?.doneBytes } ?: 0L
        }
    }
}

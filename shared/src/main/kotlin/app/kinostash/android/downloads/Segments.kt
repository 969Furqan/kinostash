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
    private val list = java.util.concurrent.CopyOnWriteArrayList(initial)
    val ranges: List<Range> get() = list

    /**
     * Bytes [start, end] inclusive; [done] of them are already written. [end] can move down when
     * another connection takes over the back half (see [steal]); lock the range to change either.
     */
    class Range(val start: Long, @Volatile var end: Long, @Volatile var done: Long = 0) {
        val size get() = end - start + 1
        val complete get() = done >= size
        val next get() = start + done
    }

    val doneBytes: Long get() = ranges.sumOf { minOf(it.done, it.size) }
    val complete: Boolean get() = ranges.all { it.complete }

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
            val taken = Range(mid, victim.end)
            victim.end = mid - 1
            list.add(taken)
            taken
        }
    }

    fun save(file: File) = runCatching {
        // A consistent picture: not halfway through a steal (which moves one range's end and adds another).
        val snap = synchronized(this) { list.sortedBy { it.start }.map { r -> synchronized(r) { Triple(r.start, r.end, r.done) } } }
        val arr = JSONArray()
        snap.forEach { (a, b, d) -> arr.put(JSONArray().put(a).put(b).put(d)) }
        file.writeAtomic(JSONObject().put("total", total).put("ranges", arr).put("holes", holes).toString())
    }

    companion object {
        /** Worth splitting only for big files (small ones finish quickly anyway). */
        const val MIN_SIZE = 32L * 1024 * 1024
        const val CONNECTIONS = 4
        /** Only split what's left of a range when both halves are still big. */
        const val MIN_STEAL = 8L * 1024 * 1024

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
            Segments(total, ranges, o.optBoolean("holes"))
        }.getOrNull()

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

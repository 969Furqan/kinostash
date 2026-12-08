package app.kinostash.android.downloads

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A direct (HTTP) download split into byte ranges fetched in parallel. Many hosts (debrid services
 * especially) limit the speed of each connection, so several at once can be much faster. Progress
 * per range is kept next to the partial file, so a paused or interrupted download resumes.
 */
class Segments(val total: Long, val ranges: List<Range>) {
    /** Bytes [start, end] inclusive; [done] of them are already written. */
    class Range(val start: Long, val end: Long, @Volatile var done: Long = 0) {
        val size get() = end - start + 1
        val complete get() = done >= size
        val next get() = start + done
    }

    val doneBytes: Long get() = ranges.sumOf { minOf(it.done, it.size) }
    val complete: Boolean get() = ranges.all { it.complete }

    fun save(file: File) = runCatching {
        val arr = JSONArray()
        ranges.forEach { arr.put(JSONArray().put(it.start).put(it.end).put(it.done)) }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JSONObject().put("total", total).put("ranges", arr).toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        /** Worth splitting only for big files (small ones finish quickly anyway). */
        const val MIN_SIZE = 32L * 1024 * 1024
        const val CONNECTIONS = 4

        /** [total] bytes in [n] nearly equal ranges. */
        fun plan(total: Long, n: Int = CONNECTIONS): Segments {
            require(total > 0 && n > 0)
            val parts = minOf(n.toLong(), total).toInt()
            val size = total / parts
            val ranges = (0 until parts).map { i ->
                val start = i * size
                Range(start, if (i == parts - 1) total - 1 else start + size - 1)
            }
            return Segments(total, ranges)
        }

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
            Segments(total, ranges)
        }.getOrNull()

        /** Bytes saved so far for a partial download (split or not). */
        fun progressOf(part: File, segmentsFile: File): Long {
            if (!part.exists()) return 0
            if (!segmentsFile.exists()) return part.length()
            return runCatching { JSONObject(segmentsFile.readText()).getLong("total") }.getOrNull()
                ?.let { load(segmentsFile, it)?.doneBytes } ?: 0L
        }
    }
}

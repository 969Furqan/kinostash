package app.kinostash.android.downloads

import java.io.File

/**
 * What a torrent says about its contents: it's cut into pieces, all of the same length (mostly 256 KB to 16 MB) and through all of its
 * files in a row, and there's a checksum for each of them. [files]: how long each file is, in their order.
 */
class Checksums private constructor(val piece: Long, private val sums: ByteArray, val files: LongArray) {
    val total = files.sum()
    val count get() = sums.size / SIZE

    /** Where the file with that number begins. */
    fun begins(file: Int): Long { var at = 0L; for (i in 0 until file) at += files[i]; return at }

    fun isRight(n: Int, sum: ByteArray): Boolean = sum.size == SIZE && (0 until SIZE).all { sum[it] == sums[n * SIZE + it] }

    /** The number of the file that's [size] long: [said], if it is, else the only one that is. */
    fun which(said: Int?, size: Long): Int? = said?.takeIf { it in files.indices && files[it] == size } ?: files.indices.filter { files[it] == size }.singleOrNull()

    companion object {
        private const val SIZE = 20
        private const val MOST = 32L * 1024 * 1024

        /** From a torrent file, or null when it isn't one (or not all of it is there yet). */
        fun read(file: File): Checksums? = if (file.length() !in 1..MOST) null else runCatching { read(file.readBytes()) }.getOrNull()

        fun read(torrent: ByteArray): Checksums? = try {
            val info = (Bencoded(torrent).read() as Map<*, *>)["info"] as Map<*, *>
            val files = (info["files"] as List<*>?)?.map { (it as Map<*, *>)["length"] as Long } ?: listOf(info["length"] as Long)
            Checksums(info["piece length"] as Long, info["pieces"] as ByteArray, files.toLongArray())
                .takeIf { c -> c.piece > 0 && c.sums.size % SIZE == 0 && files.all { it >= 0 } && c.count.toLong() == (c.total + c.piece - 1) / c.piece }
        } catch (_: Exception) { null } catch (_: StackOverflowError) { null }
    }
}

/** How torrents write things down: "i42e", "4:text", "l…e" for a list, "d…e" for one with names. */
private class Bencoded(private val b: ByteArray) {
    private var at = 0
    private fun char() = b[at].toInt().toChar()
    private fun upTo(end: Char): Long { val from = at; while (char() != end) at++; return String(b, from, at++ - from, Charsets.ISO_8859_1).toLong() }
    private fun bytes(): ByteArray { val n = upTo(':'); require(n in 0..b.size - at); return b.copyOfRange(at, at + n.toInt()).also { at += it.size } }

    fun read(): Any = when (char()) {
        'i' -> { at++; upTo('e') }
        'l' -> { at++; val all = ArrayList<Any>(); while (char() != 'e') all += read(); at++; all }
        'd' -> { at++; val all = HashMap<String, Any>(); while (char() != 'e') { val name = String(bytes(), Charsets.ISO_8859_1); all[name] = read() }; at++; all }
        else -> bytes()
    }
}

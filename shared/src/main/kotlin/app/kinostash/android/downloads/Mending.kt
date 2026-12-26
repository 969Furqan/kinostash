package app.kinostash.android.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.BitSet
import java.util.zip.CRC32

/**
 * Puts right what's wrong in a torrent's download: each piece of it is compared with its checksum, and fetched again if it isn't what it
 * should be.
 *
 * The streaming server hands on what comes in before it has compared it (a film can begin sooner that way), and it never turns away who
 * sends something else. With one of those among the people who share a film, a download that looked complete had wrong data in hundreds
 * of places, and the player stopped at the first of them: "This file is damaged".
 */
class Mending(
    private val sums: Checksums,
    /** Which of the torrent's files it is. */
    private val index: Int,
    private val file: File,
    /** Beside it, for what's fetched again until it's right. */
    private val scratch: File,
    /** The pieces that are known to be right, by their numbers in the torrent. (Read by others at any time: lock it.) */
    private val right: BitSet = BitSet(),
    /** Hands over what's in the torrent's file number [i] from [from] up to and including [to], fetched once more. */
    private val fetch: suspend (i: Int, from: Long, to: Long, each: (ByteArray, Int) -> Unit) -> Unit,
) {
    private val begins = sums.begins(index); private val size = sums.files[index]
    private val first = (begins / sums.piece).toInt(); private val last = ((begins + size - 1) / sums.piece).toInt()
    private val wrong = LinkedHashSet<Int>(); private val given = HashSet<Int>()

    /** Somebody watches it meanwhile, and doesn't need to know: the disk isn't kept busy. */
    var gently = false

    /** So many pieces were wrong, and are right now. */
    @Volatile var mended = 0
        private set
    /** So many are wrong, as far as it's known. */
    val left: Int get() = synchronized(this) { wrong.size }
    /** So many couldn't be put right: whatever came was wrong again. */
    val hopeless: Int get() = synchronized(this) { given.size }

    private fun at(n: Int) = n * sums.piece
    private fun length(n: Int) = minOf(sums.piece, sums.total - at(n))
    private fun isRight(n: Int) = synchronized(right) { right[n] }
    /** All of the piece is in this file. (At its beginning and its end one can be shared with the file next to it.) */
    private fun isWhole(n: Int) = at(n) >= begins && at(n) + length(n) <= begins + size

    /** Compares the next piece that's [there] (asked with its first and last byte in the file). False: there's nothing to compare at the moment. */
    fun look(there: (from: Long, to: Long) -> Boolean): Boolean {
        var n = first
        while (true) {
            n = synchronized(right) { right.nextClearBit(n) }
            if (n > last) return false
            if (isWhole(n) && synchronized(this) { n !in wrong && n !in given } && there(at(n) - begins, at(n) - begins + length(n) - 1)) break
            n++
        }
        val sum = MessageDigest.getInstance("SHA-1")
        // (What can't be read any more is as good as wrong.)
        val read = runCatching { read(at(n) - begins, length(n)) { b, k -> sum.update(b, 0, k) } }.isSuccess
        if (read && sums.isRight(n, sum.digest())) synchronized(right) { right.set(n) } else synchronized(this) { wrong += n }
        return true
    }

    /**
     * Goes along with a download: compares what has come in, and puts right what isn't, one piece at a time as long as the rest still comes
     * in (the streaming server hasn't room for more), and only when it [may]. Returns once [all] of it is there: then it's time for [everything].
     */
    suspend fun alongside(all: () -> Boolean, may: () -> Boolean, there: (from: Long, to: Long) -> Boolean) {
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            if (look(there)) continue
            if (all()) return
            // (Something in the way: then it's tried again later. The download itself says so when it's more than that.)
            val did = may() && try { mendOne() } catch (_: IOException) { delay(3_000); false }
            if (!did) delay(400)
        }
    }

    /** All of it is there: what hasn't been compared yet is now, and what's wrong is put right. */
    suspend fun everything() {
        while (look { _, _ -> true }) { kotlin.coroutines.coroutineContext.ensureActive(); if (gently) delay(sums.piece * 1_000 / GENTLE) }
        // Those that are shared with the file next to it: that one's part is needed as well.
        for (n in setOf(first, last)) if (!isRight(n) && !isWhole(n)) synchronized(this) { if (n !in given) wrong += n }
        val together = (TOGETHER / sums.piece).toInt().coerceIn(1, 4)
        coroutineScope { repeat(together) { launch(Dispatchers.IO) { while (mendOne()) Unit } } }
    }

    /** Puts one piece right that's wrong. False: there's none (that nobody's at). */
    private suspend fun mendOne(): Boolean {
        val n = synchronized(this) { wrong.firstOrNull { it !in busy }?.also { busy += it } } ?: return false
        try {
            val ok = mend(n)
            synchronized(this) { wrong -= n; if (!ok) given += n }
            if (ok) synchronized(right) { right.set(n) }
        } finally { synchronized(this) { busy -= n } }
        return true
    }
    private val busy = HashSet<Int>()

    private suspend fun mend(n: Int): Boolean = Versions(n).use { v ->
        // What's there counts as well: mostly only a little of it is wrong. (Unless it can't be read.)
        val read = try { v.add { gather(n, there = true, it) }; true } catch (_: IOException) { false }
        // (Of a piece that's shared with the next file it wasn't known yet whether anything is wrong.)
        if (read && !isWhole(n) && v.right() != null) return true
        repeat(TRIES) {
            v.add { gather(n, there = false, it) }
            v.right()?.let { v.write(it, all = !read); synchronized(this) { mended++ }; return true }
        }
        false
    }

    /** All of a piece: from the file as far as it's [there], else fetched. */
    private suspend fun gather(n: Int, there: Boolean, each: (ByteArray, Int) -> Unit) {
        val from = at(n); val to = from + length(n); var at = 0L
        for ((i, long) in sums.files.withIndex()) {
            val a = maxOf(from, at) - at; val b = minOf(to, at + long) - at
            if (b > a) { if (there && i == index) read(a, b - a, each) else fetch(i, a, b - 1, each) }
            at += long
            if (at >= to) return
        }
    }

    private fun read(from: Long, n: Long, each: (ByteArray, Int) -> Unit) = RandomAccessFile(file, "r").use { f ->
        f.seek(from); val b = ByteArray(256 * 1024); var left = n
        while (left > 0) { val k = f.read(b, 0, minOf(b.size.toLong(), left).toInt()); if (k < 0) throw IOException("It ends early"); each(b, k); left -= k }
    }

    /** A piece as it came in one time and another, one after the other in a file of their own. */
    private inner class Versions(private val n: Int) : AutoCloseable {
        private val long = length(n); private val blocks = ((long + BLOCK - 1) / BLOCK).toInt()
        private val at = File(scratch.path + "-$n"); private val f = RandomAccessFile(at, "rw")
        /** What's in each block of each of them, for telling them apart. */
        private val marks = ArrayList<LongArray>()
        private val b = ByteArray(BLOCK)

        suspend fun add(from: suspend (each: (ByteArray, Int) -> Unit) -> Unit) {
            val mark = LongArray(blocks); var got = 0L; val crc = CRC32()
            f.seek(marks.size * long)
            from { bytes, k ->
                if (got + k > long) throw IOException("More than was asked for")
                f.write(bytes, 0, k)
                var i = 0
                while (i < k) {
                    val some = minOf(k - i, BLOCK - (got % BLOCK).toInt()); crc.update(bytes, i, some); i += some; got += some
                    if (got % BLOCK == 0L || got == long) { mark[((got - 1) / BLOCK).toInt()] = crc.value; crc.reset() }
                }
            }
            if (got != long) throw IOException("Less than was asked for ($got of $long)")
            marks += mark
        }

        /** Which of them each block is to be taken from to have it right. Null: it can't be had from these. */
        fun right(): IntArray? {
            choose(List(blocks) { intArrayOf(marks.lastIndex) })?.let { return it }
            if (marks.size < 2) return null
            // What's wrong is wrong in another way each time: what came twice the same is as good as certain, the rest is tried out …
            val versions = List(blocks) { i -> marks.indices.groupBy { marks[it][i] }.values.sortedByDescending { it.size } }
            fun some(which: (List<List<Int>>) -> List<List<Int>>) = choose(versions.map { v -> which(v).ifEmpty { v }.let { few -> IntArray(few.size) { few[it][0] } } })
            return some { v -> v.take(1).filter { it.size > 1 } }
                // … unless somebody always sends the same.
                ?: some { v -> v.filter { it.size > 1 } } ?: some { it }
        }

        /** Tries out what each block can be taken from, until the checksum is right. */
        private fun choose(from: List<IntArray>): IntArray? {
            // (With much left open there's a lot to try out: fetched once more, there's less.)
            val open = from.filter { it.size > 1 }
            if (open.isNotEmpty() && open.fold(1.0) { n, v -> n * v.size } * 2 * long / open.size > MOST_COMPARED) return null
            val chosen = IntArray(blocks); val until = System.nanoTime() + LONG_ENOUGH
            fun go(first: Int, sum: MessageDigest): Boolean {
                for (i in first until blocks) {
                    val v = from[i]
                    if (v.size == 1) { chosen[i] = v[0]; sum.update(b, 0, block(v[0], i)); continue }
                    return v.any { one -> System.nanoTime() < until && go(i + 1, (sum.clone() as MessageDigest).also { it.update(b, 0, block(one, i)); chosen[i] = one }) }
                }
                return sums.isRight(n, sum.digest())
            }
            return chosen.takeIf { go(0, MessageDigest.getInstance("SHA-1")) }
        }

        /** Block [i] of version [v] into [b]: how long it is. */
        private fun block(v: Int, i: Int): Int {
            val k = minOf(BLOCK.toLong(), long - i.toLong() * BLOCK).toInt()
            f.seek(v * long + i.toLong() * BLOCK); f.readFully(b, 0, k)
            return k
        }

        /** What was wrong in the file is taken from where it's right. */
        fun write(chosen: IntArray, all: Boolean) = RandomAccessFile(file, "rw").use { out ->
            for (i in 0 until blocks) if (all || marks[chosen[i]][i] != marks[0][i]) {
                val k = block(chosen[i], i); val to = at(n) + i.toLong() * BLOCK - begins // where it goes in the file
                val a = maxOf(0, -to).toInt(); val e = minOf(k.toLong(), size - to).toInt()
                if (e > a) { out.seek(to + a); out.write(b, a, e - a) }
            }
        }

        override fun close() { runCatching { f.close() }; at.delete() }
    }

    companion object {
        /** What the people who share it send at a time: so much is right or wrong together. */
        const val BLOCK = 16 * 1024
        /** So often a piece is fetched until it's left as it is. */
        const val TRIES = 8
        private const val TOGETHER = 16L * 1024 * 1024
        /** So many bytes a second. */
        private const val GENTLE = 40L * 1024 * 1024
        /** So many bytes may go into a checksum to find out which of several is right: about a second's worth. */
        private const val MOST_COMPARED = 400.0 * 1024 * 1024
        private const val LONG_ENOUGH = 3_000_000_000L
    }
}

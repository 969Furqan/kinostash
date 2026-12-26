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
    /** Shared with the file next to it: whether they're right can only be told with that one's part of them. */
    private val unsure = LinkedHashSet<Int>()

    /** Somebody watches it meanwhile, and doesn't need to know: the disk isn't kept busy. */
    @Volatile var gently = false

    /** So many pieces were wrong, and are right now. */
    @Volatile var mended = 0
        private set
    /** So many are wrong, as far as it's known. */
    val left: Int get() = synchronized(this) { wrong.size }
    /** So many couldn't be put right: whatever came was wrong again. */
    val hopeless: Int get() = synchronized(this) { given.size }
    /** Nobody can tell yet whether all of it is right: somebody who shares it has to send something for that. */
    val open: Boolean get() = synchronized(this) { wrong.isNotEmpty() || unsure.isNotEmpty() }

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
    suspend fun everything() { compare(); putRight() }

    /** Compares what hasn't been yet. Nobody else is needed for that. */
    suspend fun compare() {
        while (look { _, _ -> true }) { kotlin.coroutines.coroutineContext.ensureActive(); if (gently) delay(sums.piece * 1_000 / GENTLE) }
        for (n in setOf(first, last)) if (!isRight(n) && !isWhole(n)) synchronized(this) { if (n !in given && n !in wrong) unsure += n }
        synchronized(this) { looking = false }
    }

    /** Fetches what's wrong until it's right. */
    suspend fun putRight() {
        val together = (TOGETHER / sums.piece).toInt().coerceIn(1, 4)
        coroutineScope { repeat(together) { launch(Dispatchers.IO) { while (mendOne()) Unit } } }
    }

    /** Puts one piece right that's wrong. False: there's none (that nobody's at). */
    private suspend fun mendOne(): Boolean {
        val n = synchronized(this) { (unsure + wrong).firstOrNull { it !in busy }?.also { busy += it; cost[it] = 0 } } ?: return false
        try {
            val ok = mend(n)
            synchronized(this) { if (n in wrong) { fixed += length(n); spent += cost[n] ?: 0 }; wrong -= n; unsure -= n; if (!ok) given += n }
            if (ok) synchronized(right) { right.set(n) }
        } finally { synchronized(this) { busy -= n; coming -= n } }
        return true
    }
    private val busy = HashSet<Int>()

    private suspend fun mend(n: Int): Boolean = Versions(n).use { v ->
        // What's there counts as well: mostly only a little of it is wrong. (Unless it can't be read. That nobody sends the rest of it is another matter.)
        val read = try { v.add { gather(n, there = true, it) }; true } catch (_: Unreadable) { false }
        // (Of a piece that's shared with the next file it wasn't known yet whether anything is wrong.)
        if (read && !isWhole(n) && v.right() != null) return true
        synchronized(this) { if (unsure.remove(n)) wrong += n }
        repeat(TRIES) {
            v.add { gather(n, there = false, it) }
            v.right()?.let { v.write(it, all = !read); synchronized(this) { mended++ }; return true }
        }
        false
    }

    /** All of a piece: from the file as far as it's [there], else fetched. */
    private suspend fun gather(n: Int, there: Boolean, each: (ByteArray, Int) -> Unit) {
        val from = at(n); val to = from + length(n); var at = 0L
        synchronized(this) { coming[n] = 0 }
        for ((i, long) in sums.files.withIndex()) {
            val a = maxOf(from, at) - at; val b = minOf(to, at + long) - at
            if (b > a) { if (there && i == index) read(a, b - a, each) else fetch(i, a, b - 1) { bytes, k -> cameIn(n, k); each(bytes, k) } }
            at += long
            if (at >= to) return
        }
    }

    /** The file itself can't be read there. */
    private class Unreadable(e: IOException) : IOException(e)

    private fun read(from: Long, n: Long, each: (ByteArray, Int) -> Unit) = try { RandomAccessFile(file, "r") } catch (e: IOException) { throw Unreadable(e) }.use { f ->
        val b = ByteArray(256 * 1024); var left = n
        while (left > 0) {
            val k = try { if (left == n) f.seek(from); f.read(b, 0, minOf(b.size.toLong(), left).toInt()) } catch (e: IOException) { throw Unreadable(e) }
            if (k < 0) throw Unreadable(IOException("It ends early"))
            each(b, k); left -= k
        }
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

    // --- How it's going -------------------------------------------------------------------------

    /** All of it is still being compared. */
    private var looking = true
    /** What has come in for this, in bytes. */
    private var came = 0L
    /** For the pieces it's at: what has come in of them this time, and in all. */
    private val coming = HashMap<Int, Long>(); private val cost = HashMap<Int, Long>()
    /** Of those that are done: how long they are, and what had to come in for that. (With somebody who sends wrong data it's more.) */
    private var fixed = 0L; private var spent = 0L
    private val comparing = Pace(); private val loading = Pace()
    private var furthest = 0; private var heard = -1L; private var heardAt = 0L

    private fun cameIn(n: Int, k: Int) = synchronized(this) { came += k; coming.merge(n, k.toLong(), Long::plus); cost.merge(n, k.toLong(), Long::plus) }

    /** How it's going, for whoever shows it. Asked for about once a second, it can also say how long it still takes. */
    fun now(ms: Long = System.nanoTime() / 1_000_000): Mend = synchronized(this) {
        val all = last - first + 1; val seen = synchronized(right) { right.get(first, last + 1).cardinality() } + wrong.size + given.size
        val done = seen * sums.piece + came
        if (looking) return Mend(true, seen * 100 / all, wrong.size, comparing.at(ms, seen.toLong())?.takeIf { it > 0 }?.let { ((all - seen) / it).toLong() }, done = done)
        val rest = wrong.sumOf { length(it) }; val here = coming.entries.sumOf { (n, k) -> if (n in wrong) minOf(k, length(n)) else 0 }
        // (Some of it will be wrong again, and has to come once more: how much is known better with each piece that's done.)
        val few = 4 * sums.piece; val often = maxOf(1.0, (spent + few * 1.3) / (fixed + few))
        val speed = loading.at(ms, came)
        if (came != heard) { heard = came; heardAt = ms }
        // (A piece that has to be fetched once more doesn't take it back.)
        if (rest > 0) furthest = maxOf(furthest, ((fixed + here) * 100 / (fixed + rest)).toInt().coerceAtMost(99))
        Mend(
            wrong.isEmpty(), if (wrong.isEmpty()) seen * 100 / all else furthest, wrong.size,
            speed?.takeIf { it > 0 && rest > 0 }?.let { ((rest * often - here).coerceAtLeast(0.0) / it).toLong() }, speed?.toLong() ?: 0, waits = ms - heardAt > QUIET_MS, done = done,
        )
    }

    /**
     * Nobody has sent anything for quite a while, and all that's known of it is right: what it shares with the files next to it, only others
     * could tell, isn't worth waiting for. (Goes by [now].)
     */
    fun isAlone(ms: Long = System.nanoTime() / 1_000_000): Boolean = synchronized(this) { !looking && heard >= 0 && wrong.isEmpty() && unsure.isNotEmpty() && ms - heardAt > aloneMs }

    companion object {
        /** See [isAlone]. (Shorter in tests.) */
        internal var aloneMs = 25_000L
        /** Nothing for so long, and nobody is sending. */
        private const val QUIET_MS = 6_000L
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

/** How putting a download right is going (see [Mending.now]): first all of it is compared, then what's damaged is fetched again. */
data class Mend(
    /** It's still being found out what's damaged. If not, that's being fetched. */
    val comparing: Boolean,
    /** How far that is. Null: it hasn't begun, as somebody who shares it has to say what's right first. */
    val percent: Int?,
    /** So many parts are known to be damaged, and aren't right yet. */
    val parts: Int = 0,
    /** The seconds until that's done, the way it's going. Null: nobody can say (yet). */
    val left: Long? = null,
    /** What comes in, in bytes a second. */
    val speed: Long = 0,
    /** Nobody has sent anything for a while. */
    val waits: Boolean = false,
    /** What was compared and what came in, in bytes: as long as that grows, it gets somewhere. */
    val done: Long = 0,
) {
    companion object { val ASKING = Mend(comparing = true, percent = null) }
}

/** How much gets done a second, by the last [over] ms: steady enough to say how long the rest takes. */
internal class Pace(private val over: Long = 12_000) {
    private val marks = ArrayDeque<LongArray>()

    /** So much is [done] by now ([ms]). Null: it's too early to say. */
    fun at(ms: Long, done: Long): Double? {
        marks.addLast(longArrayOf(ms, done))
        while (marks.size > 2 && ms - marks[1][0] >= over) marks.removeFirst()
        val (since, had) = marks.first()
        return if (ms - since < ENOUGH_MS) null else (done - had) * 1000.0 / (ms - since)
    }

    private companion object { const val ENOUGH_MS = 1_500L }
}

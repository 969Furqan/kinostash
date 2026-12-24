package app.kinostash.desktop

import app.kinostash.android.downloads.Segments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.BitSet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/** The parts of a file that's downloaded, also while somebody watches it: then what comes next where they are is fetched first. */
class SegmentsTest {
    private val mb = 1L shl 20
    private fun Segments.Range.got(n: Long) { done = minOf(size, done + n) }
    private fun Segments.shape() = ranges.sortedBy { it.start }.joinToString(" ") { "${it.start / mb}-${(it.end + 1) / mb}:${it.done / mb}${if (it.taken) "*" else ""}" }

    @Test fun fromWhereSomebodyWatches() {
        val s = Segments.plan(400 * mb, 4)
        s.ranges.forEach { it.got(20 * mb) }
        assertEquals("0-100:20 100-200:20 200-300:20 300-400:20", s.shape())
        assertEquals(20 * mb, s.there(0)); assertEquals(5 * mb, s.there(15 * mb)); assertEquals(0L, s.there(20 * mb)); assertEquals(0L, s.there(70 * mb))
        // The first gap, in one piece after the other for each connection.
        val a = s.nextFrom(0, 8 * mb)!!; val b = s.nextFrom(0, 8 * mb)!!
        assertEquals(20 * mb to 28 * mb - 1, a.start to a.end); assertEquals(28 * mb to 36 * mb - 1, b.start to b.end)
        b.got(8 * mb); s.leave(b); assertEquals("not without a gap", 20 * mb, s.there(0))
        a.got(8 * mb); s.leave(a); assertEquals(36 * mb, s.there(0))
        // Somewhere else in the film; what's between stays to be done.
        val c = s.nextFrom(150 * mb, 8 * mb)!!; assertEquals(150 * mb, c.start); c.got(3 * mb); assertEquals(3 * mb, s.there(150 * mb))
        assertTrue(s.comes(153 * mb)); assertFalse(s.comes(170 * mb)); assertFalse(s.comes(140 * mb))
        s.leave(c)
        assertEquals("on with what's left of it", 153 * mb, s.nextFrom(150 * mb, 8 * mb)!!.start)
        // To the end of a gap, however long that is.
        val d = s.nextFrom(160 * mb, Long.MAX_VALUE)!!; assertEquals(160 * mb to 200 * mb - 1, d.start to d.end)
    }

    @Test fun atTheEndOnWithWhatsBefore() {
        val s = Segments.plan(40 * mb, 4)
        val end = s.nextFrom(38 * mb, 8 * mb)!!; assertEquals(38 * mb to 40 * mb - 1, end.start to end.end)
        assertEquals("what's before, from the beginning", 0L, s.nextFrom(38 * mb, 8 * mb)!!.start)
        end.got(2 * mb); s.leave(end); assertEquals(2 * mb, s.there(38 * mb)); assertFalse(s.complete)
    }

    /** A connection reads a big part from its beginning; somebody jumps to the middle of it. */
    @Test fun inTheMiddleOfWhatAConnectionIsAt() {
        val s = Segments.plan(400 * mb, 4); val a = s.next()!!; a.got(10 * mb)
        val b = s.nextFrom(50 * mb, 8 * mb)!!; assertEquals(50 * mb, b.start); assertEquals("it stops there", 50 * mb - 1, a.end)
        assertNull("right before one that's at it: it comes by itself", s.nextFrom(10 * mb, 8 * mb)?.takeIf { it.start < 58 * mb })
    }

    @Test fun whenNobodyWatches() {
        val s = Segments.plan(400 * mb, 4)
        val four = List(4) { s.next()!! }; assertEquals(4, four.map { it.start }.toSet().size)
        assertEquals("the fifth helps one of them", 50 * mb to 0L, s.next()!!.let { it.size to (it.end + 1) % (100 * mb) })
        four.forEach { s.leave(it) }
        // Left in pieces by somebody who watched: four connections do them one after the other, and don't leave any out.
        val t = Segments(100 * mb, (0 until 100L).map { Segments.Range(it * mb, (it + 1) * mb - 1, if (it % 3 == 0L) mb else 0) })
        var n = 0; while (true) { val r = t.next() ?: break; r.done = r.size; t.leave(r); n++ }
        assertTrue(t.complete); assertTrue("$n", n in 34..66)
    }

    /** Whatever's done in whichever order: the parts cover the file, no two connections fetch the same, and it says exactly what's there. */
    @Test fun anyOrder() {
        for (seed in 1..60) {
            val r = Random(seed); val unit = 256L * 1024; val units = 40 + r.nextInt(400); val total = units * unit - r.nextInt(1000)
            // (The test counts whole units, so it begins with parts that end where those do.)
            var s = Segments(total, listOf(0, 1, 2, 3).map { q -> Segments.Range(units / 4 * q * unit, if (q == 3) total - 1 else units / 4 * (q + 1) * unit - 1) }); val there = BitSet(units); val at = ArrayList<Segments.Range>(); val f = File.createTempFile("seg", ".json")
            fun size(u: Int) = if (u == units - 1) total - u * unit else unit
            fun check(what: String) {
                val all = s.ranges.sortedBy { it.start }
                assertEquals("$seed $what", 0L, all.first().start); assertEquals("$seed $what", total - 1, all.last().end)
                all.zipWithNext { a, b -> assertEquals("$seed $what: ${s.ranges.size} parts", a.end + 1, b.start) }
                assertEquals("$seed $what", (0 until units).filter { there[it] }.sumOf { size(it) }, s.doneBytes)
                assertEquals(there.cardinality() == units, s.complete)
                val u = r.nextInt(units); var n = u; while (n < units && there[n]) n++
                assertEquals("$seed $what: from $u", minOf(n * unit, total) - u * unit, s.there(u * unit))
                val gaps = (0 until units).count { !there[it] && (it == 0 || there[it - 1]) }
                assertTrue("$seed $what: ${all.size} parts for $gaps gaps", all.size <= 2 * gaps + 25)
            }
            var steps = 0
            while (!s.complete && steps++ < 5_000) {
                when (r.nextInt(10)) {
                    in 0..2 -> if (at.size < 5) s.nextFrom(r.nextInt(units) * unit, (1 + r.nextInt(12)) * unit)?.let { at += it }
                    3 -> if (at.size < 5) s.next()?.let { p ->
                        // (Half of one that's worked on begins in the middle of a unit: the test counts whole ones.)
                        if (p.start % unit != 0L) { s = Segments.load(f.also { x -> at.clear(); s.save(x) }, total)!!.let { l -> Segments(total, regular(l, unit, total)) } } else at += p
                    }
                    4 -> at.randomOrNull(r)?.let { at -= it; s.leave(it) }
                    5 -> if (r.nextInt(6) == 0) { s.save(f); s = Segments.load(f, total)!!; at.clear() }
                    else -> at.randomOrNull(r)?.let { p ->
                        if (!p.complete) { val u = (p.next / unit).toInt(); assertFalse("$seed: unit $u twice", there[u]); p.done += size(u); there.set(u) }
                        if (p.complete) { at -= p; s.leave(p) }
                    }
                }
                check("step $steps")
            }
            f.delete()
        }
    }

    /** The same parts, cut where units begin. */
    private fun regular(s: Segments, unit: Long, total: Long): List<Segments.Range> {
        val done = s.ranges.sortedBy { it.start }.filter { it.done > 0 }.map { it.start to it.next }
        val out = ArrayList<Segments.Range>(); var at = 0L
        while (at < total) {
            val end = minOf(at + unit, total) - 1; val got = done.any { (a, b) -> a <= at && b > end }
            val last = out.lastOrNull()
            if (last != null && last.complete && got) { out[out.size - 1] = Segments.Range(last.start, end, end - last.start + 1) }
            else if (last != null && last.done == 0L && !got) out[out.size - 1] = Segments.Range(last.start, end) else out += Segments.Range(at, end, if (got) end - at + 1 else 0)
            at = end + 1
        }
        return out
    }

    /** Others look at it at any time: it never seems to be complete before it is, and what's there never gets less. */
    @Test fun lookedAtWhileItChanges() {
        val s = Segments.plan(300 * mb, 4); val over = AtomicBoolean(); val wrong = java.util.Collections.synchronizedList(ArrayList<String>())
        val looks = List(2) { Thread { var most = 0L; var from0 = 0L; while (!over.get()) {
            val c = s.complete; val d = s.doneBytes; val t = s.there(0)
            if (c && d < 300 * mb) wrong += "complete with ${d / mb} MB"
            if (d < most) wrong += "less: $d after $most"; if (t < from0) wrong += "less from the start: $t after $from0"
            most = d; from0 = t
        } }.apply { start() } }
        val r = Random(5); val at = ArrayList<Segments.Range>(); var where = 0L
        while (!s.complete) {
            if (r.nextInt(40) == 0) where = r.nextLong(300) * mb
            if (at.size < 4) s.nextFrom(where, (1 + r.nextInt(4)) * mb)?.let { at += it }
            val p = at.randomOrNull(r) ?: continue
            p.got(128L * 1024); if (p.complete || r.nextInt(30) == 0) { at -= p; s.leave(p) }
        }
        over.set(true); looks.forEach { it.join() }
        assertEquals(emptyList<String>(), wrong.take(3)); assertEquals(300 * mb, s.there(0)); assertNotNull(s.ranges)
    }
}

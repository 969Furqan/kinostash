package app.kinostash.desktop

import androidx.compose.ui.graphics.ImageBitmap
import app.kinostash.android.player.Glances
import app.kinostash.android.player.own.Native
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Collections

/** The small pictures while you look for a place: the right one, soon, and nothing read that nobody wants to see. (With KS_DECODERS, see [KeyPicturesTest].) */
class GlancesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lib = System.getenv("KS_DECODERS")
    private val dir = File(System.getProperty("java.io.tmpdir"), "ks-glances").apply { mkdirs() }
    /** A key picture every two seconds, a minute long. */
    private val film = File(dir, "film.mkv")
    private var made = 0
    @Volatile private var may = true
    private val glances = Glances(scope, { may }) { _, w, h -> made++; ImageBitmap(w, h) }

    @Before fun setUp() {
        assumeTrue(lib != null); System.setProperty("kinostash.decoders", lib!!); assertTrue(Native.there)
        if (!film.exists()) assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24", "-t", "60", "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-pix_fmt", "yuv420p", film.path).inheritIO().start().waitFor())
    }
    @After fun tearDown() = scope.cancel()

    private fun until(what: String, ms: Long = 5_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("Never: $what (${glances.now.value?.ms})", System.currentTimeMillis() < end); Thread.sleep(5) } }
    private val shown get() = glances.now.value?.ms

    /** The film from elsewhere: where it was read, and how that goes. */
    private val read = Collections.synchronizedList(ArrayList<Long>())
    private fun far(name: String = "far", shared: Boolean = true, answer: suspend (Long) -> Unit = {}) = Glances.Source.file(film).let { f -> Glances.Source(name, false, f.size, shared) { from, count -> read += from; answer(from); f.reader.read(from, count) } }

    @Test fun onThisDeviceItFollowsYou() {
        glances.of(Glances.Source.file(film))
        assertNull(shown)
        glances.look(31_000); until("the picture there") { shown == 30_000L }
        assertEquals(640 / 360f, glances.shape.value!!, 0.02f)
        // Quickly along the bar: whatever comes in between, the last one is right.
        for (ms in 0L..58_000L step 250) { glances.look(ms); Thread.sleep(1) }
        until("the last one") { shown == 58_000L }
        assertTrue("not one for each step ($made)", made in 3..31)
        // Back to one it has already: at once.
        val had = made; glances.look(30_500); assertEquals(30_000L, shown); Thread.sleep(100); assertEquals(had, made)
        glances.done(); assertNull(shown); Thread.sleep(100); assertNull(shown)
        glances.look(12_345); until("again") { shown == 12_000L }
        // Another film: nothing of this one is left.
        glances.of(null); assertNull(shown); assertNull(glances.shape.value); glances.look(5_000); Thread.sleep(150); assertNull(shown)
        glances.of(Glances.Source.file(File(dir, "nowhere.mkv"))); glances.look(5_000); Thread.sleep(150); assertNull(shown)
        glances.of(Glances.Source.file(film)); glances.look(5_000); until("the first one again") { shown == 4_000L }
    }

    @Test fun fromElsewhereOnlyWhereYouStay() {
        glances.of(far())
        glances.look(1_000); until("the first") { shown == 0L }
        read.clear()
        for (ms in 1_000L..50_000L step 500) { glances.look(ms); Thread.sleep(4) }
        until("where it stopped") { shown == 50_000L }
        assertTrue("read ${read.size} times on the way", read.size <= 4)
        // While the right one is on its way: one from nearby, but none from somewhere else.
        glances.look(45_000); assertEquals(50_000L, shown); glances.look(25_000); assertNull(shown); until("the right one") { shown == 24_000L }
        // No room for it now: what's there is shown, and nothing is read.
        may = false; read.clear()
        glances.look(50_100); assertEquals(50_000L, shown); glances.look(8_100); Thread.sleep(400); assertEquals(0L, shown); assertEquals(0, read.size)
    }

    /** A link's go along with you, as this device's own do. One that takes its time is left, and what was shown before it doesn't stay. */
    @Test fun aLinkGoesAlong() {
        var takes = 40L
        glances.of(far(shared = false) { kotlinx.coroutines.delay(takes) })
        glances.look(1_000); until("the first") { shown == 0L }
        val seen = LinkedHashSet<Long>()
        for (ms in 1_000L..57_000L step 500) { glances.look(ms); Thread.sleep(4); shown?.let { seen += it } }
        until("where it stopped") { shown == 56_000L }
        assertTrue("some on the way: $seen", seen.size in 5..25)
        // A slow one: nothing old in its place, and on to where you are by then.
        takes = 100_000; glances.look(20_500); assertEquals(56_000L, shown); until("not the old one") { shown == null }
        takes = 40; glances.look(41_000); until("the other") { shown == 40_000L }
        // Twice nothing: it's left alone for a while.
        var refused = 0; glances.of(far("refuses", shared = false) { if (made > 0 && refused >= 0) { refused++; throw IOException("429") } })
        glances.look(5_000); Thread.sleep(300); assertNull(shown)
    }

    /** Before anybody looks: only what's to know about the film, and only when there's room for that. */
    @Test fun readyBefore() {
        may = false; glances.of(far()); glances.ready(); glances.look(3_000); Thread.sleep(200); assertEquals("nothing is read", 0, read.size); glances.done()
        may = true; glances.ready(); until("the index") { read.size >= 2 }; Thread.sleep(100); val n = read.size; assertEquals(0, made)
        glances.look(31_000); until("the picture") { shown == 30_000L }; assertTrue("only the picture: ${read.size - n}", read.size - n <= 2)
    }

    @Test fun oneThatTakesTooLongIsLeft() {
        val hangs = CompletableDeferred<Unit>(); var given = 0; var slow = false
        glances.of(far { if (slow) try { hangs.await() } finally { given++ } })
        glances.look(1_000); until("the first") { shown == 0L }
        slow = true; glances.look(31_000); Thread.sleep(400); assertNull(shown); assertEquals("still waiting", 0, given)
        // On to another place: nobody waits for that one any more.
        slow = false; glances.look(41_000); until("the other one") { shown == 40_000L }
        assertEquals(1, given)
        slow = true; glances.look(51_000); Thread.sleep(400); glances.done(); until("left") { given == 2 }
        assertNull(shown)
    }

    @Test fun withoutAnAnswerItTriesAgainLater() {
        var down = true
        val g = far { if (down) throw IOException("down") }
        glances.of(g); glances.look(1_000); Thread.sleep(300); assertNull(shown); assertNull(glances.shape.value)
        // Another copy meanwhile: that one's pictures.
        down = false
        glances.of(far("other")); glances.look(21_000); until("the other copy's") { shown == 20_000L }
    }

    @Test fun aFilmWithoutAnyIsReadOnce() {
        val other = File(dir, "other.webm")
        if (!other.exists()) assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24", "-t", "4", "-c:v", "libvpx-vp9", "-cpu-used", "8", "-deadline", "realtime", other.path).inheritIO().start().waitFor())
        val f = Glances.Source.file(other)
        glances.of(Glances.Source("other", true, f.size) { from, count -> read += from; f.reader.read(from, count) })
        glances.look(1_000); until("looked into") { read.isNotEmpty() }; Thread.sleep(200)
        val n = read.size; repeat(20) { glances.look(it * 100L); Thread.sleep(5) }; Thread.sleep(100)
        assertEquals(n, read.size); assertNull(shown)
    }
}

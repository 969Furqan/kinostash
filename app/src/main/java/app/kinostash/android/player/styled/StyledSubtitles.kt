package app.kinostash.android.player.styled

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.extractor.ExtractorsFactory
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Subtitles as they were made: an anime's, with fonts and colours of their own, signs where they belong in the picture, karaoke and
 * things that move. They come with the film ([StyledRenderer] hands them on line by line), or as a file from an addon ([file]).
 *
 * For each picture of the film libass says what's to be seen, and draws it when that's something else than before: on a thread of its
 * own, and no bigger than what's covered. [StyledView] puts it over the film when that picture is on.
 */
@UnstableApi
class StyledSubtitles(context: Context) : VideoFrameMetadataListener {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val guard = CrashGuard(this.context)

    /** You want them like that (else their words are shown like all others, in the look you've chosen). */
    @Volatile var wanted = true
        set(v) { if (field != v) { field = v; changed() } }
    /** Something here went wrong with this film. */
    @Volatile private var off = false
        set(v) { if (field != v) { field = v; changed() } }

    /** They can be drawn like that. */
    val can: Boolean get() = wanted && !off && StyledNative.here

    /** [can] is another now. */
    @Volatile internal var changed: () -> Unit = {}

    // --- What the view needs to know, on the main thread ------------------------------------------

    internal var view: StyledView? = null
    /** The size of the film's pictures. */
    var video: VideoSize = VideoSize.UNKNOWN
        set(v) { field = v; view?.place() }
    /** How big ordinary lines are; 1 as they were made. What has its place in the picture keeps its size. */
    var lines = 1f
        set(v) { field = v; view?.place() }

    /** An addon's file is on. */
    var fileShown = false
        private set

    // --- What to draw -----------------------------------------------------------------------------

    /** This much later than the film says. */
    @Volatile var laterMs = 0
        set(v) { if (field != v) { field = v; again() } }
    @Volatile private var frame: Frame? = null
    /** The film's picture that's next, in ms, and when it's on. */
    @Volatile private var at = NOT_YET
    @Volatile private var due = 0L
    @Volatile private var hd = true
    private val asked = AtomicBoolean()

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var released = false

    private fun work(what: () -> Unit) {
        val h = synchronized(this) {
            if (released) return
            handler ?: HandlerThread("Styled subtitles", Process.THREAD_PRIORITY_DISPLAY).also { it.start(); thread = it }.let { Handler(it.looper) }.also { handler = it }
        }
        h.post {
            try { what() } catch (e: Throwable) {
                // (No memory for the pictures, mostly.) Then their words, like all others.
                app.kinostash.android.data.ProblemLog.record("Subtitles", "Couldn't draw this film's subtitles as they were made; showing them plain", e)
                off = true
                clear()
            }
        }
    }

    // (All of these only on that thread.)
    /** libass with this film's fonts and lines; 0: none yet. */
    private var film = 0L
    private var fonts: FilmFonts? = null
    /** Something is to be drawn: the film's own lines, or a [script]. */
    private var on = false
    private var script = false
    private var placed: Frame? = null
    private var redraw = false
    private val area = IntArray(4)
    /** How many pictures in a row took too long, and how much smaller they're drawn for it. */
    private var late = 0
    private var smaller = 0

    /** The film's own subtitles are on from now on: this is what they look like, and the [own] fonts they bring. */
    internal fun begin(header: ByteArray, own: FilmFonts?) = work {
        if (script) return@work
        if (film == 0L || own !== fonts) open(own)
        on = StyledNative.begin(film, header)
        fresh()
    }

    /** One of their lines. */
    internal fun line(line: ByteArray, startMs: Long, lengthMs: Long) {
        val now = at
        work {
            if (!on || script) return@work
            StyledNative.line(film, line, 0, line.size, startMs, lengthMs)
            // (It should be on already: after a jump, or when it's paused.)
            if (now != NOT_YET && startMs <= now - laterMs && startMs + lengthMs > now - laterMs) { redraw = true; ask() }
        }
    }

    /** They're off. */
    internal fun end() = work { if (!script) clear() }

    /** An addon's .ass file is on (null: it's off). It uses the fonts in the film, too, if there are any. */
    fun file(text: String?, own: Any? = null) {
        if (text == null && !fileShown) return
        fileShown = text != null
        work {
            if (text == null) { script = false; clear(); return@work }
            script = true
            val f = own as? FilmFonts
            if (film == 0L || (f != null && f !== fonts)) open(f)
            on = StyledNative.whole(film, text.toByteArray())
            fresh()
        }
    }

    private fun fresh() { late = 0; smaller = 0; placed = null; redraw = true; if (on) guard.on(); ask() }

    private fun clear() {
        on = false
        guard.off()
        main.post { view?.let { v -> frame?.let { v.next(Picture(null, 0, 0, it, 0)) } } }
    }

    private fun open(own: FilmFonts?) {
        shut()
        film = StyledNative.open()
        check(film != 0L) { "no memory" }
        fonts = own
        val mine = film
        own?.listen { f -> work { if (film == mine) { StyledNative.font(mine, f.name, f.file.path); redraw = true; ask() } } }
            ?.forEach { StyledNative.font(mine, it.name, it.file.path) }
        val system = SystemFonts.ready(context)
        StyledNative.systemFonts(mine, system, SystemFonts.fallback)
        if (system == null) SystemFonts.look(context) { conf -> work { if (film == mine) { StyledNative.systemFonts(mine, conf, SystemFonts.fallback); redraw = true; ask() } } }
    }

    private fun shut() {
        fonts?.listen(null); fonts = null
        if (film != 0L) StyledNative.close(film)
        film = 0L; on = false; placed = null
    }

    // --- When and where ---------------------------------------------------------------------------

    /** (Called for each picture of the film, on the player's thread, a moment before it's on.) */
    override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        hd = when (format.colorInfo?.colorSpace) { C.COLOR_SPACE_BT709 -> true; null, Format.NO_VALUE -> format.height >= 720 || format.width >= 1280; else -> false }
        due = releaseTimeNs
        at = (presentationTimeUs + 500) / 1000
        if (handler != null) ask()
    }

    internal fun place(f: Frame?) { frame = f; if (f != null && handler != null) ask() }

    private fun ask() { if (!asked.getAndSet(true)) work(::draw) }
    private fun again() { if (handler != null) work { redraw = true; ask() } }

    private fun draw() {
        asked.set(false)
        val f = frame?.within(MOST_DOTS shr smaller); val ms = at; val due = due
        if (!on || film == 0L || f == null || ms == NOT_YET) return
        val began = System.nanoTime()
        if (f != placed) {
            StyledNative.place(film, f.width, f.height, f.videoWidth, f.videoHeight, f.top, f.bottom, f.left, f.right, f.lines.toDouble(), hd)
            placed = f; redraw = true
        }
        if (!StyledNative.look(film, ms - laterMs, area) && !redraw) return
        val w = area[2] - area[0]; val h = area[3] - area[1]
        val picture = if (w <= 0 || h <= 0) Picture(null, 0, 0, f, due) else {
            val b = take(w, h)
            if (b == null) { redraw = true; handler?.postDelayed({ ask() }, 8); return } // all of them are still on screen, or about to be
            if (!StyledNative.draw(film, b, area[0], area[1])) copy(b, area[0], area[1])
            Picture(b, area[0], area[1], f, due)
        }
        redraw = false
        main.post { view?.next(picture) ?: giveBack(picture) }
        // Too slow for this device, time and again: half as many dots from now on, and it's shown as big as before.
        late = if (System.nanoTime() - began > SLOW_NS) late + 1 else 0
        if (late >= 12 && smaller < 2) { smaller++; late = 0 }
        drawn.incrementAndGet()
    }

    /** How many pictures were drawn (for tests). */
    internal val drawn = AtomicInteger()

    /** (Where Android's bitmaps can't be drawn into directly.) */
    private fun copy(b: Bitmap, x: Int, y: Int) {
        val dots = ByteBuffer.allocateDirect(b.width * b.height * 4)
        StyledNative.drawTo(film, dots, b.width, b.height, x, y)
        b.copyPixelsFromBuffer(dots)
    }

    // --- The bitmaps: one on screen, one about to be, one being drawn into -------------------------

    private class Slot(var bitmap: Bitmap?, var free: Boolean = true)
    private val slots = Array(3) { Slot(null) }

    private fun take(w: Int, h: Int): Bitmap? = synchronized(slots) {
        val need = w * h * 4
        val s = slots.filter { it.free }.minByOrNull { val have = it.bitmap?.allocationByteCount ?: 0; if (have >= need) have - need else Int.MAX_VALUE - have } ?: return null
        val old = s.bitmap?.takeIf { it.allocationByteCount >= need }
        val b = old ?: run {
            s.bitmap?.recycle(); s.bitmap = null
            // (A little more than needed: the next one may be a little bigger.)
            Bitmap.createBitmap(w, minOf(h + h / 4 + 8, maxOf(h, MOST_DOTS / w)), Bitmap.Config.ARGB_8888)
        }
        if (b.width != w || b.height != h) b.reconfigure(w, h, Bitmap.Config.ARGB_8888)
        s.bitmap = b; s.free = false
        b
    }

    internal fun giveBack(p: Picture) = synchronized(slots) { slots.forEach { if (p.bitmap != null && it.bitmap === p.bitmap) it.free = true } }

    // --- The film ---------------------------------------------------------------------------------

    private val folder = File(this.context.cacheDir, "film-fonts")
    private val places = ArrayList<FilmFonts>()
    private var films = 0

    init { Thread { folder.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - DAY }?.forEach { it.deleteRecursively() } }.start() }

    /** What the player reads films with. */
    val reader: ExtractorsFactory = FilmReader(::newFonts, { damaged() }) { breaksOff(it) }
    /** Something in the film can't be read, and was left out. (Said by the thread that reads it.) */
    @Volatile var damaged: () -> Unit = {}
    /** Nothing behind this moment of the film (µs) can be read; null: that isn't so, or not known. */
    @Volatile var breaksOff: (Long?) -> Unit = {}

    /** A place for the fonts of a film that's being opened. */
    internal fun newFonts(): FilmFonts = synchronized(places) {
        val little = context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
        // (Each time the film is loaded again they come again: only the last ones are needed.)
        while (places.size > 1) places.removeAt(0).delete()
        FilmFonts(File(folder, "${System.nanoTime()}-${films++}"), if (little) 32 * MB else 96 * MB).also { places += it }
    }

    /** Another film is on now, [name] tells which: the fonts of those before aren't needed any more. */
    fun film(name: String) {
        at = NOT_YET
        off = guard.film(name)
    }

    /** You've left the film. */
    fun away() = guard.off()

    fun release() {
        val h = synchronized(this) { released = true; handler.also { handler = null } }
        view = null
        guard.off()
        val done = { shut(); synchronized(places) { places.forEach { it.delete() }; places.clear() } }
        if (h == null) { if (films > 0) Thread { done() }.start(); return }
        h.removeCallbacksAndMessages(null)
        h.post { done(); thread?.quitSafely() }
    }

    private companion object {
        const val NOT_YET = Long.MIN_VALUE
        /** No bigger than Full HD: nobody sees more of them on a phone, and it's the size of a TV's own menus, too. */
        const val MOST_DOTS = 1920 * 1080
        const val SLOW_NS = 33_000_000L
        const val MB = 1024L * 1024
        const val DAY = 24 * 60 * 60_000L
    }
}

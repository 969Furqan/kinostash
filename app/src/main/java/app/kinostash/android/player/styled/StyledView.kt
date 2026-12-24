package app.kinostash.android.player.styled

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.Choreographer
import android.view.View
import androidx.media3.common.util.UnstableApi

/** What's to be seen from [due] on (when the film's picture it belongs to is on, by [System.nanoTime]): [bitmap], at [x], [y] of a picture of [frame]'s size; null: nothing. */
internal class Picture(val bitmap: Bitmap?, val x: Int, val y: Int, val frame: Frame, val due: Long)

/** Shows [StyledSubtitles] over the film; as big as what the film is in, and [way] says how that's in there (one of AspectRatioFrameLayout's). */
@UnstableApi
class StyledView(context: Context, private val subtitles: StyledSubtitles) : View(context) {
    private val coming = ArrayDeque<Picture>()
    private var shown: Picture? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val from = Rect()
    private val to = Rect()
    private var frame: Frame? = null
    private var ticking = false
    private val tick = Choreographer.FrameCallback { now -> ticking = false; if (isAttachedToWindow) turn(now) }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    var way = 0
        set(v) { if (field != v) { field = v; place() } }

    /** The film or its size on screen is another one. */
    fun place() {
        val v = subtitles.video
        val f = Frame.of(width, height, v.width, v.height, v.pixelWidthHeightRatio, way, subtitles.lines)
        if (f == frame) return
        frame = f
        subtitles.place(f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); place() }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); subtitles.view = this; frame = null; place() }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (subtitles.view === this) { subtitles.view = null; subtitles.place(null) }
        coming.forEach(subtitles::giveBack); coming.clear()
        shown?.let(subtitles::giveBack); shown = null
    }

    internal fun next(p: Picture) {
        coming += p
        if (!ticking) { ticking = true; Choreographer.getInstance().postFrameCallback(tick) }
    }

    private fun turn(now: Long) {
        // What's drawn now is on screen about two frames later, and the film's picture in the first one after [Picture.due].
        val soon = now + (1.7e9 / (display?.refreshRate?.takeIf { it > 1 } ?: 60f)).toLong()
        var next: Picture? = null
        while (coming.isNotEmpty() && (coming.first().due <= soon || coming.first().due > now + FAR)) {
            next?.let(subtitles::giveBack)
            next = coming.removeFirst()
        }
        if (next != null) {
            val before = shown
            shown = next
            invalidate()
            // (Not before what's on screen is drawn without it.)
            before?.let { b -> post { subtitles.giveBack(b) } }
        }
        if (coming.isNotEmpty()) { ticking = true; Choreographer.getInstance().postFrameCallback(tick) }
    }

    override fun onDraw(canvas: Canvas) {
        val p = shown ?: return
        val b = p.bitmap ?: return
        val f = frame ?: return
        // (What was drawn before the film got another size is put where it belongs now.)
        val kx = f.width.toFloat() / p.frame.width; val ky = f.height.toFloat() / p.frame.height
        from.set(0, 0, b.width, b.height)
        to.set((f.x + p.x * kx).toInt(), (f.y + p.y * ky).toInt(), Math.round(f.x + (p.x + b.width) * kx), Math.round(f.y + (p.y + b.height) * ky))
        canvas.drawBitmap(b, from, to, paint)
    }

    private companion object { /** No picture is this far ahead: the clock isn't the one it says. */ const val FAR = 1_000_000_000L }
}

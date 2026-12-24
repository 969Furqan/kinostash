package app.kinostash.android.player.styled

import androidx.media3.ui.AspectRatioFrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where the film's picture is on screen: its visible part, from ([x], [y]) on, [width] x [height] big. It goes on beyond that by [top],
 * [bottom], [left] and [right] when the film is zoomed in. [lines]: how big ordinary lines are, 1 as they were made.
 */
internal data class Frame(
    val x: Int, val y: Int, val width: Int, val height: Int,
    val top: Int, val bottom: Int, val left: Int, val right: Int,
    val videoWidth: Int, val videoHeight: Int, val lines: Float,
) {
    /** The same, with no more than [dots] of them (it's shown as big as before). */
    fun within(dots: Int): Frame {
        val k = sqrt(dots.toDouble() / (width.toDouble() * height))
        if (k >= 1) return this
        fun s(v: Int) = (v * k).roundToInt()
        return copy(x = s(x), y = s(y), width = max(1, s(width)), height = max(1, s(height)), top = s(top), bottom = s(bottom), left = s(left), right = s(right))
    }

    companion object {
        /** In a view of that size, in one of [AspectRatioFrameLayout]'s ways: the same place it gives the film. [ratio]: how wide the film's dots are. */
        fun of(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int, ratio: Float, way: Int, lines: Float): Frame? {
            if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return null
            var w = viewWidth; var h = viewHeight
            val shape = videoWidth * (if (ratio > 0) ratio else 1f) / videoHeight
            val wider = shape / (viewWidth.toFloat() / viewHeight) - 1
            if (abs(wider) > 0.01f) when (way) {
                AspectRatioFrameLayout.RESIZE_MODE_FIT -> if (wider > 0) h = (w / shape).toInt() else w = (h * shape).toInt()
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> if (wider > 0) w = (h * shape).toInt() else h = (w / shape).toInt()
                AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH -> h = (w / shape).toInt()
                AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT -> w = (h * shape).toInt()
            }
            val x = (viewWidth - w) / 2; val y = (viewHeight - h) / 2
            val seenW = min(w, viewWidth); val seenH = min(h, viewHeight)
            if (seenW <= 0 || seenH <= 0) return null
            val left = max(0, -x); val top = max(0, -y)
            return Frame(max(0, x), max(0, y), seenW, seenH, top, h - seenH - top, left, w - seenW - left, videoWidth, videoHeight, lines)
        }
    }
}

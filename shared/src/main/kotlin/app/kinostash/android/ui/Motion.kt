package app.kinostash.android.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

/**
 * How pages move, the same everywhere: deeper pages slide in from the right (and back from the
 * left), switching tabs or sections fades through with a slight zoom. Quick and soft: content
 * arrives fast and eases into place, so it never feels like waiting.
 */
object Motion {
    /** Fast start, gentle landing (Material's "emphasized decelerate"). */
    private val Arrive = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    /** Leaving: quick and out of the way. */
    private val Leave = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Opening something (a title, its streams, a settings page). */
    fun forward(): ContentTransform =
        (slideInHorizontally(tween(340, easing = Arrive)) { it / 5 } + fadeIn(tween(220, easing = Arrive))) togetherWith
            (slideOutHorizontally(tween(260, easing = Leave)) { -it / 12 } + fadeOut(tween(160)))

    /** Going back. */
    fun back(): ContentTransform =
        (slideInHorizontally(tween(340, easing = Arrive)) { -it / 5 } + fadeIn(tween(220, easing = Arrive))) togetherWith
            (slideOutHorizontally(tween(260, easing = Leave)) { it / 12 } + fadeOut(tween(160)))

    /** Switching tab or section: the old one fades out, the new one fades in, settling from slightly smaller. */
    fun through(): ContentTransform =
        (fadeIn(tween(260, delayMillis = 70, easing = Arrive)) + scaleIn(tween(320, delayMillis = 70, easing = Arrive), initialScale = 0.96f)) togetherWith
            fadeOut(tween(110))

    /** A small change in place (another settings page beside a fixed list): fade with a short rise. */
    fun swap(): ContentTransform =
        (fadeIn(tween(240, delayMillis = 50, easing = Arrive)) + slideInVertically(tween(300, delayMillis = 50, easing = Arrive)) { it / 30 }) togetherWith
            fadeOut(tween(100))

    /** Colours (selection highlights) ease rather than jump. */
    fun <T> color() = tween<T>(220, easing = Arrive)
}

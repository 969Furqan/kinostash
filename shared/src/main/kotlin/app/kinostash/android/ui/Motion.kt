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

    private val calm get() = Appearance.reduceMotion
    /** With reduce motion on: a short cross-fade, nothing moves. */
    private fun fade(): ContentTransform = fadeIn(tween(150)) togetherWith fadeOut(tween(100))

    /** Opening something (a title, its streams, a settings page). */
    fun forward(): ContentTransform = if (calm) fade() else
        (slideInHorizontally(tween(340, easing = Arrive)) { it / 5 } + fadeIn(tween(220, easing = Arrive))) togetherWith
            (slideOutHorizontally(tween(260, easing = Leave)) { -it / 12 } + fadeOut(tween(160)))

    /** Going back. */
    fun back(): ContentTransform = if (calm) fade() else
        (slideInHorizontally(tween(340, easing = Arrive)) { -it / 5 } + fadeIn(tween(220, easing = Arrive))) togetherWith
            (slideOutHorizontally(tween(260, easing = Leave)) { it / 12 } + fadeOut(tween(160)))

    /** Switching tab or section: the old one fades out, the new one fades in, settling from slightly smaller. */
    fun through(): ContentTransform = if (calm) fade() else
        (fadeIn(tween(260, delayMillis = 70, easing = Arrive)) + scaleIn(tween(320, delayMillis = 70, easing = Arrive), initialScale = 0.96f)) togetherWith
            fadeOut(tween(110))

    /** A small change in place (another settings page beside a fixed list): fade with a short rise. */
    fun swap(): ContentTransform = if (calm) fade() else
        (fadeIn(tween(240, delayMillis = 50, easing = Arrive)) + slideInVertically(tween(300, delayMillis = 50, easing = Arrive)) { it / 30 }) togetherWith
            fadeOut(tween(100))

    /** The phone's tab bar sliding back in / away (with the page making room for it). */
    fun barIn() = if (calm) androidx.compose.animation.expandVertically(tween(150), expandFrom = androidx.compose.ui.Alignment.Top) + fadeIn(tween(150)) else androidx.compose.animation.slideInVertically(tween(300, easing = Arrive)) { it } +
        androidx.compose.animation.expandVertically(tween(300, easing = Arrive), expandFrom = androidx.compose.ui.Alignment.Top)
    fun barOut() = if (calm) androidx.compose.animation.shrinkVertically(tween(120), shrinkTowards = androidx.compose.ui.Alignment.Top) + fadeOut(tween(120)) else androidx.compose.animation.slideOutVertically(tween(220, easing = Leave)) { it } +
        androidx.compose.animation.shrinkVertically(tween(220, easing = Leave), shrinkTowards = androidx.compose.ui.Alignment.Top)

    /** Colours (selection highlights) ease rather than jump. */
    fun <T> color() = tween<T>(220, easing = Arrive)

    /** Small things appearing in place (floating buttons, pills, hover overlays): grow in, or just fade with reduce motion. */
    fun popIn(initialScale: Float = 0f, ms: Int? = null) =
        if (calm) fadeIn(tween(150)) else fadeIn(ms?.let { tween(it) } ?: androidx.compose.animation.core.spring()) + scaleIn(ms?.let { tween(it + 60) } ?: androidx.compose.animation.core.spring(), initialScale)
    fun popOut(targetScale: Float = 0f, ms: Int? = null) =
        if (calm) androidx.compose.animation.fadeOut(tween(100)) else fadeOut(ms?.let { tween(it) } ?: androidx.compose.animation.core.spring()) +
            androidx.compose.animation.scaleOut(ms?.let { tween(it) } ?: androidx.compose.animation.core.spring(), targetScale)

    /** Bars and cards arriving from an edge (undo bar from below, Up next from the side). */
    fun riseIn() = if (calm) fadeIn(tween(150)) else fadeIn() + slideInVertically { it / 2 }
    fun riseOut() = if (calm) fadeOut(tween(100)) else fadeOut() + androidx.compose.animation.slideOutVertically { it / 2 }
    fun sideIn() = if (calm) fadeIn(tween(150)) else fadeIn() + slideInHorizontally { it / 3 }
    fun sideOut() = if (calm) fadeOut(tween(100)) else fadeOut() + slideOutHorizontally { it / 3 }
}

/** A list item that glides when the list reorders and fades in/out (still, with reduce motion). */
@androidx.compose.runtime.Composable
fun androidx.compose.foundation.lazy.LazyItemScope.motionItem(): androidx.compose.ui.Modifier =
    if (Appearance.reduceMotion) androidx.compose.ui.Modifier.animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = null)
    else androidx.compose.ui.Modifier.animateItem()

/** The same for grid items. */
@androidx.compose.runtime.Composable
fun androidx.compose.foundation.lazy.grid.LazyGridItemScope.motionItem(): androidx.compose.ui.Modifier =
    if (Appearance.reduceMotion) androidx.compose.ui.Modifier.animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = null)
    else androidx.compose.ui.Modifier.animateItem()

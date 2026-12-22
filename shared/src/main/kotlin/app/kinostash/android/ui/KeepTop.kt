package app.kinostash.android.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * Keeps a list that's at its top at its top when [content] changes. A lazy list otherwise holds on to
 * the row it shows first, so what arrives above that row (a search's top result, a better stream from
 * a slower addon) lands out of sight. A list that's been scrolled stays where it is.
 */
@Composable
fun KeepTop(state: LazyListState, vararg content: Any?) {
    DisposableEffect(state, *content) {
        if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 && !state.isScrollInProgress) state.requestScrollToItem(0)
        onDispose { }
    }
}

/**
 * Finds your place in [state]'s list again after you've been on another page, with [above] rows on
 * top of what the list is for. Those can have come or gone meanwhile (the title you opened is in your
 * library now, so "In your library" is new), and a lazy list remembers its place by number. While
 * it's on screen it holds on to the row itself.
 */
@Composable
fun KeepPlace(state: LazyListState, above: Int) {
    var before by rememberSaveable { mutableIntStateOf(above) }
    DisposableEffect(state) {
        val at = state.firstVisibleItemIndex
        if (above != before && at >= before) state.requestScrollToItem(at + above - before, state.firstVisibleItemScrollOffset)
        onDispose { }
    }
    SideEffect { before = above }
}

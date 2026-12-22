package app.kinostash.android.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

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

package app.kinostash.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * For a row in a page that scrolls. All that's seen of it at once ([inSight] things) is put together in the pauses between
 * frames, before the row comes in sight. (By default only its first two are: the others came all in the frame in which it
 * appeared, and on a phone the page stood still for a moment at every new row.)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberRowState(inSight: Int = 5): LazyListState =
    rememberLazyListState(prefetchStrategy = remember(inSight) { LazyListPrefetchStrategy(nestedPrefetchItemCount = inSight) })

/** So many rows after the last one in sight are fetched before you get to them. */
private const val AHEAD = 3

/** Has the rows of Home that come next in [list] fetched, so that they're there when you get to them. Ones with nothing in them are left out then already. */
@Composable
fun FetchRowsAhead(rows: List<HomeRows.Row>, tab: String, list: LazyListState) {
    LaunchedEffect(rows, tab, HomeRows.refreshTick) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }.let { seen -> rows.indexOfLast { it.key in seen } } }
            .distinctUntilChanged()
            .collect { last -> for (row in rows.drop(last + 1).take(AHEAD)) launch { if (HomeRows.ahead(row)?.items?.isEmpty() == true) HomeRows.markEmpty(tab, row) } }
    }
}

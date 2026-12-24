package app.kinostash.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridPrefetchStrategy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.layout.PrefetchScheduler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * What's next in a list is put together in the pauses between frames, so that it's ready when it comes in sight. This is how, where
 * Compose has nothing for it: on Windows. (Null: it does it by itself, on the phone and the TV.)
 */
@OptIn(ExperimentalFoundationApi::class)
var pauses: PrefetchScheduler? = null

@OptIn(ExperimentalFoundationApi::class)
private class ListAhead(inSight: Int, override val prefetchScheduler: PrefetchScheduler?) : LazyListPrefetchStrategy by LazyListPrefetchStrategy(inSight)

@OptIn(ExperimentalFoundationApi::class)
private class GridAhead(override val prefetchScheduler: PrefetchScheduler?) : LazyGridPrefetchStrategy by LazyGridPrefetchStrategy()

/**
 * For a row in a page that scrolls. All that's seen of it at once ([inSight] things) is put together before the row comes in sight.
 * (By default only its first two are: the others came all in the frame in which it appeared, and on a phone the page stood still for
 * a moment at every new row.)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberRowState(inSight: Int = 5): LazyListState = rememberLazyListState(prefetchStrategy = remember(inSight) { ListAhead(inSight, pauses) })

/** For a page or a list that scrolls. */
@Composable
fun rememberPageState(): LazyListState = rememberRowState(2)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberGridState(): LazyGridState = rememberLazyGridState(prefetchStrategy = remember { GridAhead(pauses) })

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

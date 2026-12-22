package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.kinostash.android.Core
import app.kinostash.android.data.AddonRepository
import kotlinx.coroutines.delay

/**
 * A search as it stands: what's come in so far, whether more may follow, and the addons that didn't
 * answer (so an empty list isn't blamed on the spelling). [again] asks every addon afresh. While
 * [stale], the results are still those of the search before.
 */
class Search(val results: List<AddonRepository.SearchSection>, val searching: Boolean, val failed: List<String>, val stale: Boolean, val again: () -> Unit)

private class SearchRun(var key: String?, results: List<AddonRepository.SearchSection>) {
    var results by mutableStateOf(results)
    var resultsOf by mutableStateOf(key)
    var searching by mutableStateOf(false)
    var failed by mutableStateOf<List<String>>(emptyList())
    var attempt by mutableIntStateOf(0)
    var asked = 0 // the attempts already made
}

/**
 * Searches for [query] (only [type]'s catalogs, or every one) and again whenever it changes, [pauseMs]
 * after the last letter; blank searches for nothing. Results of a search done in the last few minutes
 * are there from the first frame, so coming back to one finds the list as it was. While typing, the
 * last results stay up until new ones come in. It searches again by itself when the internet comes
 * back after leaving something out, and when addons are added or removed.
 */
@Composable
fun rememberSearch(query: String, type: String? = null, pauseMs: Long = 0): Search {
    val q = query.trim()
    val key = if (q.isEmpty()) "" else "${type.orEmpty()}|$q"
    val addons by Core.addons.addons.collectAsState()
    val run = remember {
        val kept = if (q.isEmpty()) emptyList() else Core.addons.cachedSearch(q, type)
        SearchRun(if (kept != null) key else null, kept.orEmpty())
    }
    LaunchedEffect(key, run.attempt, addons) {
        run.failed = emptyList()
        val again = run.attempt > run.asked
        run.asked = run.attempt
        val kept = if (q.isEmpty()) emptyList() else if (again) null else Core.addons.cachedSearch(q, type)
        run.searching = kept == null
        run.key = key
        if (kept != null) { run.results = kept; run.resultsOf = key; return@LaunchedEffect }
        if (!again) delay(pauseMs)
        Core.addons.searchFlow(q, type, fresh = again).collect { p ->
            if (p.items.isNotEmpty() || p.complete) { run.results = p.items; run.resultsOf = key }
            run.failed = if (p.complete) p.failed else emptyList()
            run.searching = !p.complete
        }
    }
    OnReconnect { if (q.isNotEmpty() && (run.failed.isNotEmpty() || run.results.isEmpty())) run.attempt++ }
    // For the frame before the search above starts, what's there is still the last one's.
    val current = run.key == key
    return Search(run.results, run.searching || !current, if (current) run.failed else emptyList(), stale = run.resultsOf != key) {
        run.attempt++
        run.searching = true
        run.failed = emptyList()
    }
}

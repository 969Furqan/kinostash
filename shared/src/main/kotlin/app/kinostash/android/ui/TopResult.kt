package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.kinostash.android.data.AddonRepository
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.SearchTop
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What goes on top of a search's results: [title], or null while it's being worked out ([pending]). */
data class TopResult(val title: MetaPreview?, val pending: Boolean) {
    companion object {
        /** After the first results, how long to wait for the other kind (films and series answer separately). */
        const val OTHER_KIND_MS = 500L
        /** The longest the choice between a film and a series waits for their details. */
        const val SETTLE_MS = 1_500L
    }
}

/**
 * The title [query] most likely means, picked from [results] as they come in ([searching]: more may
 * follow). When a film and a series both have that name (Fargo, Death Note), the one more people
 * watch goes first; that takes a look at the details of both, so for a moment it's pending, and the
 * card doesn't show one title and then swap it for another. [type]: "movie" or "series" when only
 * those are searched.
 */
@Composable
fun rememberTopResult(query: String, results: List<AddonRepository.SearchSection>, searching: Boolean, type: String? = null): TopResult {
    val options = remember(query, results) { SearchTop.candidates(query, results) }
    val ids = options.map { it.type + it.id }
    var settled by remember(ids) { mutableStateOf(options.singleOrNull() ?: settle(options, wait = false)) }
    LaunchedEffect(ids) {
        if (settled != null || options.isEmpty()) return@LaunchedEffect
        withTimeoutOrNull(TopResult.SETTLE_MS) { coroutineScope { options.forEach { launch { runCatching { MetaCache.load(it.type, it.id) } } } } }
        settled = settle(options, wait = true)
    }
    val oneKind = type == "movie" || type == "series"
    var waited by remember(query) { mutableStateOf(false) }
    LaunchedEffect(query, results) { if (results.isNotEmpty()) { delay(TopResult.OTHER_KIND_MS); waited = true } }
    val early = options.size == 1 && searching && !waited && !oneKind
    return if (settled == null || early) TopResult(null, pending = options.isNotEmpty()) else TopResult(settled, pending = false)
}

/**
 * The more watched of [options]. Null when a title's details aren't here yet, unless that's been waited
 * for ([wait]): then it's one of those that are. (What few people look up takes a catalog the longest.)
 */
internal fun settle(options: List<MetaPreview>, wait: Boolean): MetaPreview? {
    val details = options.associateWith { MetaCache.get(it.type, it.id) }
    return if (wait || details.values.all { it != null }) SearchTop.settle(options) { details[it]?.popularity ?: -1.0 } else null
}

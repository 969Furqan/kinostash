package app.kinostash.android.tv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.HomeRows
import app.kinostash.android.ui.KeepTop
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.rememberNoAddons
import app.kinostash.android.ui.rememberRowContent
import app.kinostash.android.ui.rememberShownRows
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the big header at the top of Home shows: the featured title, or the card last in focus. */
private data class Spot(val type: String, val id: String, val name: String, val poster: String?, val caption: String? = null)

/** Rows Home can fill by itself on TV (your library is on My List; there are no downloads). */
private val TV_KINDS = setOf(
    HomeRows.Kind.UP_NEXT, HomeRows.Kind.BECAUSE, HomeRows.Kind.LATEST, HomeRows.Kind.CATALOG, HomeRows.Kind.GENRE, HomeRows.Kind.ANIME,
)

/**
 * Home, laid out like Crunchyroll's TV app: the top half is a large header for one title (its
 * backdrop, name, facts and summary), and rows of cards fill the bottom. The header first shows a
 * featured title with Play and My List; once you move into the rows it follows the card in focus.
 * The row in use always sits in the same place, just under the header, with its name above it.
 */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TvHome(nav: TvNav) {
    val addons by Core.addons.addons.collectAsState()
    val history by Core.history.entries.collectAsState()
    val rows = remember(addons, HomeRows.version) { HomeRows.forTab(addons, "").filter { it.kind in TV_KINDS } }
    val listState = rememberLazyListState()
    val shownRows = rememberRowsAhead(rememberShownRows(rows, ""), listState)
    val continueList = remember(history) { Core.history.continueWatching().take(20) }

    var featured by remember { mutableStateOf<Spot?>(null) }
    var focusedCard by remember { mutableStateOf<Spot?>(null) }
    val spot = focusedCard ?: featured
    // The header's backdrop and summary need the title's details; wait until focus settles.
    var meta by remember { mutableStateOf<MetaDetail?>(null) }
    LaunchedEffect(spot?.type, spot?.id) {
        val s = spot ?: return@LaunchedEffect
        if (meta?.id != s.id) meta = MetaCache.get(s.type, s.id)
        delay(300)
        meta = runCatching { MetaCache.load(s.type, s.id) }.getOrNull() ?: meta
    }
    val shown = meta?.takeIf { it.id == spot?.id }
    // Nothing to browse without an addon that has catalogs: the header says so instead.
    val nothing = addons.none { it.catalogs.isNotEmpty() }
    val none = if (nothing) rememberNoAddons() else null
    val playFocus = remember { FocusRequester() }

    Box(Modifier.fillMaxSize()) {
        Backdrop(shown?.background ?: shown?.poster, Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize()) {
            // The header.
            Column(Modifier.fillMaxWidth().height(HEADER).padding(start = 48.dp, top = 24.dp, end = 48.dp)) {
                if (spot != null) {
                    TitleArt(shown?.logo, spot.name, logoHeight = 72.dp, textSize = 36.sp, width = 620.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        spot.caption ?: factsLine(shown?.releaseInfo, shown?.imdbRating?.let { "★ $it" }, if (spot.type == "movie") "Movie" else "Series", shown?.genres?.take(3)?.joinToString(", ")),
                        color = Color(0xFFCFD2D9), fontSize = 15.sp, maxLines = 1,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(shown?.description.orEmpty(), color = Muted, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(620.dp))
                    // Play, My List and Details for the title shown (Crunchyroll's "Start watching" banner):
                    // the featured one, or the card you were on (press Up from the rows to get here).
                    Spacer(Modifier.height(14.dp))
                    FeaturedButtons(spot, shown, nav, playFocus)
                } else if (nothing) {
                    if (none == null) Row(Modifier.padding(top = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), color = Accent); Spacer(Modifier.width(12.dp)); Text("Setting up…", color = Muted, fontSize = 16.sp)
                    } else {
                        EmptyNote(none.head, none.body, Modifier.width(620.dp))
                        Spacer(Modifier.height(18.dp))
                        if (none.button != null) TvButton(none.button, Modifier.focusRequester(playFocus), primary = true, onClick = none.act)
                    }
                }
            }
            // The rows.
            val lead = rowLead()
            val outer = LocalBringIntoViewSpec.current
            var inRows by remember { mutableStateOf(false) }
            if (!inRows) KeepTop(listState, continueList.isEmpty(), shownRows)
            CompositionLocalProvider(LocalBringIntoViewSpec provides PinnedScroll(lead)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().onFocusChanged { inRows = it.hasFocus },
                    contentPadding = PaddingValues(bottom = 200.dp),
                    verticalArrangement = Arrangement.spacedBy(26.dp),
                ) {
                    if (continueList.isNotEmpty()) item(key = "continue") {
                        app.kinostash.android.data.FirstSight()
                        CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                            ContinueRow(continueList, nav) { focusedCard = it }
                        }
                    }
                    items(shownRows, key = { it.key }) { row ->
                        CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                            CatalogRow(row, nav, onFirst = { if (featured == null) featured = it }) { focusedCard = it }
                        }
                    }
                }
            }
        }
    }
    // Until there's something to play, focus is on the button that helps.
    LaunchedEffect(none?.button, app.kinostash.android.ui.ProfileGate.show) {
        if (none?.button != null && spot == null && !nav.startFocusDone && !app.kinostash.android.ui.ProfileGate.show) { delay(100); runCatching { playFocus.requestFocus() } }
    }
    // When the app opens, focus starts on Play.
    LaunchedEffect(featured != null, app.kinostash.android.ui.ProfileGate.show) {
        // Not while "Who's watching?" is up: focus goes to Play once someone's picked.
        if (featured != null && !nav.startFocusDone && !app.kinostash.android.ui.ProfileGate.show) { nav.startFocusDone = true; delay(100); runCatching { playFocus.requestFocus() } }
    }
}

private val HEADER = 262.dp

@Composable
private fun FeaturedButtons(s: Spot, meta: MetaDetail?, nav: TvNav, playFocus: FocusRequester) {
    val library by Core.library.items.collectAsState()
    val inList = library.any { it.id == s.id }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TvButton(
            if (busy) "Finding a stream…" else if (s.type == "movie") "Play" else "Start watching",
            Modifier.focusRequester(playFocus), icon = Icons.Outlined.PlayArrow, primary = true,
        ) {
            if (busy) return@TvButton
            // Series: the page, where the episode to continue from is picked. Movies play at once.
            if (s.type != "movie" || meta == null) { nav.open(TitleRef(s.type, s.id, s.name, s.poster)); return@TvButton }
            busy = true
            scope.launch { TitleActions.playBestOrSay(meta, null); busy = false }
        }
        TvButton(if (inList) "In My List" else "My List", icon = if (inList) Icons.Outlined.Check else Icons.Outlined.Add) {
            toggleMyList(s.type, s.id, s.name, s.poster)
        }
        TvButton("Details", icon = Icons.Outlined.Info) { nav.open(TitleRef(s.type, s.id, s.name, s.poster)) }
    }
}

/** This many rows, from the one in use on, are fetched, though only one fits on the screen: Down has somewhere to go then. */
private const val AHEAD = 6
/** A row that takes longer than this steps aside until it's there. */
private const val PATIENCE_MS = 2_500L

/**
 * Fetches the rows you'll come to next, and leaves out those that take long (an addon that's asleep
 * or gone) until they've come: with a remote you can't get past a row that has nothing to stand on.
 */
@Composable
private fun rememberRowsAhead(rows: List<HomeRows.Row>, list: LazyListState): List<HomeRows.Row> {
    val late = remember { mutableStateListOf<String>() }
    val since = remember { HashMap<String, Long>() }
    val first by remember(list) { derivedStateOf { list.layoutInfo.visibleItemsInfo.firstOrNull()?.key } }
    LaunchedEffect(rows, first, HomeRows.refreshTick) {
        val at = rows.indexOfFirst { it.key == first }.coerceAtLeast(0)
        rows.forEachIndexed { i, row ->
            if (i in at until at + AHEAD || row.key in late) launch {
                val waiting = if (row.key in late || HomeRows.initial(row) != null || HomeRows.lastKnown(row) != null) null else launch {
                    val now = android.os.SystemClock.elapsedRealtime()
                    delay(PATIENCE_MS - (now - since.getOrPut(row.key) { now }))
                    late += row.key
                }
                val content = HomeRows.load(row)
                waiting?.cancel()
                since -= row.key; late -= row.key
                if (content.items.isEmpty()) HomeRows.markEmpty("", row)
            }
        }
    }
    return rows.filter { it.key !in late }
}

/** Add to or remove from your library (synced with Stremio when signed in). */
fun toggleMyList(type: String, id: String, name: String, poster: String?) {
    if (Core.library.contains(id)) { Core.library.remove(id); Core.platform.toast("Removed from My List") }
    else { Core.library.add(LibraryItem(id, type, name, poster, System.currentTimeMillis())); Core.platform.toast("Added to My List") }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ContinueRow(list: List<WatchEntry>, nav: TvNav, onFocus: (Spot?) -> Unit) {
    val scope = rememberCoroutineScope()
    val lead = with(LocalDensity.current) { 48.dp.toPx() }
    Column {
        RowTitle("Continue watching", Modifier.padding(start = 48.dp))
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll(lead)) {
            LazyRow(state = app.kinostash.android.ui.rememberRowState(inSight = 5), contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                items(list, key = { it.metaId }) { e ->
                    val meta = remember(e.metaId) { MetaCache.get(e.type, e.metaId) }
                    val image = meta?.videos?.find { it.id == e.videoId }?.thumbnail ?: meta?.background ?: e.poster
                    LaunchedEffect(e.metaId) { MetaCache.prefetch(e.type, e.metaId) }
                    WideCard(
                        e.name, image,
                        caption = listOfNotNull(e.label?.substringBefore(" · "), timeLeft(e.positionMs, e.durationMs)).joinToString(" · "),
                        progress = e.progress,
                        onFocus = { f -> if (f) onFocus(Spot(e.type, e.metaId, e.name, e.poster, listOfNotNull(e.label, timeLeft(e.positionMs, e.durationMs)).joinToString("  ·  "))) },
                        // Long press: the title's page instead of carrying on.
                        onLongClick = { nav.open(TitleRef(e.type, e.metaId, e.name, e.poster)) },
                    ) {
                        // Carry on where you stopped, as Crunchyroll does.
                        scope.launch {
                            val m = runCatching { MetaCache.soon(e.type, e.metaId) }.getOrNull()
                            if (m == null) { Core.platform.toast("Couldn't load this title"); return@launch }
                            TitleActions.playBestOrSay(m, m.videos.find { it.id == e.videoId })
                        }
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun CatalogRow(row: HomeRows.Row, nav: TvNav, onFirst: (Spot) -> Unit, onFocus: (Spot?) -> Unit) {
    val content = rememberRowContent(row, "")
    if (content != null && content.items.isEmpty()) { // empty or failed: left out from now on (as on the phone)
        SideEffect { HomeRows.markEmpty("", row) }
        return
    }
    if (content == null) {
        // As tall as the row will be, so the ones below stay where they are when it comes.
        Column {
            RowTitle(row.title(""), Modifier.padding(start = 48.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), userScrollEnabled = false) {
                items(7) { PosterPlaceholder(124.dp) }
            }
        }
        return
    }
    SideEffect { HomeRows.markFilled("", row) }
    val items = content.items
    LaunchedEffect(items.first().id) { items.first().let { onFirst(Spot(it.type, it.id, it.name, it.poster)) } }
    val watched by Core.history.watchedIds.collectAsState()
    val lead = with(LocalDensity.current) { 48.dp.toPx() }
    Column {
        RowTitle(content.title ?: row.title(""), Modifier.padding(start = 48.dp))
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll(lead)) {
            LazyRow(state = app.kinostash.android.ui.rememberRowState(inSight = 8), contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                items(items, key = { it.type + it.id }) { it ->
                    PosterCard(
                        it.name, it.poster, width = 124.dp, caption = it.subtitle, watched = it.id in watched,
                        onFocus = { f -> if (f) onFocus(Spot(it.type, it.id, it.name, it.poster)) },
                        onLongClick = { toggleMyList(it.type, it.id, it.name, it.poster) },
                    ) { nav.open(TitleRef(it.type, it.id, it.name, it.poster)) }
                }
            }
        }
    }
}

/** Play the best stream for a title or episode, saying so when there's nothing to play. */
object TitleActions {
    suspend fun playBestOrSay(meta: MetaDetail, video: app.kinostash.android.data.Video?) {
        Core.platform.toast("Finding the best stream…")
        val problem = runCatching { app.kinostash.android.ui.TitleActions.playBest(meta, video) }.getOrElse { "Couldn't load streams" }
        if (problem != null) Core.platform.toast(problem)
    }
}

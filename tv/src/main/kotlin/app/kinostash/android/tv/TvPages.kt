package app.kinostash.android.tv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.SearchTop
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.AskingNote
import app.kinostash.android.ui.KeepTop
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.StreamsNotice
import app.kinostash.android.ui.installFromLink
import app.kinostash.android.ui.rememberLinkSearch
import app.kinostash.android.ui.rememberSearch
import app.kinostash.android.ui.rememberTopResult
import app.kinostash.android.ui.openOwn
import kotlinx.coroutines.delay

/**
 * Search: type with the TV's keyboard (or its voice button); results arrive addon by addon, a row
 * each, under the title most likely meant and the matches from My List. The last results stay while
 * you type on. The keyboard's Search key goes to the first result.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun TvSearch(nav: TvNav) {
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim().takeIf { it.length >= 2 }.orEmpty()
    val recent by Core.searches.items.collectAsState()
    val library by Core.library.items.collectAsState()
    val online by Connectivity.online.collectAsState()
    // Done typing (Search on the keyboard, a recent search, "Try again"): focus goes to the first result once it's in.
    val keeper = remember { FocusKeeper() }
    var typing by remember { mutableStateOf(true) }
    val list = rememberLazyListState()
    val pause = if (typing) 450L else 0L // pauses are long with a remote
    // A link (sent from the phone's keyboard, say) brings up its title; words are searched for.
    val link = rememberLinkSearch(q, pause) { typing = false; query = it }
    val words = if (link == null) q else ""
    val search = rememberSearch(words, pauseMs = pause)
    val likely = rememberTopResult(words, search.results, search.searching)
    val top = link?.top ?: likely
    val mine = remember(words, library) { SearchTop.libraryMatches(words, library).take(12) }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(q) { list.scrollToItem(0) }
    KeepTop(list, q, top, mine, search.results.firstOrNull()?.key)
    LaunchedEffect(q, search.searching) {
        if (q.isEmpty() || search.searching) return@LaunchedEffect
        delay(2_500) // remember searches people actually looked at
        Core.searches.addTyped(q)
    }
    LaunchedEffect(Unit) { Core.addons.warmSearch() }
    val open: (TitleRef) -> Unit = { t ->
        if (q.isNotEmpty()) Core.searches.addOpened(q, t.name.orEmpty())
        val linked = link?.found?.takeIf { it.item.id == t.id }
        nav.open(t.copy(videoId = linked?.videoId))
        openOwn(linked)
    }
    Column(Modifier.fillMaxSize().padding(top = 36.dp)) {
        OutlinedTextField(
            query, { query = it; typing = true },
            // Down goes to the first result (not the one that happens to be under the middle of the box).
            modifier = Modifier.padding(horizontal = 48.dp).width(640.dp).remoteKeys().focusProperties { down = keeper.rows },
            singleLine = true,
            placeholder = { Text("Search movies, series and anime", color = Muted) },
            leadingIcon = { Icon(Icons.Outlined.Search, null, tint = Muted) },
            trailingIcon = if (search.searching && search.results.isNotEmpty()) ({ CircularProgressIndicator(Modifier.size(20.dp), color = Accent, strokeWidth = 2.dp) }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); if (q.isNotEmpty()) { link?.go?.invoke(); Core.searches.add(q); keeper.hold() } }),
            shape = RoundedCornerShape(50),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color.White, unfocusedBorderColor = Color(0x44FFFFFF), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Accent),
        )
        keeper.Place(ready = !search.stale && !top.pending && !(search.searching && search.results.isEmpty()))
        Spacer(Modifier.height(20.dp))
        val lead = rowLead()
        val outer = LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides PinnedScroll(lead)) {
            LazyColumn(
                Modifier.fillMaxSize().then(keeper.list), list,
                contentPadding = PaddingValues(bottom = 160.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                if (q.isEmpty()) {
                    if (recent.isNotEmpty()) item(key = "recent") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                            Column {
                                RowTitle("Recent searches", Modifier.padding(start = 48.dp))
                                LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(recent.take(12)) { r -> TvButton(r, icon = Icons.Outlined.History) { keeper.hold(); Core.searches.add(r); typing = false; query = r } }
                                }
                            }
                        }
                    }
                    return@LazyColumn
                }
                val best = top.title
                val firstRow = listOfNotNull(best?.let { TitleRef(it.type, it.id, it.name, it.poster) to listOfNotNull(it.releaseInfo, if (it.type == "movie") "Movie" else "Series").joinToString(" · ") }) +
                    mine.filter { it.id != best?.id }.map { TitleRef(it.type, it.id, it.name, it.poster) to "In My List" }
                if (firstRow.isNotEmpty() || top.pending) item(key = "top") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                        PosterRow(
                            if (best == null && !top.pending) "In My List" else if (firstRow.size > 1) "Top results" else "Top result",
                            firstRow, nav, pending = top.pending, onOpen = open,
                        )
                    }
                }
                val name = link?.name
                if (name != null) item(key = "link-name") {
                    Column(Modifier.padding(start = 48.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        EmptyNote("“$name”", "That's what this link says the title is called.")
                        TvButton("Search for it", primary = true) { keeper.hold(); link.go() }
                    }
                }
                if (link?.looking == true) item(key = "link-asking") { AskingNote(Modifier.padding(horizontal = 48.dp)) }
                val none = link?.none
                if (none != null) item(key = "link-none") {
                    val (head, body) = StreamsNotice.noTitle(none, online)
                    Column(Modifier.padding(start = 48.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        EmptyNote(head, body)
                        if (link.addon != null) TvButton("Add it", primary = true) { installFromLink(link.addon); query = "" }
                        else if (none.passing) TvButton("Try again", primary = true) { keeper.hold(); link.again() }
                    }
                }
                if (link == null && search.results.isEmpty()) {
                    if (search.searching) item(key = "wait") {
                        Row(Modifier.padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(color = Accent, modifier = Modifier.width(22.dp).height(22.dp)); Spacer(Modifier.width(12.dp)); Text("Searching…", color = Muted)
                        }
                    } else item(key = "none") {
                        val (head, body) = StreamsNotice.nothingFound(q, search.failed, online, Core.addons.canSearch(null))
                        Column(Modifier.padding(start = 48.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            EmptyNote(head, body)
                            if (search.failed.isNotEmpty() && online) TvButton("Try again", primary = true) { keeper.hold(); search.again() }
                        }
                    }
                }
                items(search.results, key = { it.key }) { section ->
                    CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                        PosterRow(section.title, section.items.map { TitleRef(it.type, it.id, it.name, it.poster) to it.releaseInfo }, nav, onOpen = open)
                    }
                }
                val missing = StreamsNotice.someMissing(search.failed)
                if (missing != null && search.results.isNotEmpty()) item(key = "missing") {
                    Column(Modifier.padding(start = 48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(missing, color = Muted, fontSize = 15.sp)
                        TvButton("Try again") { keeper.hold(); search.again() }
                    }
                }
            }
        }
    }
}

/** A titled row of posters. While [pending], the first one's place is kept: it's still being decided. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun PosterRow(title: String, items: List<Pair<TitleRef, String?>>, nav: TvNav, pending: Boolean = false, onOpen: (TitleRef) -> Unit = nav::open) {
    val watched by Core.history.watchedIds.collectAsState()
    val lead = with(LocalDensity.current) { 48.dp.toPx() }
    val row = rememberLazyListState()
    KeepTop(row, items, pending)
    Column {
        RowTitle(title, Modifier.padding(start = 48.dp))
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll(lead)) {
            LazyRow(state = row, contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                if (pending) item(key = "pending") { Box(Modifier.width(124.dp).aspectRatio(2f / 3f).background(CardBg, RoundedCornerShape(10.dp))) }
                items(items, key = { it.first.type + it.first.id }) { (t, caption) ->
                    PosterCard(
                        t.name.orEmpty(), t.poster, width = 124.dp, caption = caption, watched = t.id in watched,
                        onLongClick = { toggleMyList(t.type, t.id, t.name.orEmpty(), t.poster) },
                    ) { onOpen(t) }
                }
            }
        }
    }
}

/**
 * My List (Crunchyroll's "My Lists"): your watchlist (the library, shared with Stremio when signed
 * in) and your history, as poster grids.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvMyList(nav: TvNav) {
    var tab by rememberSaveable { mutableStateOf(0) }
    val library by Core.library.items.collectAsState()
    val history by Core.history.entries.collectAsState()
    val watched by Core.history.watchedIds.collectAsState()
    Column(Modifier.fillMaxSize().padding(top = 36.dp, start = 48.dp, end = 48.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PageTitle("My List", Modifier.padding(end = 20.dp))
            listOf("Watchlist", "History").forEachIndexed { i, label -> TabChip(label, i == tab) { tab = i } }
        }
        Spacer(Modifier.height(24.dp))
        val cards: List<Pair<TitleRef, String?>> = if (tab == 0) {
            library.sortedByDescending { it.addedAt }.map { TitleRef(it.type, it.id, it.name, it.poster) to if (it.type == "movie") "Movie" else "Series" }
        } else {
            history.filterNot { it.upNext }.sortedByDescending { it.updatedAt }.distinctBy { it.metaId }.map { e ->
                TitleRef(e.type, e.metaId, e.name, e.poster) to (if (e.over) e.label ?: "Watched" else listOfNotNull(e.label?.substringBefore(" · "), timeLeft(e.positionMs, e.durationMs)).joinToString(" · "))
            }
        }
        if (cards.isEmpty()) {
            EmptyNote(
                if (tab == 0) "Your watchlist is empty" else "Nothing watched yet",
                if (tab == 0) "Hold OK on any poster to add it, or sign in to Stremio in Settings to bring your library." else "What you watch shows up here.",
            )
            return@Column
        }
        LazyVerticalGrid(
            GridCells.Adaptive(132.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            items(cards, key = { it.first.type + it.first.id }) { (t, caption) ->
                PosterCard(
                    t.name.orEmpty(), t.poster, width = 132.dp, caption = caption, watched = t.id in watched,
                    onLongClick = if (tab == 0) ({ toggleMyList(t.type, t.id, t.name.orEmpty(), t.poster) }) else null,
                ) { nav.open(t) }
            }
        }
    }
}

/** A tab you choose by moving onto it. */
@Composable
fun TabChip(label: String, selected: Boolean, onSelect: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onSelect() }
    Box(
        Modifier.background(if (focused) Color.White else if (selected) Color(0x33FFFFFF) else Color.Transparent, RoundedCornerShape(50))
            .clickable(interactionSource = source, indication = null, onClick = onSelect)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (focused) Color(0xFF111111) else if (selected) Color.White else Muted, fontSize = 16.sp)
    }
}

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.AddonRepository
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Muted
import kotlinx.coroutines.delay

/** Search: type with the TV's keyboard (or its voice button); results arrive addon by addon, a row each. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun TvSearch(nav: TvNav) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<AddonRepository.SearchSection>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val recent by Core.searches.items.collectAsState()
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) { results = emptyList(); searching = false; return@LaunchedEffect }
        Core.addons.cachedSearch(q)?.let { results = it }
        delay(450) // wait for typing to pause
        searching = true
        Core.addons.searchFlow(q).collect { p ->
            results = p.items.filter { it.items.isNotEmpty() }
            searching = !p.complete
        }
        Core.searches.add(q)
    }
    LaunchedEffect(Unit) { Core.addons.warmSearch() }
    Column(Modifier.fillMaxSize().padding(top = 36.dp)) {
        OutlinedTextField(
            query, { query = it },
            modifier = Modifier.padding(horizontal = 48.dp).width(640.dp),
            singleLine = true,
            placeholder = { Text("Search movies, series and anime", color = Muted) },
            leadingIcon = { Icon(Icons.Outlined.Search, null, tint = Muted) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { }),
            shape = RoundedCornerShape(50),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color.White, unfocusedBorderColor = Color(0x44FFFFFF), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Accent),
        )
        Spacer(Modifier.height(20.dp))
        val lead = with(LocalDensity.current) { 8.dp.toPx() }
        val outer = LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides PinnedScroll(lead)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 160.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                if (query.trim().length < 2) {
                    if (recent.isNotEmpty()) item(key = "recent") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                            Column {
                                RowTitle("Recent searches", Modifier.padding(start = 48.dp))
                                LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(recent.take(12)) { q -> TvButton(q, icon = Icons.Outlined.History) { query = q } }
                                }
                            }
                        }
                    }
                } else {
                    if (searching && results.isEmpty()) item(key = "wait") {
                        Row(Modifier.padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(color = Accent, modifier = Modifier.width(22.dp).height(22.dp)); Spacer(Modifier.width(12.dp)); Text("Searching…", color = Muted)
                        }
                    }
                    if (!searching && results.isEmpty()) item(key = "none") { EmptyNote("Nothing found for \"${query.trim()}\"", "Try another spelling, or the original title.", Modifier.padding(start = 48.dp)) }
                    items(results, key = { it.key }) { section ->
                        CompositionLocalProvider(LocalBringIntoViewSpec provides outer) {
                            PosterRow(section.title, section.items.map { TitleRef(it.type, it.id, it.name, it.poster) to it.releaseInfo }, nav)
                        }
                    }
                }
            }
        }
    }
}

/** A titled row of posters. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun PosterRow(title: String, items: List<Pair<TitleRef, String?>>, nav: TvNav) {
    val watched by Core.history.watchedIds.collectAsState()
    val lead = with(LocalDensity.current) { 48.dp.toPx() }
    Column {
        RowTitle(title, Modifier.padding(start = 48.dp))
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll(lead)) {
            LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                items(items, key = { it.first.type + it.first.id }) { (t, caption) ->
                    PosterCard(
                        t.name.orEmpty(), t.poster, width = 124.dp, caption = caption, watched = t.id in watched,
                        onLongClick = { toggleMyList(t.type, t.id, t.name.orEmpty(), t.poster) },
                    ) { nav.open(t) }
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
            library.sortedByDescending { it.addedAt }.map { TitleRef(it.type, it.id, it.name, it.poster) to app.kinostash.android.ui.HomeRows.typeLabel(it.type) }
        } else {
            history.sortedByDescending { it.updatedAt }.distinctBy { it.metaId }.map { e ->
                TitleRef(e.type, e.metaId, e.name, e.poster) to (if (e.finished) e.label ?: "Watched" else listOfNotNull(e.label?.substringBefore(" · "), timeLeft(e.positionMs, e.durationMs)).joinToString(" · "))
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

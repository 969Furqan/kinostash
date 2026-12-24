package app.kinostash.android.ui

import androidx.compose.material.icons.outlined.Casino
import androidx.compose.foundation.layout.FlowRow
import app.kinostash.android.Core
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AddonRepository
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.TitleFinder
import kotlinx.coroutines.delay

/**
 * Home: search bar, All / Movies / Series tabs (pinned while scrolling), then catalog rows and
 * "Continue watching" for the selected type, or search results while searching.
 */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (type: String, id: String) -> Unit, onLinked: (TitleFinder.Title) -> Unit = { onOpen(it.item.type, it.item.id) }, onCatalog: (catalogKey: String, genre: String?) -> Unit = { _, _ -> }, onOpenDownloads: () -> Unit = {}) {
    val together = rememberTogetherRow()
    val addons by Core.addons.addons.collectAsState()
    // Only the parts Home shows: not every download progress tick or resume-point save.
    val downloadedIds by rememberDownloadedMetaIds()
    val watchedIds by Core.history.watchedIds.collectAsState()
    val libraryItems by Core.library.items.collectAsState()
    val recentSearches by Core.searches.items.collectAsState()
    val tab = HomeTabs.current
    val rows = remember(addons, tab, HomeRows.version) { HomeRows.forTab(addons, tab) }
    val shownRows = rememberShownRows(rows, tab)
    val continueWatching by Core.history.entries.collectDerived(tab) { HomeTabs.continueWatching(Core.history.continueWatching(), tab) }
    val genreSource = remember(addons, tab) { HomeTabs.genreCatalog(addons, tab) }
    var query by rememberSaveable { mutableStateOf("") }
    val searchBox = remember { FocusRequester() }
    LaunchedEffect(PendingSearch.query) {
        val asked = PendingSearch.query ?: return@LaunchedEffect
        PendingSearch.query = null
        HomeTabs.current = "" // it may be for a movie as well as a series
        query = asked
        if (asked.isEmpty()) runCatching { searchBox.requestFocus() }
    }
    // A pasted link brings up its title; words are searched for.
    val link = rememberLinkSearch(query, pauseMs = 400) { query = it }
    val words = if (link == null) query else ""
    val searchType = HomeTabs.searchType(tab)
    val search = rememberSearch(words, searchType, pauseMs = 150)
    var menuFor by remember { mutableStateOf<MetaPreview?>(null) }
    var dismissCw by remember { mutableStateOf<app.kinostash.android.data.WatchEntry?>(null) }
    val focus = LocalFocusManager.current
    // Each tab keeps its own scroll position.
    val listStates = HomeTabs.TABS.associate { (t, _) -> t to rememberLazyListState() }
    // Search results have their own, so clearing the search shows Home where it was.
    val searchList = rememberLazyListState()

    LaunchedEffect(query, search.searching) {
        if (query.isBlank() || search.searching) return@LaunchedEffect
        delay(2_500) // remember searches people actually looked at
        Core.searches.addTyped(query)
    }
    val online by app.kinostash.android.data.Connectivity.online.collectAsState()
    PlatformBackHandler(enabled = query.isNotEmpty()) { focus.clearFocus(); query = "" }
    LaunchedEffect(Unit) { runCatching { Core.upcoming.refresh() } } // for "New episodes"
    LaunchedEffect(Unit) { runCatching { app.kinostash.android.data.AnimeIds.ensure() } } // for the Anime tab
    val upcoming = if (tab == HomeTabs.UPCOMING) rememberUpcoming() else null
    val releases by Core.upcoming.releases.collectAsState()
    val upcomingEpisodes = remember(releases) { UpcomingMovies.libraryEpisodes() }
    val mine = remember(words, tab, libraryItems) {
        app.kinostash.android.data.SearchTop.libraryMatches(words, libraryItems) { HomeTabs.accepts(tab, it.type, it.id) }
    }
    val suggestions = remember(words, recentSearches) { app.kinostash.android.data.SearchTop.recentMatches(words, recentSearches) }
    val best = rememberTopResult(words.trim(), search.results, search.searching, searchType)
    val top = link?.top ?: best
    // Opening something from a search keeps the search, however soon it's opened.
    val open: (String, String, String) -> Unit = { type, id, name ->
        if (query.isNotBlank()) Core.searches.addOpened(query, name)
        val linked = link?.found?.takeIf { it.item.id == id }
        if (linked != null) { onLinked(linked); openOwn(linked) } else onOpen(type, id)
    }
    val poster: @Composable (MetaPreview) -> Unit = { m ->
        Poster(
            m.poster, m.name, m.releaseInfo, rating = m.imdbRating,
            downloaded = m.id in downloadedIds,
            watched = m.type == "movie" && m.id in watchedIds,
            onLongClick = { menuFor = m },
        onPress = { MetaCache.prefetch(m.type, m.id) },
        ) { open(m.type, m.id, m.name) }
    }

    val listState = if (query.isBlank()) listStates.getValue(tab) else searchList
    if (query.isBlank()) FetchRowsAhead(shownRows, tab, listState)
    val scope = rememberCoroutineScope()
    // A new search starts at the top of the list. (Coming back to one doesn't: it's the same search.)
    var listFor by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query, tab) {
        val now = if (query.isBlank()) "" else "$tab|${query.trim()}"
        if (now != listFor && now.isNotEmpty()) searchList.scrollToItem(0)
        listFor = now
    }
    // The top result and your own titles come in above results already showing: keep them in view.
    KeepTop(searchList, suggestions, top, mine, search.results.firstOrNull()?.key)
    KeepPlace(searchList, above = listOf(suggestions.isNotEmpty(), top.title != null || top.pending, mine.isNotEmpty(), mine.isNotEmpty()).count { it })

    Column(Modifier.fillMaxSize()) {
    // Search and tabs stay pinned at the top, however far down the list is scrolled.
    Column(Modifier.fillMaxWidth().background(Bg)) {
        OfflineBanner(onOpenDownloads)
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(16.dp, 10.dp, 16.dp, 2.dp).focusRequester(searchBox)
                .onFocusChanged { if (it.isFocused) Core.addons.warmSearch() },
            placeholder = {
                // Too long for a narrow screen with large text: just "Search" rather than a cut-off hint.
                var short by remember(tab) { mutableStateOf(false) }
                Text(
                    if (short) "Search" else HomeTabs.searchHint(tab), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (it.hasVisualOverflow) short = true },
                )
            },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Clear, "Clear") } },
            singleLine = true,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focus.clearFocus()
                val linked = link?.title
                if (linked != null) open(linked.type, linked.id, linked.name) else { link?.go?.invoke(); Core.searches.add(query) }
            }),
        )
        // Narrow phones can't fit every tab: the row scrolls, towards whichever end the selected tab is at.
        val tabScroll = rememberScrollState()
        LaunchedEffect(tab) {
            val max = snapshotFlow { tabScroll.maxValue }.first { it != Int.MAX_VALUE } // measured
            val i = HomeTabs.TABS.indexOfFirst { it.first == tab }
            tabScroll.animateScrollTo(if (i >= HomeTabs.TABS.size / 2) max else 0)
        }
        Row(
            Modifier.fillMaxWidth().fadeEnd().horizontalScroll(tabScroll).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeTabs.TABS.forEach { (t, label) ->
                FilterChip(
                    // Tapping the tab you're on goes back to the top.
                    selected = tab == t, onClick = { if (tab == t) scope.launch { listState.animateScrollToItem(0) } else HomeTabs.current = t },
                    label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                )
            }
        }
        // (Its height stays the same, so nothing below it moves when the line comes and goes.)
        Box(Modifier.fillMaxWidth().height(2.dp), contentAlignment = Alignment.BottomCenter) {
            if (query.isNotBlank() && search.searching && search.results.isNotEmpty()) {
                androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = androidx.compose.ui.graphics.Color.Transparent)
            } else if (listState.canScrollBackward) androidx.compose.material3.HorizontalDivider(color = Surface2)
        }
    }
    var refreshing by remember { mutableStateOf(false) }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            scope.launch {
                if (link != null) link.again() else if (query.isNotBlank()) search.again()
                HomeRows.refresh()
                runCatching { Core.upcoming.refresh(force = true) }
                delay(600) // long enough to see that it happened
                refreshing = false
            }
        },
        modifier = Modifier.fillMaxWidth().weight(1f),
    ) {
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        if (query.isBlank()) {
            if (tab != HomeTabs.UPCOMING && addons.isNotEmpty()) item(key = "hero-$tab", contentType = "hero") {
                HomeHero(rememberHeroItems(tab), onOpen, Modifier.padding(top = 6.dp, bottom = 4.dp))
            }
            if (recentSearches.isNotEmpty()) item(key = "recent") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(recentSearches.take(12), key = { it }) { q ->
                        AssistChip(
                            onClick = { query = q }, label = { Text(q) },
                            leadingIcon = { Icon(Icons.Outlined.History, null) },
                            trailingIcon = {
                                Icon(Icons.Outlined.Close, "Remove", modifier = Modifier.clickable { Core.searches.remove(q) })
                            },
                        )
                    }
                }
            }
            genreSource?.let { (ga, c) ->
                item(key = "genres-$tab") {
                    LazyRow(Modifier.padding(top = 4.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(HomeTabs.visibleGenres(c), key = { it }) { g ->
                            // Filled and borderless, so they don't read as more tabs.
                            SuggestionChip(
                                onClick = { onCatalog(catalogLink(HomeTabs.rowKey(ga, c), tab.takeIf { it != HomeTabs.ANIME }.orEmpty()), g) }, label = { Text(g) }, border = null,
                                colors = SuggestionChipDefaults.suggestionChipColors(containerColor = Surface2),
                            )
                        }
                    }
                }
            }
            // Shows you watch with a group: the group's next episode, separate from your own Continue watching.
            if (together.isNotEmpty() && (tab.isEmpty() || tab == "series" || tab == HomeTabs.ANIME)) {
                item(key = "tw-title") { SectionTitle("Watch together") }
                item(key = "tw") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(together, key = { it.groupId + it.show.metaId }) { e -> Poster(e.show.poster, e.show.name, e.subtitle) { onOpen(e.show.metaType, e.show.metaId) } }
                    }
                }
            }
            if (continueWatching.isNotEmpty()) {
                item(key = "cw-title") { SectionTitle("Continue watching") }
                item(key = "cw") {
                    app.kinostash.android.data.FirstSight()
                    LazyRow(state = rememberRowState(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(continueWatching, key = { it.metaId }) { e ->
                            // Removing one slides the rest over instead of jumping.
                            Box(motionItem()) {
                            Poster(e.poster, e.name, listOfNotNull(e.label, timeLeft(e)).joinToString(" · "), progress = e.progress, onLongClick = { dismissCw = e }, onPress = { MetaCache.prefetch(e.type, e.metaId) }) { onOpen(e.type, e.metaId) }
                            }
                        }
                    }
                }
            }
            if (tab == HomeTabs.ANIME && addons.isNotEmpty() && !HomeTabs.hasAnimeCatalogs(addons)) item(key = "anime-prompt") {
                AnimeCatalogPrompt(Modifier.padding(16.dp, 8.dp))
            }
            if (tab != HomeTabs.UPCOMING && addons.none { it.catalogs.isNotEmpty() }) item(key = "no-addons") { NoAddonsNotice() }
            when {
                addons.isEmpty() && tab != HomeTabs.UPCOMING -> {}
                tab == HomeTabs.UPCOMING -> upcomingItems(upcoming, upcomingEpisodes, poster) { onOpen(it.type, it.id) }
                rows.isEmpty() -> item(key = "empty") {
                    Box(Modifier.fillMaxWidth().height(200.dp)) { Message("No rows here. Switch some on in Settings → Home rows.") }
                }
                else -> items(shownRows, key = { it.key }, contentType = { "row" }) { row ->
                    HomeRowView(row, tab, poster, onSeeAll = { onCatalog(catalogLink(HomeTabs.rowKey(row.addon!!, row.catalog!!), row.seeAllFilter(tab)), row.genre) })
                }
            }
        } else {
            val r = search.results
            val searching = search.searching
            val failed = search.failed
            if (suggestions.isNotEmpty()) item(key = "search-suggest") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(suggestions, key = { it }) { q ->
                        AssistChip(onClick = { query = q }, label = { Text(q) }, leadingIcon = { Icon(Icons.Outlined.History, null) })
                    }
                }
            }
            if (top.title != null || top.pending) item(key = "search-top") {
                val m = top.title
                TopResultCard(m, inLibrary = m != null && libraryItems.any { it.id == m.id }, onOpen = { if (m != null) open(m.type, m.id, m.name) })
            }
            if (mine.isNotEmpty()) {
                item(key = "search-mine-title") { SectionTitle("In your library") }
                item(key = "search-mine") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(mine, key = { it.id }) { li ->
                            Poster(li.poster, li.name, if (li.type == "movie") "Movie" else "Series", watched = li.type == "movie" && li.id in watchedIds, onPress = { MetaCache.prefetch(li.type, li.id) }) { open(li.type, li.id, li.name) }
                        }
                    }
                }
            }
            when {
                // A link is for one title: that's all there is, or a word about why there's none.
                link != null -> item(key = "link-none") {
                    if (link.looking) AskingNote(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) else LinkNotice(link, onDone = { query = "" })
                }
                // Searching: rows shaped like the results, so they land in place.
                r.isEmpty() && searching -> items(2, key = { "search-ph-$it" }, contentType = { "row-placeholder" }) {
                    Box(Modifier.padding(16.dp, 12.dp).width(160.dp).height(18.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(Surface2))
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), userScrollEnabled = false) {
                        items(6) { PosterPlaceholder() }
                    }
                }
                r.isEmpty() -> item(key = "no-results") {
                    val (head, body) = StreamsNotice.nothingFound(query.trim(), failed, online, Core.addons.canSearch(searchType))
                    // Found under another tab, perhaps: this one only searches movies, series or anime.
                    val elsewhere = searchType != null && failed.isEmpty() && online
                    EmptyState(if (failed.isEmpty() && online) Icons.Outlined.SearchOff else Icons.Outlined.CloudOff, head, body, action = {
                        if (elsewhere) androidx.compose.material3.OutlinedButton(onClick = { HomeTabs.current = "" }) { Text("Search everything", color = Accent) }
                        else if (failed.isNotEmpty()) androidx.compose.material3.OutlinedButton(onClick = search.again) { Text("Try again", color = Accent) }
                    })
                }
                else -> {
                    items(r, key = { it.key }) { section ->
                        SectionTitle(section.title)
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(section.items, key = { it.type + it.id }) { m -> poster(m) }
                        }
                    }
                    StreamsNotice.someMissing(failed)?.let { note ->
                        item(key = "search-missing") {
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(note, fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                                TextButton(onClick = search.again) { Text("Try again", color = Accent, maxLines = 1) }
                            }
                        }
                    }
                }
            }
        }
    }
    }
    }
    menuFor?.let { m -> TitleMenu(m.type, m.id, m.name, m.poster) { menuFor = null } }
    dismissCw?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { dismissCw = null },
            title = { Text(e.name) },
            text = { Text("Remove it from Continue watching? Episodes you've watched stay marked as watched.") },
            confirmButton = { TextButton(onClick = { ContinueUndo.dismiss(e); dismissCw = null }) { Text("Remove", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            dismissButton = { TextButton(onClick = { dismissCw = null; onOpen(e.type, e.metaId) }) { Text("Open", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
}

/** The title a search most likely meant, big enough to open or save in one tap. Its frame alone while [m] is being worked out. */
@Composable
private fun TopResultCard(m: MetaPreview?, inLibrary: Boolean, onOpen: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Top result", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Muted, modifier = Modifier.padding(bottom = 8.dp))
        Row(
            Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(Surface1).clickable(enabled = m != null, onClick = onOpen).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(72.dp).height(108.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).background(Surface2)) {
                if (m != null) coil3.compose.AsyncImage(m.poster, m.name, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (m != null) Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(m.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val facts = listOfNotNull(
                    m.releaseInfo?.takeIf { it.isNotBlank() },
                    if (m.anime) "Anime" else if (m.type == "movie") "Movie" else "Series",
                    m.imdbRating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" },
                )
                Text(facts.joinToString(" · "), fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    androidx.compose.material3.Button(
                        onClick = onOpen,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent, contentColor = androidx.compose.ui.graphics.Color(0xFF1C1300)),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    ) { Text("Open", fontWeight = FontWeight.Bold) }
                    androidx.compose.material3.OutlinedButton(
                        onClick = {
                            if (inLibrary) LibraryUndo.remove(m.id)
                            else Core.library.add(app.kinostash.android.data.LibraryItem(m.id, m.type, m.name, m.poster, System.currentTimeMillis()))
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(if (inLibrary) Icons.Outlined.Check else Icons.Outlined.Add, null, Modifier.height(18.dp))
                        Text(if (inLibrary) "In library" else "Library", Modifier.padding(start = 4.dp))
                    }
                }
            }
        }
    }
}

/** A catalog to open full screen, with what to filter it by ("anime", or a tab that leaves anime out). */
fun catalogLink(rowKey: String, filter: String) = if (filter.isEmpty()) rowKey else "$rowKey#$filter"

/** The Upcoming tab: your series' next episodes, then unreleased movies month by month. */
private fun androidx.compose.foundation.lazy.LazyListScope.upcomingItems(
    result: UpcomingMovies.Result?, episodes: List<HomeRows.Item>, poster: @Composable (MetaPreview) -> Unit, onOpen: (HomeRows.Item) -> Unit,
) {
    if (episodes.isNotEmpty()) {
        item(key = "up-lib-title") { SectionTitle("Coming up in your library") }
        item(key = "up-lib") {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(episodes, key = { it.id }) { e -> Poster(e.poster, e.name, e.subtitle) { onOpen(e) } }
            }
        }
    }
    when {
        result == null -> item { Box(Modifier.fillMaxWidth().height(300.dp)) { Loading() } }
        result.movies.isEmpty() -> item { Box(Modifier.fillMaxWidth().height(200.dp)) { Message("No upcoming movies found.") } }
        else -> {
            UpcomingMovies.byMonth(result.movies).forEach { (month, list) ->
                item(key = "up-$month-title") { SectionTitle(month) }
                item(key = "up-$month") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(list, key = { it.id }) { m -> poster(m) }
                    }
                }
            }
            if (result.fromTmdb) item(key = "tmdb") { Text(TMDB_NOTICE, color = Muted, fontSize = 11.sp, modifier = Modifier.padding(16.dp, 16.dp)) }
        }
    }
}

@Composable
private fun HomeRowView(row: HomeRows.Row, tab: String, poster: @Composable (MetaPreview) -> Unit, onSeeAll: () -> Unit) {
    val content = rememberRowContent(row, tab)
    if (content != null && content.items.isEmpty()) { // empty or failed: hide the row, and leave it out from now on
        androidx.compose.runtime.SideEffect { HomeRows.markEmpty(tab, row) }
        return
    }
    if (content != null) androidx.compose.runtime.SideEffect { HomeRows.markFilled(tab, row) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(content?.title ?: row.title(tab), Modifier.weight(1f))
        if (row.browsable) TextButton(onClick = onSeeAll) { Text("See all", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (content == null) {
        // Same height as the loaded row, so nothing below moves when it arrives.
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), userScrollEnabled = false) {
            items(6) { PosterPlaceholder() }
        }
        return
    }
    LazyRow(state = rememberRowState(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(content.items, key = { it.type + it.id }, contentType = { "poster" }) { m ->
            poster(m.preview())
        }
    }
}

/** A catalog as an endless grid, optionally filtered to a genre ("See all" and genre chips on Home). */
@Composable
fun CatalogScreen(catalogLink: String, genre: String?, onBack: () -> Unit, onOpen: (type: String, id: String) -> Unit) {
    val addons by Core.addons.addons.collectAsState()
    val catalogKey = catalogLink.substringBefore('#')
    val filter = catalogLink.substringAfter('#', "") // "anime", or "movie"/"series" without anime
    val source = remember(addons, catalogKey) { addons.flatMap { a -> a.catalogs.map { a to it } }.firstOrNull { (a, c) -> HomeTabs.rowKey(a, c) == catalogKey } }
    var current by rememberSaveable { mutableStateOf(genre) }
    // Pages already loaded for this catalog and genre come back instantly (going back and forth, or between genres).
    val cacheKey = "$catalogLink|${current.orEmpty()}"
    val cached = remember(cacheKey) { CatalogPages.get(cacheKey) }
    var items by remember(current) { mutableStateOf(cached?.items ?: emptyList()) }
    var fetched by remember(current) { mutableStateOf(cached?.fetched ?: 0) }
    var loading by remember(current) { mutableStateOf(false) }
    var end by remember(current) { mutableStateOf(cached?.end ?: false) }
    var failed by remember(current) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val grid = androidx.compose.runtime.key(current) { rememberLazyGridState() }
    var menuFor by remember { mutableStateOf<MetaPreview?>(null) }
    val downloadedIds by rememberDownloadedMetaIds()
    val watchedIds by Core.history.watchedIds.collectAsState()

    suspend fun more() {
        val (a, c) = source ?: return
        if (loading || end) return
        loading = true
        failed = false
        if (filter == HomeTabs.ANIME) runCatching { app.kinostash.android.data.AnimeIds.ensure() }
        // A filtered page can come back empty while later pages still have matches: try a few.
        for (attempt in 0 until 4) {
            val page = runCatching { AddonClient.catalog(a, c, skip = fetched, genre = current) }
                .getOrElse { failed = true; loading = false; return } // offline or the addon is down: offer Retry
            // Anime addons list each season separately; with IMDb ids several seasons become one title.
            val have = items.mapTo(HashSet(items.size * 2)) { it.id }
            val fresh = page.distinctBy { it.id }.filter { it.id !in have }
            if (fresh.isEmpty()) { end = true; break }
            fetched += page.size
            val kept = fresh.filter { filter.isEmpty() || HomeTabs.accepts(filter, it.type, it.id) || (filter == HomeTabs.ANIME && it.anime) }
            items = items + kept
            if (kept.isNotEmpty()) break
        }
        CatalogPages.put(cacheKey, CatalogPages.Page(items, fetched, end))
        loading = false
    }
    LaunchedEffect(source, current) { if (items.isEmpty()) more() }
    // Keyed on the grid: each genre has its own grid state, and the check must watch the current one.
    // Starts the next page about three rows early, so scrolling rarely reaches the end.
    val nearEnd by remember(grid) { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 18 } == true } }
    LaunchedEffect(nearEnd, items.size) { if (nearEnd) more() }

    // Watched movies can be left out (remembered for every catalog); more pages load to fill in.
    var hideWatched by remember { mutableStateOf(CatalogPrefs.hideWatched) }
    val watchedHere = remember(items, watchedIds) { items.count { it.type == "movie" && it.id in watchedIds } }
    val shownItems = remember(items, watchedIds, hideWatched) { if (hideWatched) items.filterNot { it.type == "movie" && it.id in watchedIds } else items }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            val c = source?.second
            val type = if (filter == HomeTabs.ANIME) "Anime" else c?.let { HomeRows.typeLabel(HomeRows.effectiveType(it)) }.orEmpty()
            Column(Modifier.weight(1f)) {
                Text(
                    current?.let { "$it · $type" } ?: c?.name.orEmpty(),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                source?.let { (a, c2) -> Text(if (current != null) "${c2.name} · ${a.name}" else "$type · ${a.name}", fontSize = 12.sp, color = Muted, maxLines = 1) }
            }
            // A random pick from this list (unwatched, well rated when there's choice).
            var lastPick by remember(current) { mutableStateOf<String?>(null) }
            if (shownItems.size >= 2) IconButton(onClick = {
                app.kinostash.android.data.CatalogPick.pick(shownItems, watchedIds, lastPick)?.let { lastPick = it.id; onOpen(it.type, it.id) }
            }) { Icon(Icons.Outlined.Casino, "Surprise me", tint = Accent) }
            if (watchedHere > 0 || hideWatched) FilterChip(
                selected = hideWatched,
                onClick = { hideWatched = !hideWatched; CatalogPrefs.hideWatched = hideWatched },
                label = { Text(if (hideWatched) "Watched hidden" else "Hide watched ($watchedHere)", fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        source?.let { (_, c) ->
            if (c.genres.isNotEmpty()) {
                // "All" only when the catalog works without a genre.
                val options: List<String?> = (if (c.requiresExtra) emptyList<String?>() else listOf(null)) + HomeTabs.visibleGenres(c)
                val chips = rememberLazyListState(initialFirstVisibleItemIndex = options.indexOf(current).coerceAtLeast(0))
                LazyRow(state = chips, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(options, key = { it ?: "" }) { g ->
                        FilterChip(
                            selected = g == current, onClick = { current = g }, label = { Text(g ?: "All") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                        )
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) {
        LazyVerticalGrid(
            GridCells.Adaptive(108.dp), state = grid, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(shownItems, key = { it.type + it.id }, contentType = { "poster" }) { m ->
                Box(motionItem()) {
                Poster(
                    m.poster, m.name, m.releaseInfo, width = 108.dp, rating = m.imdbRating,
                    downloaded = m.id in downloadedIds,
                    watched = m.type == "movie" && m.id in watchedIds, onLongClick = { menuFor = m },
                    onPress = { MetaCache.prefetch(m.type, m.id) },
                ) { onOpen(m.type, m.id) }
                }
            }
            // First page: a grid of poster-shaped blanks (the real one lands in place); later pages: a spinner.
            if (loading && items.isEmpty()) items(18, contentType = { "placeholder" }) { PosterPlaceholder(108.dp) }
            else if (loading) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(80.dp)) { Loading() } }
            if (failed) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (items.isEmpty()) "Couldn't load this catalog." else "Couldn't load more.", color = Muted)
                    TextButton(onClick = { scope.launch { more() } }) { Text("Retry", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            else if (!loading && shownItems.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().height(200.dp)) { Message(if (items.isEmpty()) "Nothing here." else "You've watched everything loaded here.") }
            }
        }
        // Back to the top, once you're a few screens down.
        val far by remember(grid) { derivedStateOf { grid.firstVisibleItemIndex > 30 } }
        androidx.compose.animation.AnimatedVisibility(
            far, enter = Motion.popIn(), exit = Motion.popOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
        ) {
            androidx.compose.material3.SmallFloatingActionButton(
                onClick = { scope.launch { grid.animateScrollToItem(0) } },
                containerColor = Surface2, contentColor = Accent,
            ) { Icon(Icons.Outlined.KeyboardArrowUp, "Back to top") }
        }
        }
    }
    menuFor?.let { m -> TitleMenu(m.type, m.id, m.name, m.poster) { menuFor = null } }
}

/** Catalog grid options, kept between visits. */
object CatalogPrefs {
    private val prefs by lazy { Core.platform.prefs("catalog") }
    var hideWatched: Boolean
        get() = prefs.getBoolean("hide_watched", false)
        set(v) { prefs.edit().putBoolean("hide_watched", v).apply() }
    /** Leave out episodes you've already watched in "New episodes" and the Calendar. */
    var hideWatchedEpisodes: Boolean
        get() = prefs.getBoolean("hide_watched_episodes", false)
        set(v) { prefs.edit().putBoolean("hide_watched_episodes", v).apply() }
}

/** Loaded catalog pages per catalog + genre, kept for a while so reopening a grid is instant. */
internal object CatalogPages {
    data class Page(val items: List<MetaPreview>, val fetched: Int, val end: Boolean, val at: Long = System.currentTimeMillis())
    private val map = object : LinkedHashMap<String, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Page>?) = size > 12
    }
    fun get(key: String): Page? = synchronized(map) { map[key]?.takeIf { System.currentTimeMillis() - it.at < 30 * 60_000 } }
    fun put(key: String, p: Page) = synchronized(map) { map[key] = p }
}

/** "23m left" / "1h 5m left" for Continue watching, or null without a known length. */
fun timeLeft(e: app.kinostash.android.data.WatchEntry): String? {
    if (e.durationMs <= 60_000 || e.positionMs <= 0) return null
    val min = ((e.durationMs - e.positionMs) / 60_000).toInt().coerceAtLeast(1)
    return if (min >= 60) "${min / 60}h ${min % 60}m left" else "${min}m left"
}

/** Entries for the "Watch together" row (shared with the desktop board). */
@Composable
fun rememberTogetherRow(): List<app.kinostash.android.groups.TogetherRow.Entry> {
    val live by Core.groups.live.collectAsState()
    val groups by Core.groups.groups.collectAsState()
    // Load details of shows not opened yet, so the row can name the exact next episode.
    var loaded by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(live) {
        live.values.flatMap { it.together }.filter { MetaCache.get(it.metaType, it.metaId) == null }.distinctBy { it.metaId }.forEach { t ->
            if (runCatching { MetaCache.load(t.metaType, t.metaId) }.getOrNull() != null) loaded++
        }
    }
    return remember(live, groups, loaded) {
        app.kinostash.android.groups.TogetherRow.entries(live, groups.associate { it.id to it.name }) { t -> MetaCache.get(t.metaType, t.metaId)?.let { TitleActions.aired(it) } }
    }
}

package app.kinostash.android.ui

import app.kinostash.android.Core
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AddonRepository
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.MetaPreview
import kotlinx.coroutines.delay

/**
 * Home: search bar, All / Movies / Series tabs (pinned while scrolling), then catalog rows and
 * "Continue watching" for the selected type, or search results while searching.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(onOpen: (type: String, id: String) -> Unit, onCatalog: (catalogKey: String, genre: String?) -> Unit = { _, _ -> }) {
    val addons by Core.addons.addons.collectAsState()
    val history by Core.history.entries.collectAsState()
    val downloads by app.kinostash.android.downloads.OfflineDownloads.store.items.collectAsState()
    val recentSearches by Core.searches.items.collectAsState()
    val tab = HomeTabs.current
    val rows = remember(addons, tab, HomeRows.version) { HomeRows.forTab(addons, tab) }
    val continueWatching = remember(history, tab) { HomeTabs.continueWatching(Core.history.continueWatching(), tab) }
    val genreSource = remember(addons, tab) { HomeTabs.genreCatalog(addons, tab) }
    var query by rememberSaveable { mutableStateOf(PendingSearch.query.also { PendingSearch.query = null } ?: "") }
    var results by remember { mutableStateOf<List<AddonRepository.SearchSection>?>(emptyList()) }
    var menuFor by remember { mutableStateOf<MetaPreview?>(null) }
    val focus = LocalFocusManager.current
    // Each tab keeps its own scroll position.
    val listStates = HomeTabs.TABS.associate { (t, _) -> t to rememberLazyListState() }

    LaunchedEffect(query, tab) {
        if (query.isBlank()) { results = emptyList(); return@LaunchedEffect }
        delay(450) // debounce typing
        results = null
        results = Core.addons.search(query.trim(), type = tab.ifEmpty { null })
        delay(2_500) // remember searches people actually looked at
        Core.searches.add(query)
    }
    LaunchedEffect(Unit) { runCatching { Core.upcoming.refresh() } } // for "New episodes"
    val poster: @Composable (MetaPreview) -> Unit = { m ->
        Poster(
            m.poster, m.name, m.releaseInfo, rating = m.imdbRating,
            downloaded = downloads.any { it.metaId == m.id && it.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED },
            watched = m.type == "movie" && Core.history.isWatched(m.id),
            onLongClick = { menuFor = m },
        ) { onOpen(m.type, m.id) }
    }

    LazyColumn(Modifier.fillMaxSize(), state = listStates.getValue(tab), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp),
                placeholder = { Text(HomeTabs.searchHint(tab)) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Clear, "Clear") } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); Core.searches.add(query) }),
            )
        }
        stickyHeader(key = "tabs") {
            Row(
                Modifier.fillMaxWidth().background(Bg).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HomeTabs.TABS.forEach { (t, label) ->
                    FilterChip(
                        selected = tab == t, onClick = { HomeTabs.current = t },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                    )
                }
            }
        }
        if (query.isBlank()) {
            if (recentSearches.isNotEmpty()) item {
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
                        items(c.genres, key = { it }) { g ->
                            // Filled and borderless, so they don't read as more tabs.
                            SuggestionChip(
                                onClick = { onCatalog(HomeTabs.rowKey(ga, c), g) }, label = { Text(g) }, border = null,
                                colors = SuggestionChipDefaults.suggestionChipColors(containerColor = Surface2),
                            )
                        }
                    }
                }
            }
            if (continueWatching.isNotEmpty()) {
                item(key = "cw-title") { SectionTitle("Continue watching") }
                item(key = "cw") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(continueWatching, key = { it.metaId }) { e ->
                            Poster(e.poster, e.name, e.label, progress = e.progress) { onOpen(e.type, e.metaId) }
                        }
                    }
                }
            }
            when {
                addons.isEmpty() -> item { Box(Modifier.fillMaxWidth().height(300.dp)) { Loading() } }
                rows.isEmpty() -> item {
                    Box(Modifier.fillMaxWidth().height(200.dp)) { Message("No rows here. Switch some on in Settings → Home rows.") }
                }
                else -> items(rows, key = { it.key }) { row ->
                    HomeRowView(row, tab, poster, onSeeAll = { onCatalog(HomeTabs.rowKey(row.addon!!, row.catalog!!), row.genre) })
                }
            }
        } else {
            val r = results
            when {
                r == null -> item { Box(Modifier.fillMaxWidth().height(300.dp)) { Loading() } }
                r.isEmpty() -> item { Box(Modifier.fillMaxWidth().height(200.dp)) { Message("Nothing found") } }
                else -> items(r, key = { it.key }) { section ->
                    SectionTitle(section.title)
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(section.items, key = { it.type + it.id }) { m -> poster(m) }
                    }
                }
            }
        }
    }
    menuFor?.let { m -> TitleMenu(m.type, m.id, m.name, m.poster) { menuFor = null } }
}

@Composable
private fun HomeRowView(row: HomeRows.Row, tab: String, poster: @Composable (MetaPreview) -> Unit, onSeeAll: () -> Unit) {
    val content = rememberRowContent(row, tab)
    if (content != null && content.items.isEmpty()) return // empty or failed: hide the row
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(content?.title ?: row.title(tab), Modifier.weight(1f))
        if (row.browsable) TextButton(onClick = onSeeAll) { Text("See all", color = Accent) }
    }
    if (content == null) {
        Box(Modifier.fillMaxWidth().height(200.dp)) { Loading() }
        return
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(content.items, key = { it.type + it.id }) { m ->
            poster(m.preview())
        }
    }
}

/** A catalog as an endless grid, optionally filtered to a genre ("See all" and genre chips on Home). */
@Composable
fun CatalogScreen(catalogKey: String, genre: String?, onBack: () -> Unit, onOpen: (type: String, id: String) -> Unit) {
    val addons by Core.addons.addons.collectAsState()
    val source = remember(addons, catalogKey) { addons.flatMap { a -> a.catalogs.map { a to it } }.firstOrNull { (a, c) -> HomeTabs.rowKey(a, c) == catalogKey } }
    var current by rememberSaveable { mutableStateOf(genre) }
    var items by remember(current) { mutableStateOf<List<MetaPreview>>(emptyList()) }
    var loading by remember(current) { mutableStateOf(false) }
    var end by remember(current) { mutableStateOf(false) }
    val grid = androidx.compose.runtime.key(current) { rememberLazyGridState() }
    var menuFor by remember { mutableStateOf<MetaPreview?>(null) }
    val downloads by app.kinostash.android.downloads.OfflineDownloads.store.items.collectAsState()

    suspend fun more() {
        val (a, c) = source ?: return
        if (loading || end) return
        loading = true
        val page = runCatching { AddonClient.catalog(a, c, skip = items.size, genre = current) }.getOrDefault(emptyList())
        val fresh = page.filter { p -> items.none { it.id == p.id } }
        if (fresh.isEmpty()) end = true
        items = items + fresh
        loading = false
    }
    LaunchedEffect(source, current) { more() }
    val nearEnd by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 9 } == true } }
    LaunchedEffect(nearEnd, items.size) { if (nearEnd) more() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            val c = source?.second
            val type = c?.let { HomeRows.typeLabel(HomeRows.effectiveType(it)) }.orEmpty()
            Column(Modifier.weight(1f)) {
                Text(
                    current?.let { "$it · $type" } ?: c?.name.orEmpty(),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                source?.let { (a, c2) -> Text(if (current != null) "${c2.name} · ${a.name}" else "$type · ${a.name}", fontSize = 12.sp, color = Muted, maxLines = 1) }
            }
        }
        source?.let { (_, c) ->
            if (c.genres.isNotEmpty()) {
                // "All" only when the catalog works without a genre.
                val options: List<String?> = (if (c.requiresExtra) emptyList<String?>() else listOf(null)) + c.genres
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
        LazyVerticalGrid(
            GridCells.Adaptive(108.dp), state = grid, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(items, key = { it.type + it.id }) { m ->
                Poster(
                    m.poster, m.name, m.releaseInfo, width = 108.dp, rating = m.imdbRating,
                    downloaded = downloads.any { it.metaId == m.id && it.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED },
                    watched = m.type == "movie" && Core.history.isWatched(m.id), onLongClick = { menuFor = m },
                ) { onOpen(m.type, m.id) }
            }
            if (loading) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(80.dp)) { Loading() } }
            if (!loading && items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(200.dp)) { Message("Nothing here.") } }
        }
    }
    menuFor?.let { m -> TitleMenu(m.type, m.id, m.name, m.poster) { menuFor = null } }
}

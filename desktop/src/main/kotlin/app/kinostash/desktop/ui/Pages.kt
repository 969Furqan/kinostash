package app.kinostash.desktop.ui

import app.kinostash.android.ui.isHeldBack
import app.kinostash.android.ui.motionItem
import app.kinostash.android.downloads.onDisk
import androidx.compose.material.icons.outlined.MoreVert
import app.kinostash.android.ui.capWidth
import androidx.compose.foundation.layout.FlowRow
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.outlined.CheckCircle
import app.kinostash.android.ui.collectDerived
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.Checklist
import app.kinostash.android.Core
import app.kinostash.desktop.DesktopPlatform
import app.kinostash.android.ui.HomeTabs
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.SettingsPage as SettingsSection
import app.kinostash.android.ui.SettingsPageContent
import app.kinostash.android.ui.Surface1
import app.kinostash.android.ui.Surface2
import app.kinostash.android.ui.dayLabel
import coil3.compose.AsyncImage
import java.io.File

// --- Discover ------------------------------------------------------------------------------

/** Browse any addon catalog as a grid, with type / catalog / genre filters and endless scrolling. */
@Composable
fun DiscoverPage(nav: DesktopNav) {
    val addons by Core.addons.addons.collectAsState()
    val all = remember(addons) { Core.addons.homeCatalogs() + addons.flatMap { a -> a.catalogs.filter { it.requiresExtra && it.genres.isNotEmpty() }.map { a to it } } }
        .let { l -> l.distinctBy { (a, c) -> "${a.transportUrl}|${c.type}|${c.id}" } }
    val types = all.map { it.second.type }.distinct()
    val preset = nav.current.id.substringBefore('#').takeIf { it.contains('|') }
    // "anime", or "movie"/"series" without anime: applies to the catalog Home opened this with.
    val presetFilter = nav.current.id.substringAfter('#', "")
    var type by remember { mutableStateOf(nav.current.type.ifBlank { types.firstOrNull() ?: "movie" }) }
    val ofType = all.filter { it.second.type == type }
    var catalogKey by remember(type) { mutableStateOf(preset?.takeIf { p -> ofType.any { "${it.first.transportUrl}|${it.second.type}|${it.second.id}" == p } } ?: ofType.firstOrNull()?.let { "${it.first.transportUrl}|${it.second.type}|${it.second.id}" }) }
    val selected = ofType.firstOrNull { "${it.first.transportUrl}|${it.second.type}|${it.second.id}" == catalogKey }
    // A genre chip on Home opens this with its genre already picked.
    var genre by remember(catalogKey) { mutableStateOf(nav.current.query.takeIf { g -> g.isNotBlank() && catalogKey == preset && selected?.second?.genres?.contains(g) == true }) }
    val filter = if (catalogKey == preset) presetFilter else ""
    var items by remember(catalogKey, genre) { mutableStateOf<List<MetaPreview>>(emptyList()) }
    var fetched by remember(catalogKey, genre) { mutableStateOf(0) }
    var loading by remember(catalogKey, genre) { mutableStateOf(false) }
    var end by remember(catalogKey, genre) { mutableStateOf(false) }
    val grid = androidx.compose.runtime.key(catalogKey, genre) { app.kinostash.android.ui.rememberGridState() }

    suspend fun more() {
        val (a, c) = selected ?: return
        if (loading || end) return
        loading = true
        if (filter == HomeTabs.ANIME) runCatching { app.kinostash.android.data.AnimeIds.ensure() }
        // A filtered page can come back empty while later pages still have matches: try a few.
        for (attempt in 0 until 4) {
            val page = runCatching { AddonClient.catalog(a, c, skip = fetched, genre = genre) }.getOrDefault(emptyList())
            // Anime addons list each season separately; with IMDb ids several seasons become one title.
            val fresh = page.distinctBy { it.id }.filter { p -> items.none { it.id == p.id } }
            if (fresh.isEmpty()) { end = true; break }
            fetched += page.size
            val kept = fresh.filter { filter.isEmpty() || HomeTabs.accepts(filter, it.type, it.id) || (filter == HomeTabs.ANIME && it.anime) }
            items = items + kept
            if (kept.isNotEmpty()) break
        }
        loading = false
    }
    LaunchedEffect(catalogKey, genre) { more() }
    val nearEnd by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 12 } == true } }
    LaunchedEffect(nearEnd, items.size) { if (nearEnd) more() }

    val watchedIds by Core.history.watchedIds.collectAsState()
    var hideWatched by remember { mutableStateOf(app.kinostash.android.ui.CatalogPrefs.hideWatched) }
    val watchedHere = remember(items, watchedIds) { items.count { it.type == "movie" && it.id in watchedIds } }
    val shown = remember(items, watchedIds, hideWatched) { if (hideWatched) items.filterNot { it.type == "movie" && it.id in watchedIds } else items }

    Column(Modifier.fillMaxSize()) {
        PageTitle(if (filter == HomeTabs.ANIME) "Discover anime" else "Discover")
        FlowRow(Modifier.padding(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            types.forEach { t -> Pill(t.replaceFirstChar { it.uppercase() }, t == type) { type = t } }
            Dropdown(selected?.let { "${it.second.name} · ${it.first.name}" } ?: "Catalog", ofType.map { "${it.second.name} · ${it.first.name}" }) { i ->
                catalogKey = ofType[i].let { "${it.first.transportUrl}|${it.second.type}|${it.second.id}" }
            }
            val genres = selected?.second?.let { HomeTabs.visibleGenres(it) }.orEmpty()
            if (genres.isNotEmpty()) Dropdown(genre ?: "All genres", listOf("All genres") + genres) { i -> genre = if (i == 0) null else genres[i - 1] }
            if (watchedHere > 0 || hideWatched) Pill(if (hideWatched) "Watched hidden" else "Hide watched ($watchedHere)", hideWatched) {
                hideWatched = !hideWatched; app.kinostash.android.ui.CatalogPrefs.hideWatched = hideWatched
            }
            // A random pick from what's listed (unwatched, well rated when there's choice).
            var lastPick by remember(catalogKey, genre) { mutableStateOf<String?>(null) }
            if (shown.size >= 2) OutlinedButton(onClick = {
                app.kinostash.android.data.CatalogPick.pick(shown, watchedIds, lastPick)?.let { lastPick = it.id; nav.openTitle(it.type, it.id) }
            }) { Icon(Icons.Outlined.Casino, null, tint = Accent); Text("  Surprise me", color = Color.White, maxLines = 1) }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.weight(1f)) {
        LazyVerticalGrid(
            GridCells.Adaptive(160.dp), state = grid, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(32.dp, 8.dp, 32.dp, 32.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            items(shown, key = { it.type + it.id }) { m -> Box(motionItem()) { DesktopPoster(posterOf(m), width = 160.dp) { nav.openTitle(m.type, m.id) } } }
            if (loading) item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
            if (!loading && shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text(if (items.isEmpty()) "Nothing here." else "You've watched everything loaded here.", color = Muted) }
        }
        BackToTop(grid)
        }
    }
}

@Composable
fun Dropdown(label: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.height(TOOLBAR_HEIGHT).clip(RoundedCornerShape(TOOLBAR_HEIGHT / 2)).background(Surface2).clickable { open = true }.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Text("$label  ▾", fontSize = 13.sp, maxLines = 1) }
        DropdownMenu(open, { open = false }) {
            options.forEachIndexed { i, o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(i) }) }
        }
    }
}

// --- Library -------------------------------------------------------------------------------

/** Your library as a grid (type, category and sort filters) plus watch history. */
@Composable
fun LibraryPage(nav: DesktopNav) {
    // Choosing several titles (Select): null when not choosing.
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    val library by Core.library.items.collectAsState()
    val cats by Core.library.categories.collectAsState()
    // The library grid needs only the order titles were last watched in and what's watched, which
    // change far less often than history itself (resume points are saved every few seconds).
    val watchOrder by Core.history.entries.collectDerived { h -> h.sortedByDescending { it.updatedAt }.map { it.metaId }.distinct() }
    val watchedIds by Core.history.watchedIds.collectAsState()
    val releases by Core.upcoming.releases.collectAsState()
    val inProgress by Core.history.entries.collectDerived { h ->
        h.filter { it.begun }.groupBy { it.metaId }.mapValues { (_, l) -> (l.maxOf { it.progress } * 100).toInt() / 100f }
    }
    val watch = remember(library, releases, watchedIds, inProgress) { app.kinostash.android.data.LibraryWatch.states(library, releases, watchedIds, inProgress) }
    val view = app.kinostash.android.ui.LibraryViewPrefs
    var seen by remember { mutableIntStateOf(view.int("desktop_seen").coerceIn(0, 2)) } // 0 all, 1 unwatched, 2 watched
    var tab by remember { mutableIntStateOf(0) }
    var type by remember { mutableStateOf(view.stillValid(view.string("desktop_type"), listOf("movie", "series"))) }
    var category by remember { mutableStateOf(view.string("desktop_category")) }
    val sorts = listOf("Recently added", "Recently watched", "A–Z", "Next episode", "Your rating")
    var sort by remember { mutableIntStateOf(view.int("desktop_sort").coerceIn(0, sorts.lastIndex)) }
    LaunchedEffect(cats) { if (category != null && category !in cats.keys) category = null }
    var find by remember { mutableStateOf("") }
    LaunchedEffect(seen, type, category, sort) {
        view.set("desktop_seen", seen); view.set("desktop_type", type); view.set("desktop_category", category); view.set("desktop_sort", sort)
    }
    Column(Modifier.fillMaxSize()) {
        PageTitle("Library")
        // Two rows: what you're looking at (tabs) with what you can do (find, surprise, select) on the
        // right; then how it's narrowed down (filters) with the order (sort) on the right. Each side
        // wraps by itself in a narrow window or with large text instead of cutting off.
        Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp), verticalAlignment = Alignment.Top) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Library", tab == 0) { tab = 0 }
                Pill("History", tab == 1) { tab = 1 }
            }
            if (tab == 0) FlowRow(
                Modifier.weight(1f).padding(start = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (library.size >= 8) FindField(find, { find = it }, "Find in your library", Modifier.width(220.dp))
                var last by remember { mutableStateOf<String?>(null) }
                val pool = library.filter { (type == null || it.type == type) && (category == null || it.id in cats[category].orEmpty()) }
                if (pool.any { watch[it.id]?.watched != true }) Pill("Surprise me", false, icon = Icons.Outlined.Casino) {
                    app.kinostash.android.data.LibraryPick.pick(pool, watch, last)?.let { last = it.id; nav.openTitle(it.type, it.id) }
                }
                if (library.size >= 2) Pill(if (picked == null) "Select" else "Done selecting", picked != null, icon = if (picked == null) Icons.Outlined.Checklist else null) { picked = if (picked == null) emptySet() else null }
            }
        }
        if (tab == 0) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp), verticalAlignment = Alignment.Top) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val nMovies = library.count { it.type == "movie" }; val nSeries = library.count { it.type == "series" }
                    Dropdown(when (type) { "movie" -> "Movies"; "series" -> "Series"; else -> "All types" }, listOf("All types (${library.size})", "Movies ($nMovies)", "Series ($nSeries)")) { type = listOf(null, "movie", "series")[it] }
                    if (cats.isNotEmpty()) Dropdown(category ?: "All categories", listOf("All categories") + cats.map { (k, v) -> "$k (${v.count { id -> library.any { it.id == id } }})" }) { category = if (it == 0) null else cats.keys.toList()[it - 1] }
                    val nWatched = library.count { watch[it.id]?.watched == true }
                    Dropdown(listOf("Watched or not", "Unwatched", "Watched")[seen], listOf("Watched or not", "Unwatched (${library.size - nWatched})", "Watched ($nWatched)")) { seen = it }
                }
                Spacer(Modifier.width(16.dp))
                Dropdown("Sort: ${sorts[sort]}", sorts) { sort = it }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (tab == 0) {
            val ratings by Core.ratings.all.collectAsState()
            val list = remember(library, type, category, cats, sort, watchOrder, seen, watch, ratings, find) {
                val rank = watchOrder.withIndex().associate { (i, id) -> id to i }
                app.kinostash.android.data.LibraryFind.filter(library, find) { it.name }.filter { (type == null || it.type == type) && (category == null || it.id in cats[category].orEmpty()) && (seen == 0 || (watch[it.id]?.watched == true) == (seen == 2)) }.let { l ->
                    when (sort) {
                        1 -> l.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
                        2 -> l.sortedBy { it.name.lowercase().removePrefix("the ") }
                        3 -> l.sortedWith(compareBy<app.kinostash.android.data.LibraryItem> { Core.upcoming.nextFor(it.id)?.releasedAt ?: Long.MAX_VALUE }.thenByDescending { it.addedAt })
                        4 -> l.sortedWith(compareByDescending<app.kinostash.android.data.LibraryItem> { ratings[it.id] ?: 0 }.thenByDescending { it.addedAt })
                        else -> l.sortedByDescending { it.addedAt }
                    }
                }
            }
            if (list.isEmpty()) Text(
                when {
                    library.isEmpty() -> "Nothing in your library yet. Right-click any title and choose “Add to library”."
                    find.isNotBlank() -> "Nothing matching “${find.trim()}”${if (type != null || category != null || seen != 0) " with these filters" else " in your library"}."
                    seen == 2 -> "Nothing fully watched here yet. Movies you finish and series you're caught up on show up here."
                    seen == 1 -> "You've watched everything here."
                    category != null -> "Nothing in “$category”${if (type != null) " of this type" else ""} yet. Right-click a title to add it to this category."
                    else -> "No ${if (type == "movie") "movies" else "series"} in your library yet."
                },
                color = Muted, modifier = Modifier.padding(32.dp),
            )
            val libGrid = app.kinostash.android.ui.rememberGridState()
            Box(Modifier.weight(1f)) {
            LazyVerticalGrid(
                GridCells.Adaptive(160.dp), Modifier.fillMaxSize(), libGrid, contentPadding = PaddingValues(32.dp, 8.dp, 32.dp, if (picked != null) 100.dp else 32.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                items(list, key = { it.id }) { it ->
                    val next = Core.upcoming.nextFor(it.id)
                    val w = watch[it.id]
                    val sub = listOfNotNull(app.kinostash.android.data.Ratings.label(ratings[it.id]), w?.label, next?.let { r -> "Next S${r.season}E${r.episode} · ${dayLabel(r.releasedAt)}" }).joinToString(" · ").ifEmpty { null }
                    Box(motionItem()) {
                        DesktopPoster(PosterData(it.type, it.id, it.name, it.poster, sub, progress = w?.progress, watched = w?.watched == true), width = 160.dp) {
                            picked.let { p -> if (p != null) picked = if (it.id in p) p - it.id else p + it.id else nav.openTitle(it.type, it.id) }
                        }
                        picked?.let { p -> app.kinostash.android.ui.SelectMark(it.id in p, Modifier.size(160.dp, 240.dp)) }
                    }
                }
            }
            BackToTop(libGrid)
            picked?.let { p ->
                app.kinostash.android.ui.SelectionBar(p, list.map { it.id }, onPick = { picked = it }, onClose = { picked = null }, modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp))
            }
            }
        } else {
            val history by Core.history.entries.collectAsState()
            // Newest first, one poster per title, under a heading per day (Today, Yesterday, …).
            val byDay = remember(history) {
                history.filterNot { it.upNext }.sortedByDescending { it.updatedAt }.distinctBy { it.metaId }.take(300).groupBy { dayKey(it.updatedAt) }
            }
            val historyGrid = app.kinostash.android.ui.rememberGridState()
            Box(Modifier.weight(1f)) {
            LazyVerticalGrid(
                GridCells.Adaptive(160.dp), Modifier.fillMaxSize(), historyGrid, contentPadding = PaddingValues(32.dp, 8.dp, 32.dp, 32.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (byDay.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("Nothing watched yet.", color = Muted) }
                byDay.forEach { (day, entries) ->
                    item(key = "d$day", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            "${dayLabel(entries.first().updatedAt)} · ${entries.size} title${if (entries.size == 1) "" else "s"}",
                            color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(entries, key = { it.metaId }) { e ->
                        val sub = listOfNotNull(e.label, app.kinostash.android.ui.clockLabel(e.updatedAt).takeIf { !e.markOnly }, if (e.over) "watched" else null).joinToString(" · ")
                        DesktopPoster(PosterData(e.type, e.metaId, e.name, e.poster, sub, progress = e.progress.takeIf { !e.over }), width = 160.dp) {
                            nav.openTitle(e.type, e.metaId)
                        }
                    }
                }
            }
            BackToTop(historyGrid)
            }
        }
    }
}

// --- Calendar ------------------------------------------------------------------------------

/** Episodes of series in your library: what aired this week and what's coming, day by day. */
@Composable
fun CalendarPage(nav: DesktopNav) {
    val releases by Core.upcoming.releases.collectAsState()
    var refreshing by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { runCatching { Core.upcoming.refresh() }; refreshing = false }
    val watchedIds by Core.history.watchedIds.collectAsState()
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf<String?>(null) }
    val now = System.currentTimeMillis()
    var hideWatched by remember { mutableStateOf(app.kinostash.android.ui.CatalogPrefs.hideWatchedEpisodes) }
    val window = releases.filter { it.releasedAt > now - 7 * 86_400_000L }.sortedBy { it.releasedAt }
    val seen = window.count { it.videoId in watchedIds }
    val shown = if (hideWatched) window.filter { it.videoId !in watchedIds } else window
    val byDay = shown.groupBy { dayKey(it.releasedAt) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PageTitle("Calendar")
                if (refreshing) CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(14.dp))
                if (seen > 0 || hideWatched) Pill(if (hideWatched) "Watched hidden ($seen)" else "Hide watched ($seen)", hideWatched) {
                    hideWatched = !hideWatched; app.kinostash.android.ui.CatalogPrefs.hideWatchedEpisodes = hideWatched
                }
                val coming = app.kinostash.android.data.CalendarExport.upcoming(releases, now).size
                if (coming > 0) {
                    Spacer(Modifier.width(10.dp))
                    Pill("Add $coming to your calendar (.ics)", false) { app.kinostash.android.ui.exportCalendar(releases) }
                }
            }
            Text("New episodes of the series in your library, from the past week onwards.", color = Muted, modifier = Modifier.padding(horizontal = 32.dp))
        }
        item { app.kinostash.android.ui.WaitingFor(Modifier.padding(start = 32.dp, end = 32.dp, top = 18.dp).widthIn(max = 640.dp)) { type, id -> nav.openTitle(type, id) } }
        if (shown.isEmpty() && window.isNotEmpty()) item { Text("You're all caught up: every episode from the past week is watched.", color = Muted, modifier = Modifier.padding(32.dp)) }
        else if (shown.isEmpty() && !refreshing) item { Text("Nothing scheduled. Add ongoing series to your library to see their episodes here.", color = Muted, modifier = Modifier.padding(32.dp)) }
        byDay.forEach { (_, day) ->
            item {
                val first = day.first().releasedAt
                val past = first < now
                Text(
                    "${dayLabel(first)} · ${java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.getDefault()).format(java.util.Date(first))}",
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, color = if (past) Muted else Color.White,
                    modifier = Modifier.padding(start = 32.dp, top = 22.dp, bottom = 10.dp),
                )
                LazyRow(contentPadding = PaddingValues(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(day) { r ->
                        Row(
                            Modifier.width(360.dp).clip(RoundedCornerShape(12.dp)).background(Surface1).clickable { nav.openTitle("series", r.metaId) }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(r.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.width(56.dp).height(84.dp).clip(RoundedCornerShape(6.dp)).background(Surface2))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.showName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(r.code + " · " + r.title, color = Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(r.releasedAt)), color = if (past) Muted else Accent, fontSize = 12.sp)
                            }
                            when {
                                r.videoId in watchedIds -> Icon(Icons.Outlined.CheckCircle, "Watched", tint = Accent, modifier = Modifier.padding(8.dp))
                                past -> IconButton(enabled = starting == null, onClick = {
                                    starting = r.videoId
                                    scope.launch {
                                        val meta = runCatching { app.kinostash.android.ui.MetaCache.load("series", r.metaId) }.getOrNull()
                                        val video = meta?.videos?.find { it.id == r.videoId }
                                        (if (meta != null && video != null) TitleActions.playBest(meta, video) else "Couldn't load this episode")?.let { Core.platform.toast(it) }
                                        starting = null
                                    }
                                }) {
                                    if (starting == r.videoId) CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                                    else Icon(Icons.Outlined.PlayCircle, "Play", tint = Accent)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun dayKey(ms: Long) = java.text.SimpleDateFormat("yyyyMMdd").format(java.util.Date(ms))

// --- Downloads -----------------------------------------------------------------------------

/** All downloads grouped by title, with progress, speed, peers and actions. */
@Composable
fun DownloadsPage() {
    val items by OfflineDownloads.store.items.collectAsState()
    var confirm by remember { mutableStateOf<List<DownloadItem>?>(null) }
    var sort by remember { mutableStateOf(app.kinostash.android.downloads.DownloadSort.saved) }
    val groups = remember(items, sort) { sort.sort(items.groupBy { it.groupKey }.values.toList()) }
    val dir = OfflineDownloads.rootDir()
    var filter by remember { mutableStateOf(app.kinostash.android.downloads.DownloadFilter.ALL) }
    val chips = remember(groups) { app.kinostash.android.downloads.DownloadFilter.available(groups) }
    val effective = if (chips.any { it.first == filter }) filter else app.kinostash.android.downloads.DownloadFilter.ALL
    val shownGroups = remember(groups, effective) { groups.filter { effective.matches(it) } }
    Column(Modifier.fillMaxSize()) {
        val done = items.filter { it.status == DownloadStatus.COMPLETED }
        val active = items.filter { it.status.isActive }
        val paused = items.filter { it.status == DownloadStatus.PAUSED }
        // Title, one status line, and a ⋮ menu for the folder and how many at once: Pause/Resume floats bottom-right.
        var menu by remember { mutableStateOf(false) }
        val atOnce by OfflineDownloads.maxActive.collectAsState()
        val moving by OfflineDownloads.moving.collectAsState()
        val change = remember { app.kinostash.android.ui.PlaceChange() }
        change.Ask()
        Row(Modifier.padding(end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            PageTitle("Downloads")
            Text(
                app.kinostash.android.downloads.DownloadStatusText.overall(items)?.takeUnless { it.waiting && moving != null }?.line
                    ?: moving?.let { app.kinostash.android.downloads.DownloadStatusText.moving(it) }
                    ?: app.kinostash.android.downloads.DownloadStatusText.repairs(items)
                    ?: if (done.isNotEmpty()) "${done.size} ready to watch offline" else "",
                color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 14.dp, bottom = 6.dp),
            )
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Download options", tint = Muted) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Open folder") }, leadingIcon = { Icon(Icons.Outlined.Folder, null) }, onClick = { menu = false; (Core.device as? DesktopPlatform)?.openFolder(dir) })
                    DropdownMenuItem(text = { Text("Change folder…") }, onClick = {
                        menu = false
                        Core.platform.pickFolder("Where should new downloads go?", dir) { change.choose(Core.platform.placeAt(it)) }
                    })
                    androidx.compose.material3.HorizontalDivider()
                    Text("Downloads at once", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 2.dp))
                    OfflineDownloads.CONCURRENT_CHOICES.forEach { c ->
                        DropdownMenuItem(
                            text = { Text(if (c == 1) "1 at a time" else "$c at a time") },
                            leadingIcon = { androidx.compose.material3.RadioButton(c == atOnce, null, colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = Accent)) },
                            onClick = { OfflineDownloads.setMaxActive(c); menu = false },
                        )
                    }
                }
            }
        }
        if (items.isEmpty()) Text("No downloads yet. Open a title and use ⬇ to save episodes or movies for offline viewing.", color = Muted, modifier = Modifier.padding(32.dp))
        Box(Modifier.weight(1f)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp, 0.dp, 32.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "failed") { app.kinostash.android.ui.FailedBar(items, Modifier.widthIn(max = 720.dp)) }
            item(key = "storage") { app.kinostash.android.ui.StorageCard(Modifier.widthIn(max = 720.dp), compact = true) }
            if (chips.isNotEmpty() || groups.size >= 4) item(key = "filters") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val sorts = app.kinostash.android.downloads.DownloadSort.entries
                    Dropdown("Sort: " + sort.label, sorts.map { it.label }) { sort = sorts[it]; app.kinostash.android.downloads.DownloadSort.saved = sort }
                    chips.forEach { (f, n) -> Pill(if (f == app.kinostash.android.downloads.DownloadFilter.ALL) f.label else "${f.label} ($n)", effective == f) { filter = f } }
                }
            }
            // "Downloading first" puts a heading above each section (Downloading, Ready to watch, …).
            val sections = if (sort == app.kinostash.android.downloads.DownloadSort.SMART) shownGroups.map { app.kinostash.android.downloads.DownloadSort.section(it) } else emptyList()
            val sectioned = sections.distinct().size > 1
            itemsIndexed(shownGroups, key = { _, g -> g.first().groupKey }) { i, g ->
                val head = g.first()
                Column(motionItem()) {
                if (sectioned && (i == 0 || sections[i - 1] != sections[i])) {
                    Box(Modifier.padding(bottom = 10.dp)) { app.kinostash.android.ui.DownloadSectionTitle(sections[i].label, sections.count { it == sections[i] }) }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface1).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(head.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.width(48.dp).height(72.dp).clip(RoundedCornerShape(6.dp)).background(Surface2))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(head.groupName, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            val failed = g.filter { it.status == DownloadStatus.FAILED }
                            Text(
                                listOfNotNull(
                                    listOfNotNull("${g.size} item${if (g.size == 1) "" else "s"}", g.sumOf { it.onDisk }.takeIf { it > 0 }?.let { "${formatBytes(it)} on disk" }).joinToString(" · "),
                                    app.kinostash.android.downloads.DownloadStatusText.together(g),
                                    app.kinostash.android.downloads.DownloadStatusText.checking(g),
                                    failed.size.takeIf { it > 0 }?.let { "$it failed" },
                                ).joinToString(" · "),
                                color = if (failed.size == g.size) Color(0xFFFF8A80) else Muted, fontSize = 12.sp,
                            )
                        }
                        val failed = g.filter { it.status == DownloadStatus.FAILED }
                        val paused = g.filter { it.status == DownloadStatus.PAUSED }
                        when {
                            failed.isNotEmpty() -> TextButton(onClick = { failed.forEach { OfflineDownloads.resume(it.id) } }) { Text(if (failed.size > 1) "Retry ${failed.size}" else "Retry", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            paused.isNotEmpty() && g.none { it.status.isActive } -> TextButton(onClick = { paused.forEach { OfflineDownloads.resume(it.id) } }) { Text("Resume", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            g.any { it.isHeldBack } -> TextButton(onClick = { g.forEach { if (it.isHeldBack) OfflineDownloads.startNow(it.id) } }) { Text("Start now", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        TextButton(modifier = Modifier.capWidth(), onClick = { confirm = g }) { Text("Delete all", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    Spacer(Modifier.height(8.dp))
                    g.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }, { it.addedAt })).forEach { d -> DownloadLine(d) }
                }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            active.isNotEmpty() || paused.isNotEmpty(), Modifier.align(Alignment.BottomEnd).padding(28.dp),
            enter = app.kinostash.android.ui.Motion.popIn(),
            exit = app.kinostash.android.ui.Motion.popOut(),
        ) {
            val pausing = active.isNotEmpty()
            androidx.compose.material3.ExtendedFloatingActionButton(
                onClick = { if (pausing) active.forEach { OfflineDownloads.pause(it.id) } else paused.forEach { OfflineDownloads.resume(it.id) } },
                icon = { Icon(if (pausing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null) },
                text = { Text(if (pausing) "Pause all" else "Resume all", maxLines = 1) },
                containerColor = Accent, contentColor = Color(0xFF1C1300),
            )
        }
        }
    }
    confirm?.let { list ->
        AlertDialog(
            onDismissRequest = { confirm = null }, title = { Text("Delete ${list.size} download${if (list.size == 1) "" else "s"}?") },
            text = { Text(list.first().groupName) },
            confirmButton = { TextButton(onClick = { list.forEach { OfflineDownloads.delete(it.id) }; confirm = null }) { Text("Delete", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
}

@Composable
private fun DownloadLine(d: DownloadItem) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val done = d.status == DownloadStatus.COMPLETED
    val moving by OfflineDownloads.moving.collectAsState()
    var more by remember { mutableStateOf(false) }
    androidx.compose.foundation.ContextMenuArea(items = { OfflineDownloads.choices(d).filter { it.not == null }.map { c -> androidx.compose.foundation.ContextMenuItem(c.label) { c.choose() } } }) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (hovered) Surface2 else Color.Transparent).hoverable(hover)
            .clickable(enabled = d.status != DownloadStatus.FAILED) { Core.player.playDownload(d) }.padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(d.episode?.let { e -> "S${d.season}E$e" + (d.episodeTitle?.let { " · $it" } ?: "") } ?: d.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                app.kinostash.android.ui.DownloadStatusTag(d)
            }
            val checked = d.mending?.takeIf { done && d.repair || d.status == DownloadStatus.DOWNLOADING }
            if (!done || checked != null) {
                Spacer(Modifier.height(4.dp))
                app.kinostash.android.ui.GlidingBar(
                    if (checked != null) (checked.percent ?: 0) / 100f else d.progress,
                    when (d.status) { DownloadStatus.FAILED -> Color(0xFFFF8A80); DownloadStatus.PAUSED -> Muted; else -> Accent },
                    Surface2, Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                )
            }
            val line = app.kinostash.android.downloads.DownloadStatusText.run {
                moving(d, moving) ?: if (done && !OfflineDownloads.isAway(d)) listOf(damage(d).orEmpty(), formatBytes(d.bytesTotal), subtitle(d, dropSize = true)).filter { it.isNotBlank() }.joinToString(" · ") else detail(d)
            }
            Text(line, fontSize = 12.sp, color = if (d.status == DownloadStatus.FAILED) Color(0xFFFF8A80) else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            app.kinostash.android.ui.FasterCopyButton(d)
            app.kinostash.android.ui.StartNowButton(d)
            app.kinostash.android.ui.RepairButton(d)
        }
        Spacer(Modifier.width(8.dp))
        if (d.status != DownloadStatus.FAILED) IconButton(onClick = { Core.player.playDownload(d) }) { Icon(Icons.Outlined.PlayArrow, "Play", tint = if (done) Accent else Color.White) }
        if (OfflineDownloads.canMoveToFront(d, OfflineDownloads.store.items.value)) {
            IconButton(onClick = { OfflineDownloads.moveToFront(d.id) }) { Icon(Icons.Outlined.VerticalAlignTop, "Download first", tint = Accent) }
        }
        if (!done) {
            if (d.status.isActive) IconButton(onClick = { OfflineDownloads.pause(d.id) }) { Icon(Icons.Outlined.Pause, "Pause", tint = Color.White) }
            else IconButton(onClick = { OfflineDownloads.resume(d.id) }) { Icon(if (d.status == DownloadStatus.FAILED) Icons.Outlined.Refresh else Icons.Outlined.Download, if (d.status == DownloadStatus.FAILED) "Retry" else "Resume download", tint = Color.White) }
        } else IconButton(onClick = { d.filePath?.let { (Core.device as? DesktopPlatform)?.openFolder(File(it).parentFile) } }) { Icon(Icons.Outlined.Folder, "Show in folder", tint = Muted) }
        if (done) app.kinostash.android.ui.DownloadMore(d, more, size = 24.dp) { more = it }
        IconButton(onClick = { OfflineDownloads.delete(d.id) }) { Icon(Icons.Outlined.Delete, "Delete", tint = Muted) }
    }
    }
}


// --- Addons & Settings ---------------------------------------------------------------------

@Composable
fun AddonsPage() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 0.dp, end = 32.dp, bottom = 32.dp)) {
        PageTitle("Addons")
        Box(Modifier.padding(start = 32.dp).widthIn(max = 900.dp)) { SettingsPageContent(SettingsSection.ADDONS) }
    }
}

/** Two-pane settings: sections on the left, the chosen section on the right. */
@Composable
fun SettingsPage() {
    val sections = SettingsSection.entries.filter { it != SettingsSection.ADDONS }
    var current by remember { mutableStateOf(sections.first()) }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(280.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
            PageTitle("Settings")
            var find by remember { mutableStateOf("") }
            FindField(find, { find = it }, "Search settings", Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp).fillMaxWidth())
            if (find.isNotBlank()) {
                // Addons and the library have their own pages on desktop: only what this page can open.
                val hits = remember(find) { app.kinostash.android.ui.SettingsIndex.search(find).filter { it.page in sections } }
                if (hits.isEmpty()) Text("No setting matches.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 30.dp, vertical = 8.dp))
                hits.forEach { h ->
                    Column(
                        Modifier.padding(horizontal = 16.dp, vertical = 2.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (h.page == current) Surface2 else Color.Transparent).clickable { current = h.page }.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(h.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("In ${h.page.title}", fontSize = 12.sp, color = Muted)
                    }
                }
            } else sections.forEach { s ->
                val selected = s == current
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(androidx.compose.animation.animateColorAsState(if (selected) Surface2 else Color.Transparent, app.kinostash.android.ui.Motion.color(), label = "settingsItem").value).clickable { current = s }.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(s.icon, null, tint = if (selected) Accent else Muted)
                    Spacer(Modifier.width(12.dp))
                    Text(s.title, fontWeight = if (selected) FontWeight.SemiBold else null)
                }
            }
        }
        // Each page opens at its top (they don't share one scroll position), easing in beside the list.
        androidx.compose.animation.AnimatedContent(
            targetState = current, transitionSpec = { app.kinostash.android.ui.Motion.swap().using(null) },
            modifier = Modifier.weight(1f).fillMaxHeight(), label = "settingsPage",
        ) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 40.dp, top = 16.dp, bottom = 32.dp)) {
                Text(page.title, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                Text(page.summary, color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(16.dp))
                Box(Modifier.widthIn(max = 820.dp)) { SettingsPageContent(page) }
            }
        }
    }
}

package app.kinostash.android.ui

import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.VideoLibrary
import app.kinostash.android.Core
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.kinostash.android.data.EpisodeRelease
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class LibSort(val label: String) { RECENT("Recently added"), NAME("A–Z"), NEXT("Next episode"), RATED("Your rating") }

private enum class LibTab(val label: String) { LIBRARY("Library"), UPCOMING("Upcoming"), NEW("New episodes"), HISTORY("History") }

/** Your saved titles, the release calendar of your series, and recently released episodes. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(onOpen: (type: String, id: String) -> Unit, onSearch: (String) -> Unit = {}) {
    val items by Core.library.items.collectAsState()
    val categories by Core.library.categories.collectAsState()
    val downloadedIds by rememberDownloadedMetaIds()
    val watchedIds by Core.history.watchedIds.collectAsState()
    // Resume points per title: only for labels, so rounded to whole percents (not every save).
    val inProgress by Core.history.entries.collectDerived { h ->
        h.filter { it.begun }.groupBy { it.metaId }.mapValues { (_, l) -> (l.maxOf { it.progress } * 100).toInt() / 100f }
    }
    var menuFor by remember { mutableStateOf<app.kinostash.android.data.LibraryItem?>(null) }
    // Choosing several titles (Select): null when not choosing.
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    PlatformBackHandler(enabled = picked != null) { picked = null }
    var newCategory by remember { mutableStateOf(false) }
    var editCategory by remember { mutableStateOf<String?>(null) }
    val releases by Core.upcoming.releases.collectAsState()
    var tab by rememberSaveable { mutableStateOf(LibTab.LIBRARY) }
    var filter by rememberSaveable { mutableStateOf(LibraryViewPrefs.string("phone_filter")) }
    var sort by rememberSaveable { mutableStateOf(LibSort.entries.find { it.name == LibraryViewPrefs.string("phone_sort") } ?: LibSort.RECENT) }
    // Remember the view; a saved category filter that no longer exists falls back to All.
    LaunchedEffect(categories) {
        val f = filter
        if (f != null && f.startsWith("cat:") && f.removePrefix("cat:") !in categories.keys) filter = null
    }
    LaunchedEffect(filter, sort) { LibraryViewPrefs.set("phone_filter", filter); LibraryViewPrefs.set("phone_sort", sort.name) }
    var sortMenu by remember { mutableStateOf(false) }
    // "Find in your library": null while closed. Back closes it.
    var find by rememberSaveable { mutableStateOf<String?>(null) }
    PlatformBackHandler(enabled = find != null && picked == null) { find = null }
    var refreshing by remember { mutableStateOf(false) }
    var hideWatchedEps by remember { mutableStateOf(CatalogPrefs.hideWatchedEpisodes) }

    LaunchedEffect(items.map { it.id }.toSet()) {
        Core.upcoming.reindex()
        refreshing = true
        runCatching { Core.upcoming.refresh() }
        refreshing = false
    }

    Column(Modifier.fillMaxSize()) {
        // The page's actions sit with its title (as icons), so the rows below are only tabs, then sort and filters.
        val actions = remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            if (tab == LibTab.LIBRARY) actions.value?.invoke()
        }
        androidx.compose.foundation.lazy.LazyRow(modifier = Modifier.fadeEnd(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LibTab.entries) { t ->
                FilterChip(t == tab, { tab = t }, { Text(t.label) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
            }
        }
        Spacer(Modifier.height(8.dp))
        when (tab) {
            LibTab.LIBRARY -> {
                if (items.isEmpty()) {
                    EmptyState(androidx.compose.material.icons.Icons.Outlined.VideoLibrary, "Your library is empty", "Open a movie or series and tap “Add to library”. New episodes of series in your library show up under Upcoming and New episodes.")
                    return@Column
                }
                // Next upcoming episode per title, looked up once instead of a scan per poster.
                val nextRelease = remember(releases) {
                    val now = System.currentTimeMillis()
                    releases.filter { it.releasedAt > now }.sortedBy { it.releasedAt }.groupBy { it.metaId }.mapValues { it.value.first() }
                }
                val watch = remember(items, releases, watchedIds, inProgress) {
                    app.kinostash.android.data.LibraryWatch.states(items, releases, watchedIds, inProgress)
                }
                val filters = remember(items, categories, watch) {
                    val ids = items.map { it.id }.toSet()
                    listOf(
                        Triple<String?, String, Int>(null, "All", items.size),
                        Triple("movie", "Movies", items.count { it.type == "movie" }),
                        Triple("series", "Series", items.count { it.type == "series" }),
                        Triple("unwatched", "Unwatched", items.count { watch[it.id]?.watched != true }),
                        Triple("watched", "Watched", items.count { watch[it.id]?.watched == true }),
                    ) + categories.map { (name, set) -> Triple("cat:$name", name, set.count { it in ids }) }
                }
                val ratings by Core.ratings.all.collectAsState()
                val shown = remember(items, categories, filter, sort, nextRelease, watch, ratings, find) {
                    val f = filter
                    val list = app.kinostash.android.data.LibraryFind.filter(items, find.orEmpty()) { it.name }.let { items -> when {
                        f == null -> items
                        f.startsWith("cat:") -> items.filter { it.id in (categories[f.removePrefix("cat:")] ?: emptySet()) }
                        f == "watched" -> items.filter { watch[it.id]?.watched == true }
                        f == "unwatched" -> items.filter { watch[it.id]?.watched != true }
                        else -> items.filter { it.type == f }
                    } }
                    when (sort) {
                        LibSort.RECENT -> list.sortedByDescending { it.addedAt }
                        LibSort.NAME -> list.sortedBy { it.name.lowercase().removePrefix("the ") }
                        LibSort.NEXT -> list.sortedWith(compareBy<app.kinostash.android.data.LibraryItem> { nextRelease[it.id]?.releasedAt ?: Long.MAX_VALUE }.thenByDescending { it.addedAt })
                        LibSort.RATED -> list.sortedWith(compareByDescending<app.kinostash.android.data.LibraryItem> { ratings[it.id] ?: 0 }.thenByDescending { it.addedAt })
                    }
                }
                find?.let { q ->
                    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    androidx.compose.material3.OutlinedTextField(
                        q, { find = it }, singleLine = true,
                        placeholder = { Text("Find in your library", maxLines = 1) },
                        leadingIcon = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Search, null) },
                        trailingIcon = { androidx.compose.material3.IconButton(onClick = { find = null }) { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Close, "Close") } },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp).focusRequester(focus),
                    )
                }
                // Find, Surprise me (a random unfinished title from what's shown) and Select, by the title.
                var lastPick by remember { mutableStateOf<String?>(null) }
                val acts: @Composable () -> Unit = {
                    if (items.size >= 8) androidx.compose.material3.IconButton(onClick = { find = if (find == null) "" else null }) {
                        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Search, "Find in your library", tint = if (find != null) Accent else androidx.compose.ui.graphics.Color.White)
                    }
                    if (shown.any { watch[it.id]?.watched != true }) androidx.compose.material3.IconButton(onClick = {
                        app.kinostash.android.data.LibraryPick.pick(shown, watch, lastPick)?.let { lastPick = it.id; onOpen(it.type, it.id) }
                    }) { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Casino, "Surprise me", tint = Accent) }
                    if (shown.size >= 2) androidx.compose.material3.IconButton(onClick = { picked = if (picked == null) emptySet() else null }) {
                        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Checklist, if (picked == null) "Select" else "Done selecting", tint = if (picked != null) Accent else androidx.compose.ui.graphics.Color.White)
                    }
                }
                androidx.compose.runtime.SideEffect { actions.value = acts }
                // Library emptied (or another tab): the header loses these actions with it.
                androidx.compose.runtime.DisposableEffect(Unit) { onDispose { actions.value = null } }
                // Sort, then filters: All / Movies / Series / your categories (long-press a category to rename or delete it).
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "sort") {
                        Box {
                            androidx.compose.material3.AssistChip(
                                onClick = { sortMenu = true }, label = { Text(sort.label) },
                                leadingIcon = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.SwapVert, "Sort") },
                            )
                            androidx.compose.material3.DropdownMenu(sortMenu, { sortMenu = false }) {
                                LibSort.entries.forEach { o ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(o.label, color = if (o == sort) Accent else androidx.compose.ui.graphics.Color.Unspecified) },
                                        onClick = { sort = o; sortMenu = false },
                                    )
                                }
                            }
                        }
                    }
                    items(filters, key = { it.first ?: "all" }) { (v, l, n) ->
                        Box(Modifier.combinedClickable(onClick = { filter = v }, onLongClick = { if (v?.startsWith("cat:") == true) editCategory = l })) {
                            FilterChip(filter == v, { filter = v }, { Text(if (n > 0 && v != null) "$l  $n" else l) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
                        }
                    }
                    item { androidx.compose.material3.AssistChip(onClick = { newCategory = true }, label = { Text("+ Category") }) }
                }
                if (shown.isEmpty()) {
                    val name = filters.firstOrNull { it.first == filter }?.second ?: ""
                    val q = find?.trim().orEmpty()
                    Message(if (q.isNotEmpty()) "Nothing matching “$q” in ${if (filter == null) "your library" else "“$name”"}." else if (filter?.startsWith("cat:") == true) "Nothing in “$name” yet. Long-press a title to add it to this category." else if (filter == "watched") "Nothing fully watched yet. Movies you finish and series you're caught up on show up here."
                        else if (filter == "unwatched") "You've watched everything in your library."
                        else "No ${name.lowercase()} in your library yet.")
                    return@Column
                }
                Box(Modifier.weight(1f)) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(108.dp),
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = if (picked != null) 96.dp else 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(shown, key = { it.id }, contentType = { "poster" }) { item ->
                        val next = nextRelease[item.id]
                        val w = watch[item.id]
                        // Sorting or filtering glides posters to their new places instead of jumping.
                        Box(motionItem()) {
                        Poster(
                            item.poster, item.name,
                            listOfNotNull(app.kinostash.android.data.Ratings.label(ratings[item.id]), w?.label, next?.let { "Next: ${it.code} ${dayLabel(it.releasedAt)}" }).joinToString(" · ").ifEmpty { null },
                            width = 108.dp, progress = w?.progress,
                            downloaded = item.id in downloadedIds,
                            watched = w?.watched == true,
                            onLongClick = { picked.let { p -> if (p != null) picked = if (item.id in p) p - item.id else p + item.id else menuFor = item } },
                            onPress = { MetaCache.prefetch(item.type, item.id) },
                        ) { picked.let { p -> if (p != null) picked = if (item.id in p) p - item.id else p + item.id else onOpen(item.type, item.id) } }
                        picked?.let { p -> SelectMark(item.id in p, Modifier.size(108.dp, 162.dp)) }
                        }
                    }
                }
                picked?.let { p ->
                    SelectionBar(p, shown.map { it.id }, onPick = { picked = it }, onClose = { picked = null }, modifier = Modifier.align(Alignment.BottomCenter))
                }
                }
            }
            LibTab.UPCOMING -> {
                val now = System.currentTimeMillis()
                val list = releases.filter { it.releasedAt > now }
                WaitingFor(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).heightIn(max = 260.dp).verticalScroll(rememberScrollState()), onOpen)
                if (list.isEmpty()) {
                    Message(
                        if (refreshing) "Checking release dates…"
                        else if (items.none { it.type == "series" }) "Add ongoing series to your library to see their upcoming episodes here."
                        else "No upcoming episodes announced for the series in your library.",
                    )
                    return@Column
                }
                // Put them in your own calendar app (all of them, as one .ics file).
                androidx.compose.material3.TextButton(
                    onClick = { exportCalendar(releases) },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Event, null, tint = Accent, modifier = Modifier.size(18.dp))
                    Text("Add ${list.size} to your calendar", color = Accent, modifier = Modifier.padding(start = 8.dp))
                }
                ReleaseList(list, onOpen)
            }
            LibTab.HISTORY -> HistoryTab(onOpen, onSearch)
            LibTab.NEW -> {
                val all = Core.upcoming.recent(days = 14)
                if (all.isEmpty()) { Message(if (refreshing) "Checking…" else "No new episodes in the last two weeks."); return@Column }
                val seen = all.count { it.videoId in watchedIds }
                if (seen > 0 || hideWatchedEps) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        hideWatchedEps, { hideWatchedEps = !hideWatchedEps; CatalogPrefs.hideWatchedEpisodes = hideWatchedEps },
                        { Text(if (hideWatchedEps) "Watched hidden ($seen)" else "Hide watched ($seen)") },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("${all.size - seen} to watch", color = Muted, fontSize = 13.sp)
                }
                val list = if (hideWatchedEps) all.filter { it.videoId !in watchedIds } else all
                if (list.isEmpty()) { Message("You're all caught up: every new episode is watched."); return@Column }
                ReleaseList(list, onOpen)
            }
        }
    }
    menuFor?.let { m -> TitleMenu(m.type, m.id, m.name, m.poster) { menuFor = null } }
    if (newCategory) CategoryNameDialog("New category", "") { name -> if (name != null) Core.library.createCategory(name); newCategory = false }
    editCategory?.let { c ->
        CategoryNameDialog("Rename or delete \"$c\"", c, onDelete = { Core.library.deleteCategory(c); editCategory = null; filter = null }) { name ->
            if (name != null && name != c) { Core.library.renameCategory(c, name); filter = "cat:$name" }
            editCategory = null
        }
    }
}

@Composable
private fun CategoryNameDialog(title: String, initial: String, onDelete: (() -> Unit)? = null, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = {
            androidx.compose.material3.OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("e.g. Anime, Watch later", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                keyboardOptions = lastField(), keyboardActions = submit(name.isNotBlank()) { onDone(name.trim()) })
        },
        confirmButton = { androidx.compose.material3.TextButton(enabled = name.isNotBlank(), onClick = { onDone(name.trim()) }) { Text("Save") } },
        dismissButton = {
            Row {
                if (onDelete != null) androidx.compose.material3.TextButton(onClick = onDelete) { Text("Delete", color = androidx.compose.ui.graphics.Color(0xFFFF8A80)) }
                androidx.compose.material3.TextButton(onClick = { onDone(null) }) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun HistoryTab(onOpen: (String, String) -> Unit, onSearch: (String) -> Unit) {
    val entries by Core.history.entries.collectAsState()
    val watched = remember(entries) { Core.history.opened() }
    val searches by Core.searches.items.collectAsState()
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { SectionTitle("Watch history") }
        if (watched.isEmpty()) item { Text("Nothing watched yet.", color = Muted, modifier = Modifier.padding(horizontal = 16.dp)) }
        val byDay = watched.take(100).groupBy { dayKey(it.updatedAt) }
        byDay.forEach { (day, entries) ->
        item(key = "d$day") { Text(dayLabel(entries.first().updatedAt), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(16.dp, 10.dp, 16.dp, 2.dp)) }
        items(entries, key = { "w" + it.videoId }) { e ->
            Row(
                motionItem().fillMaxWidth().clickable { onOpen(e.type, e.metaId) }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(48.dp).height(72.dp).clip(RoundedCornerShape(6.dp)).background(Surface2)) {
                    AsyncImage(e.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (!e.over && e.progress > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(e.progress).height(3.dp).background(Accent))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    e.label?.let { Text(it, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Text(
                        listOfNotNull(if (e.over) "Watched" else "${(e.progress * 100).toInt()}% watched", clockLabel(e.updatedAt).takeIf { !e.markOnly }).joinToString(" · "), // (when a mark was made says little)
                        fontSize = 12.sp, color = Muted,
                    )
                }
                androidx.compose.material3.IconButton(onClick = { Core.history.setWatched(listOf(e), false) }) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Close, "Remove", tint = Muted)
                }
            }
        }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Search history", Modifier.weight(1f))
                if (searches.isNotEmpty()) androidx.compose.material3.TextButton(onClick = { Core.searches.clear() }) { Text("Clear") }
            }
        }
        if (searches.isEmpty()) item { Text("No searches yet.", color = Muted, modifier = Modifier.padding(horizontal = 16.dp)) }
        items(searches, key = { "s$it" }) { q ->
            Row(Modifier.fillMaxWidth().clickable { onSearch(q) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.History, null, tint = Muted)
                Spacer(Modifier.width(12.dp))
                Text(q, modifier = Modifier.weight(1f))
                androidx.compose.material3.Icon(
                    androidx.compose.material.icons.Icons.Outlined.Close, "Remove", tint = Muted,
                    modifier = Modifier.clickable { Core.searches.remove(q) },
                )
            }
        }
    }
}

@Composable
private fun ReleaseList(list: List<EpisodeRelease>, onOpen: (String, String) -> Unit) {
    val groups = list.groupBy { dayKey(it.releasedAt) }
    val watchedIds by Core.history.watchedIds.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var starting by remember { mutableStateOf<String?>(null) }
    val now = System.currentTimeMillis()
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        groups.forEach { (_, eps) ->
            item(key = "h" + eps.first().releasedAt) {
                Text(
                    dayLabel(eps.first().releasedAt), color = Accent, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.padding(16.dp, 14.dp, 16.dp, 6.dp),
                )
            }
            items(eps, key = { it.videoId }) { e ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen("series", e.metaId) }.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(48.dp).height(72.dp).clip(RoundedCornerShape(6.dp)).background(Surface2)) {
                        AsyncImage(e.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.showName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(e.code, e.title).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            timeLabel(e.releasedAt) + (if (e.releasedAt > now) " · " + countdown(e.releasedAt - now) else ""),
                            fontSize = 12.sp, color = if (e.releasedAt > now) Accent else Muted,
                        )
                    }
                    when {
                        e.videoId in watchedIds -> androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.CheckCircle, "Watched", tint = Accent, modifier = Modifier.padding(12.dp))
                        e.releasedAt <= now -> androidx.compose.material3.IconButton(enabled = starting == null, onClick = {
                            // Straight to the episode: your download, or the best stream.
                            starting = e.videoId
                            scope.launch {
                                val meta = runCatching { MetaCache.load("series", e.metaId) }.getOrNull()
                                val video = meta?.videos?.find { it.id == e.videoId }
                                val problem = if (meta != null && video != null) TitleActions.playBest(meta, video) else "Couldn't load this episode"
                                problem?.let { Core.platform.toast(it) }
                                starting = null
                            }
                        }) {
                            if (starting == e.videoId) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
                            else androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.PlayCircle, "Play", tint = Accent)
                        }
                    }
                }
            }
        }
    }
}

internal fun dayKey(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

/** "Today", "Tomorrow", "Yesterday", or e.g. "Mon 30 Nov". */
fun dayLabel(ms: Long): String {
    val day = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance()
    fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    val tomorrow = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        sameDay(day, today) -> "Today"
        sameDay(day, tomorrow) -> "Tomorrow"
        sameDay(day, yesterday) -> "Yesterday"
        else -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(ms))
    }
}

private fun timeLabel(ms: Long): String = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(ms))

internal fun clockLabel(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

/** "in 45m", "in 5h", "in 3 days". */
private fun countdown(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 60 -> "in ${min.coerceAtLeast(1)}m"
        min < 48 * 60 -> "in ${min / 60}h"
        else -> "in ${min / (24 * 60)} days"
    }
}

/** Saves the upcoming episodes as an .ics file (opens in any calendar app). */
fun exportCalendar(releases: List<app.kinostash.android.data.EpisodeRelease>) {
    val ics = app.kinostash.android.data.CalendarExport.ics(releases, System.currentTimeMillis())
    Core.platform.exportFile(app.kinostash.android.data.CalendarExport.FILE_NAME, app.kinostash.android.data.CalendarExport.MIME, ics) { ok ->
        if (ok) Core.platform.toast("Saved. Open the file to add the episodes to your calendar; saving again later updates them.", long = true)
    }
}

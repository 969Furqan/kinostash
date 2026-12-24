@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kinostash.android.ui

import androidx.compose.foundation.layout.offset
import kotlinx.coroutines.async
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.animation.animateContentSize
import app.kinostash.android.Core
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.kinostash.android.data.current
import app.kinostash.android.data.nextIn
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.launch

/** Metadata shown on the detail screen, kept so the streams screen can label what it plays. */
object MetaCache {
    private class Kept(val meta: MetaDetail, val at: Long)
    // The 48 titles opened last (series carry every episode, so an unbounded cache grows big).
    private val map = object : LinkedHashMap<String, Kept>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>?) = size > 48
    }

    /** Details older than this are looked up again when they're next needed: episodes get added and their dates move. */
    private const val FRESH_MS = 30 * 60_000L
    /** Stands in for the clock in tests. */
    internal var now: () -> Long = System::currentTimeMillis

    fun put(m: MetaDetail) = put(m.type, m.id, m)
    private fun put(type: String, id: String, m: MetaDetail) { synchronized(map) { map["$type/$id"] = Kept(m, now()) } }

    /** The details kept for a title, however old: for showing something at once. [load] brings them up to date. */
    fun get(type: String, id: String): MetaDetail? = synchronized(map) { map["$type/$id"]?.meta }

    private fun fresh(type: String, id: String): MetaDetail? =
        synchronized(map) { map["$type/$id"] }?.takeIf { now() - it.at in 0 until FRESH_MS }?.meta

    private val loading = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<MetaDetail?>>()

    /**
     * The title's details: kept ones if they're recent, from a load already under way (started by
     * [prefetch]), or a fresh load; older ones when that fails. A failed load isn't remembered, so
     * trying again really tries again.
     */
    suspend fun load(type: String, id: String): MetaDetail? = fresh(type, id) ?: start(type, id).await() ?: get(type, id)

    /** [load] for something waiting to happen (Play): older details do when the new ones aren't in soon. */
    suspend fun soon(type: String, id: String, waitMs: Long = 1_500): MetaDetail? {
        val kept = get(type, id) ?: return load(type, id)
        return kotlinx.coroutines.withTimeoutOrNull(waitMs) { load(type, id) } ?: kept
    }

    /** Start loading a title's details now (a finger on its poster, the mouse resting on it). */
    fun prefetch(type: String, id: String) { if (fresh(type, id) == null) start(type, id) }

    /** Where a title is from, which an anime site doesn't say: those that go by its IMDb number do. (Its page doesn't wait for that; what it should sound like is only needed to play it.) */
    private fun origin(type: String, id: String, m: MetaDetail) {
        val tt = m.imdbId?.takeIf { m.countriesGuessed && it != id } ?: return
        Core.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val there = runCatching { Core.addons.meta(if (m.type == "movie") "movie" else "series", tt) }.getOrNull()?.takeIf { !it.countriesGuessed && it.countries.isNotEmpty() } ?: return@launch
            synchronized(map) {
                for (key in setOf("$type/$id", "${m.type}/${m.id}")) map[key]?.let { map[key] = Kept(it.meta.copy(countries = there.countries, countriesGuessed = false), it.at) }
            }
        }
    }

    private fun start(type: String, id: String): kotlinx.coroutines.Deferred<MetaDetail?> {
        val key = "$type/$id"
        // Started only once it's in the map, so finishing always removes it (a failure isn't kept).
        val d = loading.computeIfAbsent(key) {
            Core.appScope.async(kotlinx.coroutines.Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                // Under the id asked for as well, if the addon gives the title another: that's the one looked up here.
                try { Core.addons.meta(type, id)?.also { put(it); if (it.type != type || it.id != id) put(type, id, it); origin(type, id, it) } } finally { loading.remove(key) }
            }
        }
        d.start()
        return d
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(type: String, id: String, onBack: () -> Unit, onPickVideo: (videoId: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var meta by remember { mutableStateOf(MetaCache.get(type, id)) }
    // Likely to play something from here: have the streaming server up before Play is pressed.
    LaunchedEffect(Unit) { Core.warmUp() }
    var failed by remember { mutableStateOf(false) }
    // Only this title's history and downloads: other titles' progress ticks don't redraw this page.
    val history by Core.history.entries.collectDerived(id) { all -> all.filter { it.metaId == id } }
    val downloads by OfflineDownloads.store.items.collectDerived(id) { all -> all.filter { it.metaId == id || it.videoId?.startsWith(id) == true } }
    val library by Core.library.items.collectAsState()
    var episodeMenu by remember { mutableStateOf<Video?>(null) }
    // Planning a watch night for one episode (its id), then the dialog.
    var planNightFor by remember { mutableStateOf<String?>(null) }
    planNightFor?.let { vid -> PlanNightDialog(type, id, vid) { planNightFor = null } }
    var forGroup by remember { mutableStateOf<((String) -> Unit)?>(null) }
    var titleMenu by remember { mutableStateOf(false) }
    var seasonMenu by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var downloadMenu by remember { mutableStateOf(false) }
    var nextCountDialog by remember { mutableStateOf(false) }
    var epFilter by remember { mutableStateOf(runCatching { EpisodeFilter.valueOf(Core.settings.episodeFilter) }.getOrDefault(EpisodeFilter.ALL)) }
    var epSort by remember { mutableStateOf(runCatching { EpisodeSort.valueOf(Core.settings.episodeSort) }.getOrDefault(EpisodeSort.NUMBER_ASC)) }
    val preparing by TitleActions.preparing.collectAsState()
    val hintSeen = remember { Core.settings.episodeHintSeen }

    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(type, id, attempt) {
        failed = false
        // What was kept from before shows at once; anything new (an episode added since) follows.
        val m = MetaCache.load(type, id)
        if (m != null) meta = m else if (meta == null) failed = true
    }
    OnReconnect { if (meta == null) attempt++ }
    val m = meta
    val tint = TitleTint.remember(m?.poster ?: m?.background)
    val accent by androidx.compose.animation.animateColorAsState(tint ?: Accent, androidx.compose.animation.core.tween(600), label = "tint")
    if (m == null) {
        if (!failed) { DetailSkeleton(wide = false); return }
        Column(Modifier.fillMaxSize()) {
            IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            EmptyState(Icons.Outlined.CloudOff, "Couldn't load this title", "Check your connection, or your addons may be down.",
                action = { androidx.compose.material3.OutlinedButton(onClick = { attempt++ }) { Text("Try again", color = Accent) } })
        }
        return
    }

    val isSeries = m.videos.any { it.season != null } || type == "series"
    val seasons = remember(m) { m.videos.mapNotNull { it.season }.distinct().sortedBy { if (it == 0) Int.MAX_VALUE else it } }
    val lastWatched = history.filter { it.metaId == m.id }.maxByOrNull { it.updatedAt }
    // (You may have watched on elsewhere a moment ago.)
    LaunchedEffect(m.id) { Core.stremioSync.look(m.id) }
    val watchedIds = remember(history, m.id) { history.filter { it.metaId == m.id && it.watched }.map { it.videoId }.toSet() }
    // Per season: (watched, aired) episode counts, for the markers on the season chips.
    val seasonProgress = remember(m, watchedIds) {
        val now = System.currentTimeMillis()
        seasons.associateWith { s ->
            val aired = m.videos.filter { it.season == s && (it.releasedAt ?: 0) <= now }
            aired.count { it.id in watchedIds } to aired.size
        }
    }
    /** The next unwatched episode, after the one you watched last. */
    fun upNext(): Video? {
        val out = m.videos.filter { (it.season ?: 1) > 0 && (it.releasedAt ?: 0) <= System.currentTimeMillis() }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        val next = history.filter { it.metaId == m.id }.nextIn(out.map { it.id })
        return if (next != null) out.firstOrNull { it.id == next } else out.firstOrNull().takeIf { watchedIds.isEmpty() }
    }
    // Open on the season it's in.
    var season by rememberSaveable(m.id) {
        mutableStateOf(
            upNext()?.season ?: m.videos.find { it.id == lastWatched?.videoId }?.season
                ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull() ?: 1,
        )
    }
    val inLibrary = library.any { it.id == m.id }
    val libItem = LibraryItem(m.id, type, m.name, m.poster, System.currentTimeMillis())
    fun open(videoId: String) { if (!TitleActions.playIfDownloaded(videoId)) onPickVideo(videoId) }
    fun toast(s: String) = Core.platform.toast(s)
    val selecting = selected.isNotEmpty()
    fun toggle(v: Video) { selected = if (v.id in selected) selected - v.id else selected + v.id; Core.settings.episodeHintSeen = true }
    PlatformBackHandler(enabled = selecting) { selected = emptySet() }
    val seasonEpisodes = m.videos.filter { it.season == season || seasons.isEmpty() }
    fun airedOf(list: List<Video>) = list.filter { (it.releasedAt ?: 0) <= System.currentTimeMillis() }
    fun watched(v: Video) = v.id in watchedIds
    /** Aired, unwatched episodes not downloaded or queued yet, in viewing order (specials last). */
    fun unwatchedOf(list: List<Video>) = airedOf(list)
        .filter { !watched(it) && TitleActions.downloaded(it.id, downloads) == null && TitleActions.downloading(it.id, downloads) == null }
        .sortedWith(compareBy({ if ((it.season ?: 1) == 0) Int.MAX_VALUE else it.season ?: 1 }, { it.episode ?: 0 }))
    /** Unwatched episodes from where you are in the series onwards (after your last watched episode). */
    fun nextUnwatched(): List<Video> {
        val ordered = m.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        val next = upNext() ?: return emptyList()
        return unwatchedOf(ordered.dropWhile { it.id != next.id })
    }

    val logo = m.logo ?: Artwork.logo(m.id)
    var logoFailed by remember(m.id) { mutableStateOf(false) }
    PageAccent(if (tint != null) accent else null) {
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = if (selecting) 96.dp else 24.dp)) {
        item {
            val named = logo == null || logoFailed
            // Without a picture (a link's own page): only as high as the buttons on top, and the logo if there is one.
            Box(Modifier.fillMaxWidth().height(if (m.background != null || m.poster != null) 320.dp else if (named) 68.dp else 152.dp)) {
                AsyncImage(m.background ?: m.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Surface1))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Bg.copy(alpha = 0.53f), 0.25f to Color.Transparent, 0.6f to Bg.copy(alpha = 0.4f), 1f to Bg)))
                if (tint != null) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 0.85f to accent.copy(alpha = 0.16f), 1f to Color.Transparent)))
                // The title's logo on the backdrop (its name below stays as text when there's none).
                if (!named) AsyncImage(
                    logo, m.name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
                    onError = { logoFailed = true },
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 8.dp).height(88.dp).widthIn(max = 280.dp),
                )
                IconButton(onClick = onBack, modifier = Modifier.padding(8.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Color.White)
                }
                IconButton(onClick = { titleMenu = true }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Icon(Icons.Outlined.MoreVert, "More", tint = Color.White)
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (logo == null || logoFailed) Text(m.name, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { titleMenu = true }))
                Text(
                    listOfNotNull(m.releaseInfo, m.runtime, m.imdbRating?.let { "★ $it IMDb" }, m.genres.take(3).joinToString(", ").ifBlank { null })
                        .joinToString("  ·  "),
                    color = Muted, fontSize = 13.sp,
                )
                // Wraps onto a second line with large text instead of squeezing the last button.
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { if (inLibrary) LibraryUndo.remove(m.id) else Core.library.add(libItem) }) {
                        Icon(if (inLibrary) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd, null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (inLibrary) "In library" else "Add to library", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(onClick = { categories = true }) {
                        Icon(Icons.Outlined.Label, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Categories", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { Core.platform.shareText(m.name, ShareTitle.text(m.name, m.releaseInfo, m.id)) },
                        contentPadding = PaddingValues(horizontal = 14.dp),
                    ) { Icon(Icons.Outlined.Share, "Share") }
                }
                RatingStars(m.id, Modifier.offset(x = (-5).dp))
                if (isSeries) {
                    val now = System.currentTimeMillis()
                    m.videos.firstOrNull { (it.releasedAt ?: 0) > now && (it.season ?: 1) > 0 }?.let { next ->
                        Text(
                            "Next episode: S${next.season}E${next.episode} · ${dayLabel(next.releasedAt!!)} · ${formatRelease(next.releasedAt!!)}",
                            color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        )
                    } ?: m.status?.let { Text("Status: $it", color = Muted, fontSize = 13.sp) }
                }
            }
        }
        if (!isSeries) {
            // The movie itself as an entry: progress, watched, downloaded, play/download.
            item {
                val d = TitleActions.downloaded(m.id, downloads)
                val left = DownloadNow.of(TitleActions.unfinished(m.id, downloads))
                val h = history.find { it.videoId == m.id }
                // Fetch the streams now (unless it's downloaded), so Play starts without waiting on the addons.
                LaunchedEffect(m.id, d == null) { if (d == null) Core.addons.prefetchStreams(m.type, m.id) }
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Play: the downloaded copy or the best stream at once. Choose stream: the full list.
                    val starting = m.id in preparing
                    ButtonPair(gap = 10.dp) {
                        Button(
                            onClick = { scope.launch { TitleActions.playBest(m, null)?.let(::toast) } },
                            enabled = !starting,
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                        ) {
                            if (starting) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color(0xFF1C1300))
                            else Icon(Icons.Outlined.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when {
                                    starting -> "Finding a stream…"
                                    d != null -> "Play downloaded"
                                    h != null && h.begun -> listOfNotNull("Resume", timeLeft(h)).joinToString(" · ")
                                    else -> "Play"
                                },
                                maxLines = 1,
                            )
                        }
                        androidx.compose.material3.OutlinedButton(onClick = { onPickVideo(m.id) }) {
                            Text("Choose stream", color = accent, maxLines = 1)
                        }
                    }
                    EntryRow(
                        thumbnail = m.background ?: m.poster,
                        title = m.name,
                        subtitle = listOfNotNull(m.runtime, m.releaseInfo).joinToString(" · ").ifBlank { null },
                        progress = h?.let { if (it.over) 1f else it.progress },
                        watched = h?.watched == true,
                        downloaded = d != null,
                        download = left?.words,
                        onClick = { open(m.id) },
                        onLongClick = { titleMenu = true },
                        trailing = {
                            if (d == null) IconButton(onClick = { tapDownload(left) { scope.launch { toast(TitleActions.autoDownload(m, null)) } } }) {
                                DownloadIcon(left, start = "Download best quality")
                            }
                        },
                    )
                }
            }
        }
        if (!isSeries) item(key = "about") { AboutTitle(m) }
        if (isSeries) {
            // Continue: the episode in progress, else the next after the last watched, else the first.
            item(key = "continue") {
                val at = history.filter { it.metaId == m.id }.current()
                val resume = at?.let { e -> m.videos.find { it.id == e.videoId } }
                val target = resume ?: remember(m, watchedIds, at) { upNext() }
                // Fetch its streams now, so Play (or the stream list) doesn't wait on the addons.
                LaunchedEffect(target?.id) { target?.let { Core.addons.prefetchStreams(m.type, it.id) } }
                if (target != null) {
                    val code = listOfNotNull(target.season?.let { "S$it" }, target.episode?.let { "E$it" }).joinToString("")
                    val starting = target.id in preparing
                    ButtonPair(Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), gap = 10.dp) {
                        Button(
                            onClick = { scope.launch { TitleActions.playBest(m, target)?.let(::toast) } },
                            enabled = !starting,
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                        ) {
                            if (starting) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color(0xFF1C1300))
                            else Icon(Icons.Outlined.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when {
                                    starting -> "Finding a stream…"
                                    target == resume -> listOfNotNull("Resume $code", at?.let { timeLeft(it) }).joinToString(" · ")
                                    target.id in watchedIds || watchedIds.isEmpty() -> "Play $code"
                                    else -> "Next: $code"
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        androidx.compose.material3.OutlinedButton(onClick = { onPickVideo(target.id) }) {
                            Text("Streams", color = accent, maxLines = 1)
                        }
                    }
                }
            }
            item(key = "about") { AboutTitle(m, Modifier.padding(top = 12.dp)) }
            if (m.type != "movie" && m.videos.isNotEmpty()) item(key = "together") { TogetherCard(m, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val seasonRow = androidx.compose.foundation.lazy.rememberLazyListState()
                    LaunchedEffect(m.id) { seasons.indexOf(season).takeIf { it > 0 }?.let { seasonRow.scrollToItem(it) } }
                    LazyRow(
                        state = seasonRow,
                        contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f).fadeEnd(),
                    ) {
                        items(seasons) { s ->
                            val (done, total) = seasonProgress[s] ?: (0 to 0)
                            val complete = total > 0 && done == total
                            FilterChip(
                                selected = s == season, onClick = { season = s },
                                label = {
                                    Text(
                                        (if (s == 0) "Specials" else "Season $s") + if (!complete && done > 0) " · $done/$total" else "",
                                        color = if (complete && s != season) Muted else Color.Unspecified,
                                    )
                                },
                                leadingIcon = when {
                                    complete -> { { Icon(Icons.Outlined.Check, "Watched", tint = Accent, modifier = Modifier.size(18.dp)) } }
                                    done > 0 -> { { Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Accent)) } }
                                    else -> null
                                },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { downloadMenu = true }) { Icon(Icons.Outlined.Download, "Download episodes", tint = Accent) }
                        androidx.compose.material3.DropdownMenu(downloadMenu, { downloadMenu = false }) {
                            val label = if (season == 0) "specials" else "season $season"
                            val unwatchedHere = unwatchedOf(seasonEpisodes)
                            val next = nextUnwatched()
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Next unwatched episodes…" + if (next.isEmpty()) " (none left)" else "") },
                                enabled = next.isNotEmpty(),
                                onClick = { downloadMenu = false; nextCountDialog = true },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Unwatched in $label (${unwatchedHere.size})") },
                                enabled = unwatchedHere.isNotEmpty(),
                                onClick = { downloadMenu = false; TitleActions.queueDownloads(m, unwatchedHere) },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Whole $label (${airedOf(seasonEpisodes).size})") },
                                onClick = { downloadMenu = false; TitleActions.queueDownloads(m, airedOf(seasonEpisodes)) },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Select episodes…") },
                                onClick = { downloadMenu = false; selected = airedOf(seasonEpisodes).take(1).map { it.id }.toSet() },
                            )
                            NewEpisodesItem(m) { downloadMenu = false }
                        }
                    }
                    IconButton(onClick = { seasonMenu = true }) { Icon(Icons.Outlined.MoreVert, "Season options") }
                }
            }
            // A how-to until you've used it once.
            if (!selecting && !hintSeen) item {
                Text(
                    "Long-press an episode for options, or choose Select to download several at once.",
                    color = Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
            val shown = seasonEpisodes.filter { v ->
                when (epFilter) {
                    EpisodeFilter.ALL -> true
                    EpisodeFilter.UNWATCHED -> !watched(v)
                    EpisodeFilter.WATCHED -> watched(v)
                    EpisodeFilter.DOWNLOADED -> TitleActions.downloaded(v.id, downloads) != null
                    EpisodeFilter.NOT_DOWNLOADED -> TitleActions.downloaded(v.id, downloads) == null
                }
            }.let { list ->
                when (epSort) {
                    EpisodeSort.NUMBER_ASC -> list.sortedBy { it.episode ?: 0 }
                    EpisodeSort.NUMBER_DESC -> list.sortedByDescending { it.episode ?: 0 }
                    EpisodeSort.DATE_OLDEST -> list.sortedBy { it.releasedAt ?: Long.MAX_VALUE }
                    EpisodeSort.DATE_NEWEST -> list.sortedByDescending { it.releasedAt ?: 0 }
                    EpisodeSort.TITLE -> list.sortedBy { it.title.lowercase() }
                    EpisodeSort.UNWATCHED_FIRST -> list.sortedWith(compareBy({ watched(it) }, { it.episode ?: 0 }))
                }
            }
            item {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var filterOpen by remember { mutableStateOf(false) }
                    var sortOpen by remember { mutableStateOf(false) }
                    Box {
                        FilterChip(epFilter != EpisodeFilter.ALL, { filterOpen = true }, { Text(epFilter.label) },
                            leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(18.dp)) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
                        androidx.compose.material3.DropdownMenu(filterOpen, { filterOpen = false }) {
                            EpisodeFilter.entries.forEach { f ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(f.label, fontWeight = if (f == epFilter) FontWeight.Bold else null) },
                                    onClick = { epFilter = f; Core.settings.episodeFilter = f.name; filterOpen = false },
                                )
                            }
                        }
                    }
                    Box {
                        FilterChip(false, { sortOpen = true }, { Text(epSort.label) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, null, Modifier.size(18.dp)) })
                        androidx.compose.material3.DropdownMenu(sortOpen, { sortOpen = false }) {
                            EpisodeSort.entries.forEach { o ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(o.label, fontWeight = if (o == epSort) FontWeight.Bold else null) },
                                    onClick = { epSort = o; Core.settings.episodeSort = o.name; sortOpen = false },
                                )
                            }
                        }
                    }
                    Text(
                        if (shown.size == seasonEpisodes.size) "${shown.size} episodes" else "${shown.size} of ${seasonEpisodes.size}",
                        color = Muted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.align(Alignment.CenterVertically).padding(start = 4.dp),
                    )
                }
            }
            if (shown.isEmpty()) item {
                Text("No episodes match \"${epFilter.label}\" in this season.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
            }
            items(shown, key = { it.id }) { v ->
                val h = history.find { it.videoId == v.id }
                val d = TitleActions.downloaded(v.id, downloads)
                val left = DownloadNow.of(TitleActions.unfinished(v.id, downloads))
                val future = (v.releasedAt ?: 0) > System.currentTimeMillis()
                // Switching seasons or the episode filter crossfades the rows instead of swapping them in one frame.
                Box(motionItem().padding(horizontal = 16.dp, vertical = 5.dp)) {
                    EntryRow(
                        thumbnail = v.thumbnail,
                        title = "${v.episode ?: ""}. ${v.title}",
                        subtitle = v.releasedAt?.let { episodeDate(it) },
                        subtitleAccent = future,
                        overview = v.overview,
                        progress = h?.let { if (it.over) 1f else it.progress },
                        watched = h?.watched == true,
                        downloaded = d != null,
                        download = left?.words ?: if (v.id in preparing) FINDING else null,
                        onClick = { if (selecting) toggle(v) else open(v.id) },
                        onLongClick = { if (selecting) toggle(v) else { episodeMenu = v; Core.settings.episodeHintSeen = true } },
                        trailing = {
                            if (selecting) androidx.compose.material3.Checkbox(
                                checked = v.id in selected, onCheckedChange = { toggle(v) },
                                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = Accent),
                            )
                        },
                    )
                }
            }
        }
    }

    // Multi-select bar: pick episodes (across seasons too) and queue them all.
    if (selecting) {
        androidx.compose.material3.Surface(
            color = Surface2, shadowElevation = 8.dp,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                val airedHere = airedOf(seasonEpisodes); val allHere = airedHere.isNotEmpty() && airedHere.all { it.id in selected }
                TextButton(modifier = Modifier.capWidth(), onClick = {
                    selected = if (allHere) selected - seasonEpisodes.map { it.id }.toSet() else selected + airedHere.map { it.id }
                }) { Text(if (allHere) "Clear season" else "Select season", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                TextButton(modifier = Modifier.capWidth(), onClick = { selected = emptySet() }) { Text("Cancel", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                androidx.compose.material3.Button(modifier = Modifier.capWidth(), 
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent),
                    onClick = {
                        TitleActions.queueDownloads(m, m.videos.filter { it.id in selected })
                        selected = emptySet()
                    },
                ) { Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(4.dp)); Text("Download") }
            }
        }
    }
    }

    if (categories) CategoryDialog(libItem) { categories = false }
    if (nextCountDialog) {
        val next = nextUnwatched()
        var count by remember { mutableIntStateOf(minOf(3, next.size).coerceAtLeast(1)) }
        AlertDialog(
            onDismissRequest = { nextCountDialog = false },
            title = { Text("Download next unwatched") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Continues after your last watched episode, across seasons. ${next.size} available.", color = Muted, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(enabled = count > 1, onClick = { count-- }) { Text("−", fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        Text("$count", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
                        TextButton(enabled = count < next.size, onClick = { count++ }) { Text("+", fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 3, 5, 10).filter { it <= next.size }.forEach { n ->
                            FilterChip(count == n, { count = n }, { Text("$n") }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
                        }
                        FilterChip(count == next.size, { count = next.size }, { Text("All") }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
                    }
                    next.take(count).let { picked ->
                        Text(
                            "${TitleActions.label(picked.first()).substringBefore(" · ")} → ${TitleActions.label(picked.last()).substringBefore(" · ")}",
                            fontSize = 13.sp, color = Accent,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { nextCountDialog = false; TitleActions.queueDownloads(m, next.take(count)) }) {
                    Text("Download $count", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            dismissButton = { TextButton(onClick = { nextCountDialog = false }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
    if (titleMenu) TitleMenu(type, m.id, m.name, m.poster) { titleMenu = false }
    forGroup?.let { act -> PickGroupDialog("Download for which group?", onlyHosted = true) { g -> forGroup = null; if (g != null) act(g.id) } }
    if (seasonMenu) {
        val eps = m.videos.filter { it.season == season }
        val aired = eps.filter { (it.releasedAt ?: 0) <= System.currentTimeMillis() }
        AlertDialog(
            onDismissRequest = { seasonMenu = false },
            title = { Text(if (season == 0) "Specials" else "Season $season") },
            text = {
                Column {
                    MenuItem("Mark season as watched") { TitleActions.setWatched(m, aired, true); seasonMenu = false }
                    MenuItem("Mark season as not watched") { TitleActions.setWatched(m, eps, false); seasonMenu = false }
                    if (Core.groups.hostedFor(m.id).isNotEmpty()) MenuItem("Download season for a group…") {
                        seasonMenu = false; forGroup = { gid -> TitleActions.queueDownloads(m, aired, gid) }
                    }
                    MenuItem("Download season (${aired.size} episodes)") {
                        seasonMenu = false; TitleActions.queueDownloads(m, aired)
                    }
                    MenuItem("Download unwatched in this season") {
                        seasonMenu = false; TitleActions.queueDownloads(m, unwatchedOf(eps))
                    }
                    MenuItem("Download next unwatched…") { seasonMenu = false; nextCountDialog = true }
                    MenuItem("Download all seasons") {
                        seasonMenu = false; TitleActions.queueDownloads(m, TitleActions.aired(m))
                    }
                    MenuItem("Select episodes…") { seasonMenu = false; selected = aired.take(1).map { it.id }.toSet() }
                }
            },
            confirmButton = { TextButton(onClick = { seasonMenu = false }) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
    episodeMenu?.let { v ->
        val watched = v.id in watchedIds
        val d = TitleActions.downloaded(v.id, downloads)
        val left = DownloadNow.of(TitleActions.unfinished(v.id, downloads))
        AlertDialog(
            onDismissRequest = { episodeMenu = null },
            title = { Text(TitleActions.label(v)) },
            text = {
                Column {
                    if (d != null) MenuItem("Play downloaded copy") { episodeMenu = null; TitleActions.playIfDownloaded(v.id) }
                    MenuItem("Choose a stream") { episodeMenu = null; onPickVideo(v.id) }
                    MenuItem("Select (download several)") { selected = setOf(v.id); episodeMenu = null }
                    MenuItem(if (watched) "Mark as not watched" else "Mark as watched") { TitleActions.setWatched(m, listOf(v), !watched); episodeMenu = null }
                    MenuItem("Mark all before this as watched") {
                        val idx = m.videos.indexOf(v)
                        TitleActions.setWatched(m, m.videos.take(idx + 1).filter { (it.season ?: 1) > 0 }, true); episodeMenu = null
                    }
                    if (Core.groups.groupsFor(m.id).isNotEmpty()) MenuItem("Plan a watch night…") { episodeMenu = null; planNightFor = v.id }
                    if (Core.groups.hostedFor(m.id).isNotEmpty()) MenuItem("Download for a group…") {
                        episodeMenu = null; forGroup = { gid -> scope.launch { Core.platform.toast(TitleActions.autoDownload(m, v, gid)) } }
                    }
                    if (d == null) MenuItem(downloadAction(left, "Download (${Core.settings.quality.label.lowercase()})")) {
                        episodeMenu = null; tapDownload(left) { scope.launch { toast(TitleActions.autoDownload(m, v)) } }
                    }
                    (d?.id ?: left?.id)?.let { id -> MenuItem("Delete download") { OfflineDownloads.delete(id); episodeMenu = null } }
                }
            },
            confirmButton = { TextButton(onClick = { episodeMenu = null }) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
    }
}

/** While a copy of an episode is looked for, to play or to download it. */
const val FINDING = "Finding a stream…"

/** One playable entry (episode or movie): thumbnail, progress, watched / downloaded state. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryRow(
    thumbnail: String?,
    title: String,
    subtitle: String?,
    progress: Float?,
    watched: Boolean,
    downloaded: Boolean,
    /** How its download is doing, as long as it isn't here. */
    download: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    subtitleAccent: Boolean = false,
    overview: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Smaller on narrow phones, so the title keeps enough room to wrap between words.
        Box(Modifier.fillMaxWidth(0.34f).widthIn(max = 128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Surface2)) {
            AsyncImage(thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Row(Modifier.align(Alignment.TopEnd).padding(3.dp)) {
                if (downloaded) Badge(Icons.Outlined.DownloadDone, "Downloaded")
                if (watched) Badge(Icons.Outlined.Check, "Watched")
            }
            if (progress != null && progress > 0f) LinearProgressIndicator(
                progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter), color = Accent,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (watched) Muted else Color.Unspecified)
            subtitle?.let { Text(it, fontSize = 12.sp, color = if (subtitleAccent) Accent else Muted) }
            when {
                downloaded -> Text("Downloaded · plays offline", fontSize = 11.sp, color = Accent)
                download != null -> Text(if (download == FINDING) download else "$download · tap to watch now", fontSize = 11.sp, color = Accent)
                // What it's about, kept to two lines (none for what you've already watched).
                overview != null && !watched -> Text(overview, fontSize = 12.sp, color = MutedFaint, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
        if (downloaded) Icon(Icons.Outlined.PlayArrow, null, tint = Accent, modifier = Modifier.size(22.dp))
    }
}

enum class EpisodeFilter(val label: String) {
    ALL("All"), UNWATCHED("Not watched"), WATCHED("Watched"), DOWNLOADED("Downloaded"), NOT_DOWNLOADED("Not downloaded"),
}

enum class EpisodeSort(val label: String) {
    NUMBER_ASC("Episode 1 → last"), NUMBER_DESC("Last → episode 1"),
    DATE_NEWEST("Newest first"), DATE_OLDEST("Oldest first"),
    UNWATCHED_FIRST("Unwatched first"), TITLE("Title A–Z"),
}

/** Description (three lines, tap for all of it), director, cast and the trailer. */
@Composable
private fun AboutTitle(m: MetaDetail, modifier: Modifier = Modifier) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(m.id) { mutableStateOf(false) }
    var overflows by remember(m.id) { mutableStateOf(false) }
    Column(modifier.padding(horizontal = 16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        m.description?.let { d ->
            Text(
                d, fontSize = 14.sp, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
                modifier = Modifier.clickable(enabled = overflows || expanded) { expanded = !expanded },
            )
            if (overflows || expanded) Text(if (expanded) "Less" else "More", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { expanded = !expanded })
        }
        if (m.director.isNotEmpty()) Text("Director: " + m.director.take(3).joinToString(", "), color = Muted, fontSize = 13.sp)
        if (m.cast.isNotEmpty()) Text("Cast: " + m.cast.take(if (expanded) 12 else 6).joinToString(", "), color = Muted, fontSize = 13.sp, maxLines = if (expanded) 4 else 2, overflow = TextOverflow.Ellipsis)
        m.trailerYt?.let { yt ->
            androidx.compose.material3.TextButton(onClick = { Core.platform.openUrl("https://www.youtube.com/watch?v=$yt") }, contentPadding = PaddingValues(0.dp)) {
                Icon(Icons.Outlined.Movie, null, tint = Accent, modifier = Modifier.size(18.dp))
                Text("  Watch trailer", color = Accent)
            }
        }
    }
}

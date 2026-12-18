package app.kinostash.android.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.Video
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.HomeRows
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/**
 * A title's page (Crunchyroll's series page on TV): the backdrop with the name, facts and summary
 * on the left, one button that does the obvious thing (Play, Start watching S1 E1, Resume S2 E4),
 * My List, and for series the seasons and their episodes below. The copy to play is picked for you
 * by your quality setting; "Other copies" lists them all.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TvDetail(ref: TitleRef, nav: TvNav) {
    var meta by remember(ref) { mutableStateOf(MetaCache.get(ref.type, ref.id)) }
    var failed by remember(ref) { mutableStateOf(false) }
    LaunchedEffect(ref) {
        val m = runCatching { MetaCache.load(ref.type, ref.id) }.getOrNull()
        if (m != null) meta = m else if (meta == null) failed = true
    }
    // Focus stays on this page while it's open (the page under it can't be reached).
    Box(Modifier.fillMaxSize().background(Bg).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()) {
        val m = meta
        when {
            m != null -> DetailBody(m, nav)
            failed -> EmptyNote("Couldn't load this title", "Its addon didn't answer. Press Back and try again.", Modifier.padding(48.dp))
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun DetailBody(m: MetaDetail, nav: TvNav) {
    val isSeries = m.type != "movie" && m.videos.isNotEmpty()
    val history by Core.history.entries.collectAsState()
    val watchedIds by Core.history.watchedIds.collectAsState()
    val library by Core.library.items.collectAsState()
    val preparing by app.kinostash.android.ui.TitleActions.preparing.collectAsState()
    val scope = rememberCoroutineScope()
    var sourcesFor by remember { mutableStateOf<Video?>(null) }
    var sourcesOpen by remember { mutableStateOf(false) }

    // What the big button plays: the episode in progress, else the one after the last watched, else the first.
    val ordered = remember(m) { m.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 })) }
    val lastWatched = remember(history, m.id) { history.filter { it.metaId == m.id }.maxByOrNull { it.updatedAt } }
    val resume = lastWatched?.takeIf { !it.finished && it.positionMs > 30_000 }?.let { e -> m.videos.find { it.id == e.videoId } }
    val target: Video? = if (!isSeries) null else resume ?: remember(ordered, watchedIds) {
        val now = System.currentTimeMillis()
        val lastIdx = ordered.indexOfLast { it.id in watchedIds }
        ordered.drop(lastIdx + 1).firstOrNull { (it.releasedAt ?: 0) <= now } ?: ordered.firstOrNull { (it.releasedAt ?: 0) <= now }
    }
    val playId = target?.id ?: m.id
    LaunchedEffect(playId) { Core.addons.prefetchStreams(m.type, playId) }
    val movieEntry = if (!isSeries) history.find { it.videoId == m.id } else null

    val playLabel = when {
        playId in preparing -> "Finding a stream…"
        !isSeries -> movieEntry?.takeIf { !it.finished && it.positionMs > 30_000 }?.let { listOfNotNull("Resume", timeLeft(it.positionMs, it.durationMs)).joinToString(" · ") } ?: "Play"
        target == null -> "Nothing out yet"
        target == resume -> "Resume ${code(target)}" + (lastWatched?.let { timeLeft(it.positionMs, it.durationMs) }?.let { " · $it" } ?: "")
        lastWatched == null -> "Start watching ${code(target)}"
        else -> "Continue with ${code(target)}"
    }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }

    Box(Modifier.fillMaxSize()) {
        Backdrop(m.background ?: m.poster)
        // Moving down into the episodes slides the page up so they're in full view; up again brings it back.
        var inEpisodes by remember { mutableStateOf(false) }
        var headH by remember { mutableStateOf(0) }
        var epH by remember { mutableStateOf(0) }
        var screenH by remember { mutableStateOf(0) }
        val density = LocalDensity.current
        val lift = if (inEpisodes) (headH + epH + with(density) { 110.dp.roundToPx() } - screenH).coerceAtLeast(0) else 0
        val shift by androidx.compose.animation.core.animateIntAsState(lift, label = "lift")
        Box(Modifier.fillMaxSize().onSizeChanged { screenH = it.height })
        // Taller than the screen when it needs to be (not squeezed to fit): it slides instead.
        Column(
            Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).offset { androidx.compose.ui.unit.IntOffset(0, -shift) }.padding(top = 56.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Box(Modifier.onSizeChanged { headH = it.height }) {
                    Column(Modifier.padding(horizontal = 56.dp).width(640.dp)) {
                        TitleArt(m.logo, m.name, logoHeight = 96.dp, textSize = 40.sp, width = 600.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            factsLine(m.releaseInfo, m.imdbRating?.let { "★ $it" }, m.runtime, if (isSeries) seasonsLabel(m) else null, m.genres.take(3).joinToString(", ")),
                            color = Color(0xFFCFD2D9), fontSize = 15.sp, maxLines = 1,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(m.description.orEmpty(), color = Muted, fontSize = 16.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(24.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvButton(playLabel, Modifier.focusRequester(playFocus), icon = Icons.Outlined.PlayArrow, primary = true) {
                                if (playId in preparing || (isSeries && target == null)) return@TvButton
                                scope.launch { TitleActions.playBestOrSay(m, target) }
                            }
                            val inList = library.any { it.id == m.id }
                            TvButton(if (inList) "In My List" else "My List", icon = if (inList) Icons.Outlined.Check else Icons.Outlined.Add) {
                                toggleMyList(m.type, m.id, m.name, m.poster)
                            }
                            // A series with nothing out yet has no episode to find copies of.
                            if (!(isSeries && target == null)) TvButton("Other copies", icon = Icons.Outlined.Tune) { sourcesFor = target; sourcesOpen = true }
                        }
                        if (m.cast.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            Text("Starring " + m.cast.take(4).joinToString(", "), color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
            }
            if (isSeries) Box(Modifier.onSizeChanged { epH = it.height }.onFocusChanged { inEpisodes = it.hasFocus }) {
                Episodes(m, ordered, target, watchedIds, history, onPlay = { v -> scope.launch { TitleActions.playBestOrSay(m, v) } }) { v -> sourcesFor = v; sourcesOpen = true }
            }
        }
        if (sourcesOpen) SourcesPanel(m, sourcesFor) { sourcesOpen = false }
    }
}

private fun code(v: Video) = listOfNotNull(v.season?.let { "S$it" }, v.episode?.let { "E$it" }).joinToString(" ").ifBlank { v.title }

private fun seasonsLabel(m: MetaDetail): String? {
    val n = m.videos.mapNotNull { it.season }.filter { it > 0 }.distinct().size
    return if (n <= 1) null else "$n seasons"
}

/** Season tabs, then that season's episodes as cards; it opens on the season of the episode you're up to. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Episodes(
    m: MetaDetail,
    ordered: List<Video>,
    target: Video?,
    watchedIds: Set<String>,
    history: List<app.kinostash.android.data.WatchEntry>,
    onPlay: (Video) -> Unit,
    onSources: (Video) -> Unit,
) {
    val seasons = remember(m) { m.videos.mapNotNull { it.season }.distinct().sortedWith(compareBy { if (it == 0) Int.MAX_VALUE else it }) }
    var season by remember(m.id) { mutableStateOf(target?.season ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull()) }
    val episodes = remember(m, season) { m.videos.filter { it.season == season }.sortedBy { it.episode ?: 0 } }
    val lead = with(LocalDensity.current) { 56.dp.toPx() }
    Column {
        if (seasons.size > 1) {
            LazyRow(contentPadding = PaddingValues(horizontal = 56.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(seasons) { s ->
                    // Moving onto a season shows its episodes; no need to press it.
                    SeasonChip(if (s == 0) "Specials" else "Season $s", selected = s == season) { season = s }
                }
            }
            Spacer(Modifier.height(18.dp))
        } else RowTitle("Episodes", Modifier.padding(start = 56.dp))
        // A new season starts at its first episode (or the one to resume, when it's in that season).
        val rowState = remember(season) { androidx.compose.foundation.lazy.LazyListState(episodes.indexOfFirst { it.id == target?.id }.coerceAtLeast(0)) }
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll(lead)) {
            LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                itemsIndexed(episodes, key = { _, v -> v.id }) { _, v ->
                    val entry = history.find { it.videoId == v.id }
                    val out = (v.releasedAt ?: 0) <= System.currentTimeMillis()
                    WideCard(
                        listOfNotNull(v.episode?.let { "E$it" }, v.title.takeIf { it.isNotBlank() }).joinToString(" · "),
                        v.thumbnail ?: m.background,
                        width = 280.dp,
                        caption = when {
                            !out -> v.releasedDate?.let { "Out $it" } ?: "Not out yet"
                            entry != null && !entry.finished && entry.positionMs > 30_000 -> timeLeft(entry.positionMs, entry.durationMs)
                            else -> v.overview?.take(80)
                        },
                        progress = entry?.takeIf { !it.finished }?.progress,
                        watched = v.id in watchedIds,
                        // Long press: pick the copy yourself.
                        onLongClick = { onSources(v) },
                    ) { if (out) onPlay(v) else Core.platform.toast("This episode isn't out yet") }
                }
            }
        }
        Text("Hold OK on an episode to choose its copy", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 56.dp, top = 6.dp))
    }
}

@Composable
private fun SeasonChip(label: String, selected: Boolean, onSelect: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onSelect() }
    Text(
        label,
        color = if (focused) Color(0xFF111111) else if (selected) Color.White else Muted,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        fontSize = 16.sp,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else if (selected) Color(0x33FFFFFF) else Color.Transparent)
            .clickable(interactionSource = source, indication = null, onClick = onSelect)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    )
}


/**
 * Every copy of [video] (or the movie), best first, in a panel on the right. Shows quality, size and
 * how well shared each is; choosing one plays it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SourcesPanel(m: MetaDetail, video: Video?, onClose: () -> Unit) {
    val videoId = video?.id ?: m.id
    var streams by remember(videoId) { mutableStateOf<List<StreamItem>?>(null) }
    var more by remember(videoId) { mutableStateOf(true) }
    LaunchedEffect(videoId) {
        Core.addons.streamsFlow(m.type, videoId).collect { p ->
            val playable = p.items.filter { it.isPlayable }.sortedWith(StreamPicker.LIST_ORDER)
            if (playable.isNotEmpty() || p.complete) streams = playable
            more = !p.complete
        }
    }
    val label = video?.let { app.kinostash.android.ui.TitleActions.label(it) }
    SidePanel(title = listOfNotNull("Copies", label?.substringBefore(" · ")).joinToString(" · "), onClose = onClose) {
        val list = streams
        when {
            list == null -> item { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(color = Accent, modifier = Modifier.width(22.dp).height(22.dp)); Spacer(Modifier.width(12.dp)); Text("Asking your addons…", color = Muted) } }
            list.isEmpty() -> item { Text("No copies found. Add a stream addon (e.g. Torrentio) in Settings › Addons.", color = Muted) }
            else -> {
                if (more) item { Text("More are still coming in…", color = Muted, fontSize = 13.sp) }
                items(list, key = { "${it.infoHash ?: it.url ?: it.name}#${it.fileIdx}" }) { s ->
                    PanelRow(
                        title = listOfNotNull(VideoQuality.label(s.quality), s.sizeLabel, app.kinostash.android.data.StreamLabels.healthLabel(s.seeders)).joinToString("  ·  ").ifBlank { s.name.lineSequence().first() },
                        subtitle = listOfNotNull(s.addonName, s.tags.take(3).joinToString(" ").ifBlank { null }, s.filename ?: s.description.lineSequence().firstOrNull()).joinToString("  ·  "),
                    ) {
                        onClose()
                        Core.player.play(
                            PlayRequest(
                                stream = s, title = listOfNotNull(m.name, label).joinToString(" · "), metaType = m.type, metaId = m.id,
                                videoId = videoId, metaName = m.name, poster = m.poster, label = label,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** A panel sliding over the right of the screen; Back closes it, and focus stays in it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SidePanel(title: String, onClose: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    BackHandler(onBack = onClose)
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color(0x99000000))) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(520.dp).background(Color(0xFF15161B))
                .focusRequester(first)
                .focusProperties { exit = { FocusRequester.Cancel } }
                .focusGroup()
                .padding(28.dp),
        ) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(50); runCatching { first.requestFocus() } }
}

/** One choice in a [SidePanel]. */
@Composable
fun PanelRow(title: String, subtitle: String? = null, selected: Boolean = false, onClick: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color.White else if (selected) Color(0x26FFFFFF) else Color(0x0FFFFFFF))
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = if (focused) Color(0xFF111111) else Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (selected) Text("✓", color = if (focused) Color(0xFF111111) else Accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        subtitle?.takeIf { it.isNotBlank() }?.let { Text(it, color = if (focused) Color(0xFF444444) else Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}

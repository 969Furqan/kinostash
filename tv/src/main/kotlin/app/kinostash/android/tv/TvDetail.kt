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
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.current
import app.kinostash.android.data.nextIn
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.UniqueKeys
import app.kinostash.android.data.Video
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.Copies
import app.kinostash.android.ui.HomeRows
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.OnReconnect
import app.kinostash.android.ui.StreamsNotice
import app.kinostash.android.ui.rememberCopies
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
    var attempt by remember(ref) { mutableIntStateOf(0) }
    LaunchedEffect(ref, attempt) {
        failed = false
        val m = runCatching { MetaCache.load(ref.type, ref.id) }.getOrNull()
        if (m != null) meta = m else if (meta == null) failed = true
    }
    OnReconnect { if (meta == null) attempt++ }
    // Focus comes along at once: pressing OK again while it loads mustn't open the title twice.
    val keeper = remember { FocusKeeper() }
    LaunchedEffect(Unit) { keeper.hold() }
    // Focus stays on this page while it's open (the page under it can't be reached).
    Box(Modifier.fillMaxSize().background(Bg).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()) {
        keeper.Place(ready = false)
        val m = meta
        when {
            m != null -> DetailBody(m, nav, ref.videoId)
            failed -> Column(Modifier.padding(48.dp)) {
                EmptyNote("Couldn't load ${ref.name ?: "this title"}", "Its addon didn't answer. Check your connection and try again.")
                Spacer(Modifier.height(20.dp))
                val again = remember { FocusRequester() }
                TvButton("Try again", Modifier.focusRequester(again), primary = true) { keeper.hold(); attempt++ }
                LaunchedEffect(Unit) { runCatching { again.requestFocus() } }
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun DetailBody(m: MetaDetail, nav: TvNav, startAt: String?) {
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
    // (A link can be for one episode: that one, until you've watched something here since.)
    val opened = remember(m.id) { lastWatched?.updatedAt }
    val linked = startAt?.takeIf { lastWatched?.updatedAt == opened }?.let { id -> m.videos.find { it.id == id } }
    val at = remember(history, m.id) { history.filter { it.metaId == m.id }.current() }?.takeIf { linked == null || it.videoId == linked.id }
    val resume = at?.let { e -> m.videos.find { it.id == e.videoId } }
    // (You may have watched on elsewhere a moment ago.)
    LaunchedEffect(m.id) { Core.stremioSync.look(m.id) }
    val target: Video? = if (!isSeries) null else resume ?: linked ?: remember(ordered, watchedIds, lastWatched) {
        val out = ordered.filter { (it.releasedAt ?: 0) <= System.currentTimeMillis() }
        val next = history.filter { it.metaId == m.id }.nextIn(out.map { it.id })
        out.firstOrNull { it.id == next } ?: out.firstOrNull()
    }
    val playId = target?.id ?: m.id
    LaunchedEffect(playId) { Core.addons.prefetchStreams(m.type, playId) }
    val movieEntry = if (!isSeries) history.find { it.videoId == m.id } else null

    val playLabel = when {
        playId in preparing -> "Finding a stream…"
        !isSeries -> movieEntry?.takeIf { it.begun }?.let { listOfNotNull("Resume", timeLeft(it.positionMs, it.durationMs)).joinToString(" · ") } ?: "Play"
        target == null -> "Nothing out yet"
        target == resume -> "Resume ${code(target)}" + (at?.let { timeLeft(it.positionMs, it.durationMs) }?.let { " · $it" } ?: "")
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
    var season by androidx.compose.runtime.saveable.rememberSaveable(m.id) { mutableStateOf(target?.season ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull()) }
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
                            entry != null && entry.begun -> timeLeft(entry.positionMs, entry.durationMs)
                            else -> v.overview?.take(80)
                        },
                        progress = entry?.takeIf { !it.over }?.progress,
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
    val copies = rememberCopies(m.type, videoId)
    val sound = remember(copies.list) { app.kinostash.android.ui.TitleActions.sound(m, copies.list) }
    val label = video?.let { app.kinostash.android.ui.TitleActions.label(it) }
    SidePanel(title = listOfNotNull("Copies", label?.substringBefore(" · ")).joinToString(" · "), onClose = onClose, first = sound.order(copies.list).firstOrNull()?.key) {
        copies(copies, sound = sound, youTube = { app.kinostash.android.ui.Elsewhere.lookOnYouTube(m, video) }.takeIf { copies.list.isEmpty() }) { s ->
            onClose()
            Core.player.play(
                PlayRequest(
                    stream = s, title = listOfNotNull(m.name, label).joinToString(" · "), metaType = m.type, metaId = m.id,
                    videoId = videoId, metaName = m.name, poster = m.poster, label = label, byHand = true,
                ),
            )
        }
    }
}

/**
 * The rows of a panel to pick a copy from: each addon's as it answers, and which addons didn't. [playing]: the [StreamItem.key] of the one on now. Those that
 * don't sound as wished ([sound]) come last, and after them where else it can be watched. [youTube]: looks there, for when there's nothing.
 */
fun LazyListScope.copies(copies: Copies, playing: String? = null, sound: app.kinostash.android.data.SoundWish = app.kinostash.android.data.SoundWish.ANY, youTube: (() -> Unit)? = null, onPick: (StreamItem) -> Unit) {
    fun elsewhere() {
        if (copies.elsewhere.isEmpty()) return
        item(key = "elsewhere") { Text("Watch it elsewhere", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp)) }
        items(copies.elsewhere.size, key = { "at ${copies.elsewhere[it].page}" }) { i ->
            val s = copies.elsewhere[i]
            PanelRow(title = s.name.ifBlank { s.addonName }, subtitle = "Opens in another app  ·  " + app.kinostash.android.ui.Elsewhere.about(s), selected = false) { app.kinostash.android.ui.Elsewhere.open(s) }
        }
    }
    val list = sound.order(copies.list)
    if (list.isEmpty() && copies.loading) {
        item(key = "wait") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Accent, modifier = Modifier.width(22.dp).height(22.dp)); Spacer(Modifier.width(12.dp)); Text("Asking your addons…", color = Muted)
            }
        }
        return
    }
    if (list.isEmpty()) {
        item(key = "none") {
            val (head, body) = StreamsNotice.empty(copies.failed, copies.asking, copies.unlisted, copies.elsewhere.isNotEmpty())
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(head, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(body, color = Muted, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                TvButton("Try again", primary = true) { copies.again() }
                if (youTube != null) TvButton("Look on YouTube") { youTube() }
            }
        }
        elsewhere()
        return
    }
    if (copies.loading) item(key = "more") { Text("More are still coming in…", color = Muted, fontSize = 13.sp) }
    val keys = UniqueKeys.of(list) { it.key }
    itemsIndexed(list, key = { i, _ -> keys[i] }) { i, s ->
        val on = s.key == playing
        app.kinostash.android.ui.SoundHeading(sound, list, i)
        PanelRow(
            title = listOfNotNull(VideoQuality.label(s.quality), s.sizeLabel, app.kinostash.android.data.StreamLabels.healthLabel(s.seeders)).joinToString("  ·  ").ifBlank { s.name.lineSequence().first() },
            subtitle = listOfNotNull(if (on) "Playing now" else null, if (app.kinostash.android.data.DeviceFormats.plays(s)) null else "Won't play on this TV", s.other, sound.label(s), sound.subtitles(s), s.addonName, s.tags.take(3).joinToString(" ").ifBlank { null }, s.filename ?: s.description.lineSequence().firstOrNull()).joinToString("  ·  "),
            selected = on,
        ) { onPick(s) }
    }
    StreamsNotice.missing(copies.failed, copies.asking)?.let { note ->
        item(key = "missing") {
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(note, color = Muted, fontSize = 14.sp)
                TvButton("Try again") { copies.again() }
            }
        }
    }
    elsewhere()
}

/**
 * A panel sliding over the right of the screen. Focus moves into it as soon as it has something to
 * move to and stays there; Back closes it and goes back to what it was opened from. [first] is what
 * its first row stands for: when better rows come in above, focus moves up to the new first one,
 * until you've moved it yourself. With [start], focus goes to the row that has it instead (the choice
 * that's on, so pressing OK once too often changes nothing).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SidePanel(title: String, onClose: () -> Unit, first: Any? = null, start: FocusRequester? = null, content: LazyListScope.() -> Unit) {
    BackHandler(onBack = onClose)
    ReturnFocus()
    val keeper = remember { FocusKeeper() }
    val list = rememberLazyListState()
    var moved by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color(0x99000000))) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(520.dp).background(Color(0xFF15161B))
                .onPreviewKeyEvent { e -> if (keeper.inList && e.type == KeyEventType.KeyDown && (e.key == Key.DirectionDown || e.key == Key.DirectionUp)) moved = true; false }
                .focusProperties { exit = { FocusRequester.Cancel } }
                .focusGroup()
                .padding(28.dp),
        ) {
            keeper.Place(ready = true)
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            LazyColumn(
                Modifier.fillMaxSize().then(keeper.list), list,
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
            )
        }
    }
    // On opening, and when the row with focus goes away.
    LaunchedEffect(keeper.inList) { if (!keeper.inList) keeper.hold() }
    LaunchedEffect(first, start, start != null && keeper.inList) {
        if (first == null || moved || !keeper.inList) return@LaunchedEffect
        list.scrollToItem(0)
        withFrameNanos { }
        runCatching { (start ?: keeper.rows).requestFocus() }
    }
}

/** One choice in a [SidePanel]. */
@Composable
fun PanelRow(title: String, subtitle: String? = null, selected: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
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

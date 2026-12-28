@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kinostash.desktop.ui

import androidx.compose.foundation.layout.offset
import app.kinostash.android.ui.motionItem
import app.kinostash.android.ui.orWhiteInContrast
import app.kinostash.android.ui.capWidth
import app.kinostash.android.ui.ButtonPair
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Movie
import app.kinostash.android.ui.collectDerived
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.material.icons.outlined.ContentCopy
import app.kinostash.android.Core
import app.kinostash.android.data.current
import app.kinostash.android.data.nextIn
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.Video
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.AccentDim
import app.kinostash.android.ui.PageAccent
import app.kinostash.android.ui.CategoryDialog
import app.kinostash.android.ui.EpisodeFilter
import app.kinostash.android.ui.EpisodeSort
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.Surface1
import app.kinostash.android.ui.Surface2
import app.kinostash.android.ui.TitleActions
import app.kinostash.android.ui.formatRelease
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

private val QUALITIES = app.kinostash.android.data.VideoQuality.KEYS

/**
 * A title: backdrop with the details on the left, and on the right a panel with the seasons and
 * episodes (series) or the streams (movies). The seasons come first; picking one shows its episodes, and picking an
 * episode its streams. Back leads the same way: to the season you came from.
 */
@Composable
fun DetailPage(nav: DesktopNav, type: String, id: String, startAt: String? = null) {
    var meta by remember(id) { mutableStateOf(MetaCache.get(type, id)) }
    // Likely to play something from here: have the streaming server up before Play is pressed.
    LaunchedEffect(Unit) { Core.warmUp() }
    var failed by remember(id) { mutableStateOf(false) }
    var attempt by remember(id) { mutableStateOf(0) }
    LaunchedEffect(type, id, attempt) {
        failed = false
        // What was kept from before shows at once; anything new (an episode added since) follows.
        val m = MetaCache.load(type, id)
        if (m != null) meta = m else if (meta == null) failed = true
    }
    app.kinostash.android.ui.OnReconnect { if (meta == null) attempt++ }
    val m = meta ?: return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (failed) app.kinostash.android.ui.EmptyState(
            Icons.Outlined.CloudOff, "Couldn't load this title", "Check your connection, or your addons may be down.",
            action = { OutlinedButton(onClick = { attempt++ }) { Text("Try again", color = Accent) } },
        ) else app.kinostash.android.ui.DetailSkeleton(wide = true)
    }
    val tint = app.kinostash.android.ui.TitleTint.remember(m.poster ?: m.background)
    val accent by androidx.compose.animation.animateColorAsState(tint ?: Accent, androidx.compose.animation.core.tween(600), label = "tint")
    val isSeries = m.videos.any { it.season != null } || type == "series"
    var streamsFor by remember(id) { mutableStateOf(m.videos.find { it.id == startAt }) } // (a link can be for one episode)
    // The season that's open; null: the list of them. (Kept here: the panel itself goes away while an episode's streams or a film are shown.)
    val seasons = remember(m) { seasonsOf(m) }
    var open by rememberSaveable(id) { mutableStateOf(m.videos.find { it.id == startAt }?.season) }
    val season = open?.takeIf { it in seasons } ?: seasons.singleOrNull()
    fun streams(v: Video) { v.season?.let { open = it }; streamsFor = v }

    PageAccent(if (tint != null) accent else null) {
    Box(Modifier.fillMaxSize()) {
        AsyncImage(m.background ?: m.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(SideScrim))
        if (tint != null) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.45f to Color.Transparent, 1f to accent.copy(alpha = 0.18f))))
        Box(Modifier.fillMaxSize().background(app.kinostash.android.ui.Bg.copy(alpha = 0.4f)))
        Row(Modifier.fillMaxSize()) {
            Info(m, Modifier.weight(1f).fillMaxHeight(), onPlay = { v -> playOrPick(m, v, ::streams) }, onShowStreams = ::streams, accent = accent)
            Column(Modifier.width(460.dp).fillMaxHeight().background(Color(0xE617191F))) {
                val sf = streamsFor
                if (!isSeries) StreamsPanel(m, null, onBack = null)
                else if (sf != null) StreamsPanel(m, sf, onBack = { streamsFor = null })
                else if (season == null && seasons.isNotEmpty()) SeasonsPanel(m, seasons) { open = it }
                else EpisodesPanel(m, seasons, season ?: 1, onSeason = { open = it }, onPick = { v -> playOrPick(m, v, ::streams) }, onStreams = ::streams)
            }
        }
    }
    }
}

/** A downloaded episode plays right away (or a running download streams); otherwise show its streams. */
private fun playOrPick(m: MetaDetail, v: Video?, pick: (Video) -> Unit) {
    val id = v?.id ?: m.id
    if (TitleActions.playIfDownloaded(id)) return
    if (v != null) pick(v)
}

/** The next unwatched episode, after the one you watched last. */
private fun upNext(m: MetaDetail, history: List<app.kinostash.android.data.WatchEntry>): Video? {
    val out = m.videos.filter { (it.season ?: 1) > 0 && (it.releasedAt ?: 0) <= System.currentTimeMillis() }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
    val mine = history.filter { it.metaId == m.id }; val next = mine.nextIn(out.map { it.id })
    return if (next != null) out.firstOrNull { it.id == next } else out.firstOrNull().takeIf { mine.none { it.watched } }
}

@Composable
private fun Info(m: MetaDetail, modifier: Modifier, onPlay: (Video?) -> Unit, onShowStreams: (Video) -> Unit, accent: Color = Accent) {
    val library by Core.library.items.collectAsState()
    val history by Core.history.entries.collectDerived(m.id) { all -> all.filter { it.metaId == m.id } }
    val inLib = library.any { it.id == m.id }
    var categories by remember { mutableStateOf(false) }
    val lastWatched = history.current()
    val resume = lastWatched?.let { e -> m.videos.find { it.id == e.videoId } }
    // (You may have watched on elsewhere a moment ago.)
    LaunchedEffect(m.id) { Core.stremioSync.look(m.id) }
    val next = remember(m, history) {
        upNext(m, history)
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(start = 40.dp, end = 32.dp, top = 24.dp, bottom = 32.dp)) {
        if (m.logo != null) AsyncImage(m.logo, m.name, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, modifier = Modifier.height(120.dp).widthIn(max = 460.dp))
        else Text(m.name, fontSize = 44.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(16.dp))
        Text(
            listOfNotNull(m.releaseInfo, m.runtime, m.imdbRating?.let { "★ $it IMDb" }, m.status).joinToString("   ·   "),
            fontSize = 15.sp, color = Color(0xFFDDE0E6).orWhiteInContrast,
        )
        if (m.genres.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { m.genres.take(5).forEach { g -> Text(g, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x33FFFFFF)).padding(horizontal = 10.dp, vertical = 4.dp)) } }
        }
        Spacer(Modifier.height(18.dp))
        m.description?.let { Text(it, fontSize = 15.sp, color = Color(0xFFD0D3DA).orWhiteInContrast, lineHeight = 22.sp, modifier = Modifier.widthIn(max = 720.dp)) }
        Spacer(Modifier.height(14.dp))
        if (m.cast.isNotEmpty()) Text("Cast: " + m.cast.take(6).joinToString(", "), fontSize = 13.sp, color = Muted)
        if (m.director.isNotEmpty()) Text("Director: " + m.director.joinToString(", "), fontSize = 13.sp, color = Muted)
        Spacer(Modifier.height(24.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val isMovie = m.type == "movie" || m.videos.isEmpty()
            val target = resume ?: next
            // Fetch what Play would start now, so it (and the stream list) doesn't wait on the addons.
            LaunchedEffect(m.id, target?.id) { Core.addons.prefetchStreams(m.type, if (isMovie) m.id else target?.id ?: return@LaunchedEffect) }
            // One click plays: the downloaded copy, the copy you were watching, or the best pick (the list
            // of copies is on the right for choosing another).
            if (!isMovie && target != null) {
                val scope = rememberCoroutineScope()
                var starting by remember { mutableStateOf(false) }
                Button(
                    onClick = {
                        if (TitleActions.playIfDownloaded(target.id)) return@Button
                        onShowStreams(target)
                        starting = true
                        scope.launch { TitleActions.playOrTell(m, target); starting = false }
                    },
                    enabled = !starting,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF1A1205)),
                ) {
                    if (starting) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color(0xFF1A1205))
                    else Icon(Icons.Outlined.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (starting) "Finding a stream…" else listOfNotNull(
                            (if (resume != null) "Resume " else "Watch ") + TitleActions.label(target).substringBefore(" · "),
                            if (resume != null) lastWatched?.let { app.kinostash.android.ui.timeLeft(it) } else null,
                        ).joinToString(" · "),
                        fontWeight = FontWeight.Bold,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (isMovie && TitleActions.downloaded(m.id) != null) Button(
                onClick = { onPlay(null) }, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF1A1205)),
            ) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Play downloaded copy", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            // Not downloaded: play the best stream (picked like the phone's Play), or resume where you were.
            else if (isMovie) {
                val scope = rememberCoroutineScope()
                var starting by remember { mutableStateOf(false) }
                val movieEntry = history.firstOrNull { it.videoId == m.id }?.takeIf { it.begun }
                Button(
                    onClick = { starting = true; scope.launch { TitleActions.playOrTell(m, null); starting = false } },
                    enabled = !starting,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF1A1205)),
                ) {
                    if (starting) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color(0xFF1A1205))
                    else Icon(Icons.Outlined.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            starting -> "Finding a stream…"
                            movieEntry != null -> listOfNotNull("Resume", app.kinostash.android.ui.timeLeft(movieEntry)).joinToString(" · ")
                            else -> "Play"
                        },
                        fontWeight = FontWeight.Bold,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton(onClick = { if (inLib) app.kinostash.android.ui.LibraryUndo.remove(m.id) else Core.library.add(LibraryItem(m.id, m.type, m.name, m.poster, System.currentTimeMillis())) }) {
                Icon(if (inLib) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd, null, tint = Accent); Spacer(Modifier.width(6.dp))
                Text(if (inLib) "In library" else "Add to library", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = { categories = true }) {
                Icon(Icons.Outlined.Label, null, tint = Accent); Spacer(Modifier.width(6.dp)); Text("Categories", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = {
                runCatching {
                    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                        java.awt.datatransfer.StringSelection(app.kinostash.android.ui.ShareTitle.text(m.name, m.releaseInfo, m.id)), null,
                    )
                }
                Core.platform.toast("Copied ${m.name} to the clipboard")
            }) {
                Icon(Icons.Outlined.ContentCopy, null, tint = Accent); Spacer(Modifier.width(6.dp)); Text("Copy link", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (isMovie) {
                val watched = history.any { it.videoId == m.id && it.watched }
                OutlinedButton(onClick = { TitleActions.setMovieWatched(m, !watched) }) {
                    Icon(Icons.Outlined.Check, null, tint = if (watched) Accent else Color.White); Spacer(Modifier.width(6.dp))
                    Text(if (watched) "Watched" else "Mark watched", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            m.trailerYt?.let { yt ->
                OutlinedButton(onClick = { Core.platform.openUrl("https://www.youtube.com/watch?v=$yt") }) {
                    Icon(Icons.Outlined.Movie, null, tint = Accent); Spacer(Modifier.width(6.dp)); Text("Trailer", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        app.kinostash.android.ui.RatingStars(m.id, Modifier.offset(x = (-5).dp), starSize = 24)
        Core.upcoming.nextFor(m.id)?.let { r ->
            Spacer(Modifier.height(16.dp))
            Text("Next episode: S${r.season}E${r.episode} · ${formatRelease(r.releasedAt)}", color = Accent, fontSize = 14.sp)
        }
    }
    if (categories) CategoryDialog(LibraryItem(m.id, m.type, m.name, m.poster, System.currentTimeMillis())) { categories = false }
}

private fun seasonsOf(m: MetaDetail) = m.videos.mapNotNull { it.season }.distinct().sortedBy { if (it == 0) Int.MAX_VALUE else it }
private fun seasonName(s: Int) = if (s == 0) "Specials" else "Season $s"

/** All seasons of a series, with how far you are in each. */
@Composable
private fun SeasonsPanel(m: MetaDetail, seasons: List<Int>, onOpen: (Int) -> Unit) {
    val history by Core.history.entries.collectDerived(m.id) { all -> all.filter { it.metaId == m.id } }
    val watchedIds = remember(history) { history.filter { it.watched }.map { it.videoId }.toSet() }
    // (Only once you've begun: before that, it's simply the first one.)
    val next = remember(m, history) { if (history.isEmpty()) null else upNext(m, history)?.season }
    val now = System.currentTimeMillis()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp, 12.dp)) {
        item { app.kinostash.android.ui.TogetherCard(m, Modifier.padding(8.dp)) }
        item { Text("Seasons", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(12.dp, 8.dp)) }
        items(seasons, key = { it }) { s ->
            val all = m.videos.filter { it.season == s }; val out = all.filter { (it.releasedAt ?: 0) <= now }
            val done = out.count { it.id in watchedIds }; val complete = out.isNotEmpty() && done == out.size
            val picture = all.sortedBy { it.episode ?: 0 }.firstNotNullOfOrNull { it.thumbnail } ?: m.background
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpen(s) }.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(picture, null, contentScale = ContentScale.Crop, modifier = Modifier.width(120.dp).height(68.dp).clip(RoundedCornerShape(8.dp)).background(Surface2))
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(seasonName(s), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = if (s == next) Accent else Color.White)
                    val year = all.mapNotNull { it.released?.take(4) }.minOrNull()
                    Text(
                        listOfNotNull(
                            year, if (out.isEmpty()) "Not out yet" else "${out.size} episode${if (out.size == 1) "" else "s"}",
                            if (s == next && !complete) "Continue here" else null,
                        ).joinToString(" · "), color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (done > 0 && !complete) LinearProgressIndicator({ done.toFloat() / out.size }, Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp), color = Accent, trackColor = Surface2, drawStopIndicator = {})
                }
                if (complete) Icon(Icons.Outlined.Check, "Watched", tint = Accent) else Text(if (out.isEmpty()) "" else "$done/${out.size}", color = Muted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun EpisodesPanel(m: MetaDetail, seasons: List<Int>, season: Int, onSeason: (Int?) -> Unit, onPick: (Video) -> Unit, onStreams: (Video) -> Unit) {
    // Only this title's history and downloads.
    val history by Core.history.entries.collectDerived(m.id) { all -> all.filter { it.metaId == m.id } }
    val downloads by OfflineDownloads.store.items.collectDerived(m.id) { all -> all.filter { it.metaId == m.id || it.videoId?.startsWith(m.id) == true } }
    val preparing by TitleActions.preparing.collectAsState()
    val hintSeen = remember { Core.settings.episodeHintSeen }
    val watchedIds = remember(history, m.id) { history.filter { it.metaId == m.id && it.watched }.map { it.videoId }.toSet() }
    val now = System.currentTimeMillis()
    var filter by remember { mutableStateOf(runCatching { EpisodeFilter.valueOf(Core.settings.episodeFilter) }.getOrDefault(EpisodeFilter.ALL)) }
    var sort by remember { mutableStateOf(runCatching { EpisodeSort.valueOf(Core.settings.episodeSort) }.getOrDefault(EpisodeSort.NUMBER_ASC)) }
    var selected by remember(m.id) { mutableStateOf<Set<String>>(emptySet()) }
    var seasonMenu by remember { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var dlMenu by remember { mutableStateOf(false) }
    var nextCount by remember { mutableStateOf<Int?>(null) }
    var forGroup by remember { mutableStateOf<((String) -> Unit)?>(null) }
    forGroup?.let { act -> app.kinostash.android.ui.PickGroupDialog("Download for which group?", onlyHosted = true) { g -> forGroup = null; if (g != null) act(g.id) } }
    val selecting = selected.isNotEmpty()
    fun watched(v: Video) = v.id in watchedIds
    fun aired(list: List<Video>) = list.filter { (it.releasedAt ?: 0) <= now }
    val seasonEps = m.videos.filter { it.season == season || seasons.isEmpty() }
    fun unwatched(list: List<Video>) = aired(list).filter { !watched(it) && TitleActions.downloaded(it.id, downloads) == null && TitleActions.downloading(it.id, downloads) == null }
    fun nextUnwatched(): List<Video> {
        val ordered = m.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        val next = upNext(m, history) ?: return emptyList()
        return unwatched(ordered.dropWhile { it.id != next.id })
    }
    val shown = seasonEps.filter { v ->
        when (filter) {
            EpisodeFilter.ALL -> true
            EpisodeFilter.UNWATCHED -> !watched(v)
            EpisodeFilter.WATCHED -> watched(v)
            EpisodeFilter.DOWNLOADED -> TitleActions.downloaded(v.id, downloads) != null
            EpisodeFilter.NOT_DOWNLOADED -> TitleActions.downloaded(v.id, downloads) == null
        }
    }.let { l ->
        when (sort) {
            EpisodeSort.NUMBER_ASC -> l.sortedBy { it.episode ?: 0 }
            EpisodeSort.NUMBER_DESC -> l.sortedByDescending { it.episode ?: 0 }
            EpisodeSort.DATE_OLDEST -> l.sortedBy { it.releasedAt ?: Long.MAX_VALUE }
            EpisodeSort.DATE_NEWEST -> l.sortedByDescending { it.releasedAt ?: 0 }
            EpisodeSort.TITLE -> l.sortedBy { it.title.lowercase() }
            EpisodeSort.UNWATCHED_FIRST -> l.sortedWith(compareBy({ watched(it) }, { it.episode ?: 0 }))
        }
    }

    Column(Modifier.fillMaxSize()) {
        app.kinostash.android.ui.TogetherCard(m, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
        // Season picker + tools
        Row(Modifier.fillMaxWidth().padding(if (seasons.size > 1) 8.dp else 16.dp, 16.dp, 8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (seasons.size > 1) IconButton(onClick = { onSeason(null) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "All seasons") }
            Box {
                val (done, total) = aired(m.videos.filter { it.season == season }).let { a -> a.count { watched(it) } to a.size }
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp)).background(Surface2).clickable { seasonMenu = true }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (season == 0) "Specials" else "Season $season", fontWeight = FontWeight.Bold)
                    if (total > 0) Text("  $done/$total", color = if (done == total) Accent else Muted, fontSize = 13.sp)
                    Text("  ▾", color = Muted)
                }
                DropdownMenu(seasonMenu, { seasonMenu = false }) {
                    seasons.forEach { s ->
                        val a = aired(m.videos.filter { it.season == s }); val d = a.count { watched(it) }
                        DropdownMenuItem(
                            text = { Text((if (s == 0) "Specials" else "Season $s") + if (a.isNotEmpty()) "   $d/${a.size}" else "", fontWeight = if (s == season) FontWeight.Bold else null) },
                            leadingIcon = { if (a.isNotEmpty() && d == a.size) Icon(Icons.Outlined.Check, null, tint = Accent) else if (d > 0) Text("●", color = Accent) else Spacer(Modifier.width(24.dp)) },
                            onClick = { onSeason(s); seasonMenu = false },
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Box {
                IconButton(onClick = { filterMenu = true }) { Icon(Icons.Outlined.FilterList, "Filter: ${filter.label}", tint = if (filter != EpisodeFilter.ALL) Accent else Color.White) }
                DropdownMenu(filterMenu, { filterMenu = false }) {
                    EpisodeFilter.entries.forEach { f -> DropdownMenuItem(text = { Text(f.label, fontWeight = if (f == filter) FontWeight.Bold else null) }, onClick = { filter = f; Core.settings.episodeFilter = f.name; filterMenu = false }) }
                }
            }
            Box {
                IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Outlined.Sort, "Sort: ${sort.label}", tint = Color.White) }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    EpisodeSort.entries.forEach { o -> DropdownMenuItem(text = { Text(o.label, fontWeight = if (o == sort) FontWeight.Bold else null) }, onClick = { sort = o; Core.settings.episodeSort = o.name; sortMenu = false }) }
                }
            }
            Box {
                IconButton(onClick = { dlMenu = true }) { Icon(Icons.Outlined.Download, "Download episodes", tint = Accent) }
                DropdownMenu(dlMenu, { dlMenu = false }) {
                    val label = if (season == 0) "specials" else "season $season"
                    DropdownMenuItem(text = { Text("Next unwatched episodes…") }, enabled = nextUnwatched().isNotEmpty(), onClick = { dlMenu = false; nextCount = minOf(3, nextUnwatched().size) })
                    DropdownMenuItem(text = { Text("Unwatched in $label (${unwatched(seasonEps).size})") }, enabled = unwatched(seasonEps).isNotEmpty(), onClick = { dlMenu = false; TitleActions.queueDownloads(m, unwatched(seasonEps)) })
                    DropdownMenuItem(text = { Text("Whole $label (${aired(seasonEps).size})") }, onClick = { dlMenu = false; TitleActions.queueDownloads(m, aired(seasonEps)) })
                    DropdownMenuItem(text = { Text("All seasons") }, onClick = { dlMenu = false; TitleActions.queueDownloads(m, TitleActions.aired(m)) })
                    DropdownMenuItem(text = { Text("Select episodes…") }, onClick = { dlMenu = false; selected = aired(seasonEps).take(1).map { it.id }.toSet() })
                    app.kinostash.android.ui.NewEpisodesItem(m) { dlMenu = false }
                    if (Core.groups.hostedFor(m.id).isNotEmpty()) {
                        DropdownMenuItem(text = { Text("For a group: unwatched in $label", color = Accent) }, onClick = { dlMenu = false; forGroup = { gid -> TitleActions.queueDownloads(m, aired(seasonEps).filter { !watched(it) }, gid) } })
                        DropdownMenuItem(text = { Text("For a group: whole $label", color = Accent) }, onClick = { dlMenu = false; forGroup = { gid -> TitleActions.queueDownloads(m, aired(seasonEps), gid) } })
                        DropdownMenuItem(text = { Text("For a group: selected episodes", color = Accent) }, enabled = selecting, onClick = { dlMenu = false; val sel = m.videos.filter { it.id in selected }; selected = emptySet(); forGroup = { gid -> TitleActions.queueDownloads(m, sel, gid) } })
                    }
                }
            }
        }
        Text(
            if (selecting) "${selected.size} selected — click episodes to add or remove"
            else "${shown.size} episodes · ${filter.label} · ${sort.label}" + if (hintSeen) "" else " · right-click an episode for options",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp),
        )
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) {
            items(shown, key = { it.id }) { v ->
                val h = history.find { it.videoId == v.id }
                val d = TitleActions.downloaded(v.id, downloads)
                val left = app.kinostash.android.ui.DownloadNow.of(TitleActions.unfinished(v.id, downloads))
                // Switching seasons, filters or sort crossfades and slides the rows instead of swapping them in one frame.
                Box(motionItem()) {
                EpisodeRow(
                    m, v, watched = watched(v), progress = h?.let { if (it.over) 1f else it.progress },
                    downloaded = d != null, left = left, finding = v.id in preparing,
                    selecting = selecting, selected = v.id in selected,
                    onClick = { if (selecting) selected = if (v.id in selected) selected - v.id else selected + v.id else onPick(v) },
                    onStreams = { onStreams(v) },
                    onSelect = { selected = selected + v.id },
                )
                }
            }
        }
        if (selecting) Row(Modifier.fillMaxWidth().background(Surface2).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${selected.size} selected", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(modifier = Modifier.capWidth(), onClick = { selected = selected + aired(seasonEps).map { it.id } }) { Text("Select season", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            TextButton(modifier = Modifier.capWidth(), onClick = { selected = emptySet() }) { Text("Cancel", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Button(modifier = Modifier.capWidth(), onClick = { TitleActions.queueDownloads(m, m.videos.filter { it.id in selected }); selected = emptySet() }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("Download", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }

    nextCount?.let { c ->
        val next = nextUnwatched()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { nextCount = null },
            title = { Text("Download next unwatched") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Continues after your last watched episode, across seasons. ${next.size} available.", color = Muted)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = c > 1, onClick = { nextCount = c - 1 }) { Text("−", fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        Text("$c", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
                        TextButton(enabled = c < next.size, onClick = { nextCount = c + 1 }) { Text("+", fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf(1, 3, 5, 10).filter { it <= next.size } + next.size).distinct().forEach { n -> Pill(if (n == next.size) "All" else "$n", c == n) { nextCount = n } }
                    }
                    if (next.isNotEmpty() && c > 0) Text(
                        TitleActions.label(next.first()).substringBefore(" · ") + " → " + TitleActions.label(next[c - 1]).substringBefore(" · "),
                        color = Accent,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { nextCount = null; TitleActions.queueDownloads(m, next.take(c)) }) { Text("Download $c", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            dismissButton = { TextButton(onClick = { nextCount = null }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
}

@Composable
private fun EpisodeRow(
    m: MetaDetail, v: Video, watched: Boolean, progress: Float?, downloaded: Boolean, left: app.kinostash.android.ui.DownloadNow?, finding: Boolean,
    selecting: Boolean, selected: Boolean, onClick: () -> Unit, onStreams: () -> Unit, onSelect: () -> Unit,
) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    val future = (v.releasedAt ?: 0) > System.currentTimeMillis()
    var planNight by remember { mutableStateOf(false) }
    if (planNight) app.kinostash.android.ui.PlanNightDialog(m.type, m.id, v.id) { planNight = false }
    ContextMenuArea(items = {
        Core.settings.episodeHintSeen = true // opened the menu: the hint has done its job
        buildList {
            if (downloaded) add(ContextMenuItem("Play downloaded copy") { TitleActions.playIfDownloaded(v.id) })
            add(ContextMenuItem("Choose a stream…") { onStreams() })
            add(ContextMenuItem(if (watched) "Mark as not watched" else "Mark as watched") { TitleActions.setWatched(m, listOf(v), !watched) })
            add(ContextMenuItem("Mark all before this as watched") {
                val ordered = m.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
                TitleActions.setWatched(m, ordered.take(ordered.indexOf(v) + 1), true)
            })
            if (!downloaded) add(ContextMenuItem(app.kinostash.android.ui.downloadAction(left, "Download (best)")) {
                app.kinostash.android.ui.tapDownload(left) { scope.launch { Core.platform.toast(TitleActions.autoDownload(m, v)) } }
            })
            if (downloaded || left != null) add(ContextMenuItem("Delete download") { (TitleActions.downloaded(v.id)?.id ?: left?.id)?.let(OfflineDownloads::delete) })
            add(ContextMenuItem("Select (download several)") { onSelect() })
            if (Core.groups.groupsFor(m.id).isNotEmpty()) add(ContextMenuItem("Plan a watch night…") { planNight = true })
        }
    }) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(androidx.compose.animation.animateColorAsState(if (hovered || selected) Surface2 else Color.Transparent, app.kinostash.android.ui.Motion.color(), label = "ep").value)
                .hoverable(hover).clickable(onClick = onClick).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) Checkbox(selected, { onClick() }, colors = CheckboxDefaults.colors(checkedColor = Accent))
            Box(Modifier.width(150.dp).height(84.dp).clip(RoundedCornerShape(8.dp)).background(Surface1)) {
                AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (hovered && !selecting) Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                    Icon(if (downloaded) Icons.Outlined.PlayArrow else Icons.Outlined.PlayArrow, null, tint = Color.White, modifier = Modifier.size(34.dp))
                }
                Row(Modifier.align(Alignment.TopEnd).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (downloaded) Icon(Icons.Outlined.DownloadDone, "Downloaded", tint = Accent, modifier = Modifier.size(18.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xCC000000)).padding(2.dp))
                    if (watched) Icon(Icons.Outlined.Check, "Watched", tint = Accent, modifier = Modifier.size(18.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xCC000000)).padding(2.dp))
                }
                progress?.takeIf { it > 0f }?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter), color = Accent) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${v.episode ?: ""}. ${v.title}", fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (watched) Muted else Color.White)
                v.releasedAt?.let { Text(app.kinostash.android.ui.episodeDate(it), fontSize = 12.sp, color = if (future) Accent else Muted) }
                when {
                    downloaded -> Text("Downloaded · plays offline", fontSize = 11.sp, color = Accent)
                    left != null -> Text("${left.words} · click to watch now", fontSize = 11.sp, color = Accent)
                    finding -> Text(app.kinostash.android.ui.FINDING, fontSize = 11.sp, color = Accent)
                    v.overview != null && !watched -> Text(v.overview!!, fontSize = 12.sp, color = app.kinostash.android.ui.MutedFaint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The other places where it can be watched, at the end of the list. */
private fun androidx.compose.foundation.lazy.LazyListScope.elsewhere(copies: app.kinostash.android.ui.Copies) {
    if (copies.elsewhere.isEmpty()) return
    item(key = "elsewhere") { app.kinostash.android.ui.ElsewhereHeading() }
    items(copies.elsewhere, key = { "at ${it.page}" }) { app.kinostash.android.ui.ElsewhereRow(it) }
}

/** Streams for a movie or an episode: Play best / Download best, quality filter, the list. */
@Composable
private fun StreamsPanel(m: MetaDetail, video: Video?, onBack: (() -> Unit)?) {
    val videoId = video?.id ?: m.id
    val label = video?.let { TitleActions.label(it) }
    val title = listOfNotNull(m.name, label).joinToString(" · ")
    val copies = app.kinostash.android.ui.rememberCopies(m.type, videoId)
    var quality by remember(videoId) { mutableStateOf<String?>(null) }
    var tag by remember(videoId) { mutableStateOf<String?>(null) }
    val lastKey by Core.lastStreams.byVideo.collectDerived { it[videoId] }
    // Every addon has answered: get the copy Play would pick ready (finds its peers in the background).
    LaunchedEffect(copies.list, copies.loading) { if (!copies.loading) Core.warmBest(m.type, m.id, copies.list) }
    // Another episode of a show: the one from the release you've been watching is what Play would take.
    val release = remember(m.id, videoId) { app.kinostash.android.player.TrackMemory.release(m.id) }
    fun request(s: StreamItem) = PlayRequest(s, title, m.type, m.id, videoId, m.name, m.poster, label)
    val about = DownloadMeta(title, m.poster, m.type, m.id, videoId, m.name, video?.season, video?.episode, video?.title)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp, 12.dp, 16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Episodes") }
            Column(Modifier.weight(1f).padding(start = if (onBack == null) 8.dp else 0.dp)) {
                Text(label ?: "Streams", fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Click to watch · ⬇ to download", fontSize = 12.sp, color = Muted)
            }
        }
        val list = copies.list
        if (list.isEmpty() && copies.loading) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }; return@Column }
        if (copies.loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = Color.Transparent)
        if (list.isEmpty()) {
            val (head, body) = app.kinostash.android.ui.StreamsNotice.empty(copies.failed, copies.asking, copies.unlisted, copies.elsewhere.isNotEmpty())
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(head, fontWeight = FontWeight.SemiBold)
                        Text(body, color = Muted, fontSize = 13.sp)
                        app.kinostash.android.ui.NoCopiesActions(copies, m, video, videoId)
                    }
                }
                elsewhere(copies)
            }
            return@Column
        }
        app.kinostash.android.ui.StreamsNotice.missing(copies.failed, copies.asking)?.let { note ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(note, fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                TextButton(onClick = copies.again) { Text("Try again", color = Accent, maxLines = 1) }
            }
        }
        val sound = remember(list) { app.kinostash.android.ui.TitleActions.sound(m, list) }
        val metered by app.kinostash.android.data.Connectivity.metered.collectAsState()
        val best = StreamPicker.pick(list, app.kinostash.android.player.TrackMemory.quality(m.id), release = release, sound = sound, room = remember(list, metered) { app.kinostash.android.player.MobileData.room(m.type, m.id) })
        if (best != null) ButtonPair(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Button(onClick = { Core.player.play(request(best)) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) {
                Icon(Icons.Outlined.PlayArrow, null); Text(" Play best · ${app.kinostash.android.data.VideoQuality.label(best.quality) ?: "auto"}", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            app.kinostash.android.ui.DownloadButton("Download best", best, about)
        }
        if (best != null) app.kinostash.android.ui.PlayOnTvButton({ request(best) }, Modifier.padding(horizontal = 16.dp), quietly = false)
        if (best != null && Core.groups.hostedFor(m.id).isNotEmpty()) {
            var pick by remember { mutableStateOf(false) }
            TextButton(onClick = { pick = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Download best for a group…", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (pick) app.kinostash.android.ui.PickGroupDialog("Download for which group?", onlyHosted = true) { g ->
                pick = false
                if (g != null) Core.groups.shareDownload(g.id, best, about)
            }
        }
        val qualities = QUALITIES.filter { q -> list.any { it.quality == q } }
        val tagsHere = remember(list) { app.kinostash.android.data.StreamTags.ORDER.filter { t -> list.any { t in it.tags } } }
        if (qualities.size > 1 || tagsHere.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Pill("All", quality == null && tag == null) { quality = null; tag = null } }
            if (qualities.size > 1) items(qualities) { q -> Pill(app.kinostash.android.data.VideoQuality.label(q) ?: q, quality == q) { quality = if (quality == q) null else q } }
            items(tagsHere) { t -> Pill(t, tag == t) { tag = if (tag == t) null else t } }
        }
        // Better copies from slower addons go in above the ones showing: stay with the best.
        val listState = remember(videoId) { androidx.compose.foundation.lazy.LazyListState() }
        app.kinostash.android.ui.KeepTop(listState, list, quality, tag, lastKey)
        LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // What "Play" would pick (by your quality setting and the most seeders), marked in the list.
            val bestKey = best?.key
            val shown = app.kinostash.android.data.LastStreams.pinFirst(app.kinostash.android.data.LastStreams.pinFirst(sound.order(list).filter { (quality == null || it.quality == quality) && (tag == null || tag in it.tags) }, bestKey), lastKey)
            val keys = app.kinostash.android.data.UniqueKeys.of(shown) { it.key }
            items(shown.size, key = { keys[it] }) { i ->
                val s = shown[i]
                val hover = remember { MutableInteractionSource() }
                val hovered by hover.collectIsHoveredAsState()
                val mine by app.kinostash.android.ui.rememberDownload(s, videoId)
                Column(motionItem()) {
                app.kinostash.android.ui.SoundHeading(sound, shown, i)
                // Right-click: copy the magnet or link, or open it in another app.
                ContextMenuArea(items = {
                    val link = app.kinostash.android.data.StreamLinks.copyable(s)
                    if (link == null) emptyList() else listOf(
                        ContextMenuItem(if (s.infoHash != null) "Copy magnet link" else "Copy link") {
                            runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(link), null) }
                            Core.platform.toast(if (s.infoHash != null) "Magnet link copied" else "Link copied")
                        },
                        ContextMenuItem("Open in another app") { Core.platform.openUrl(link) }.takeIf { app.kinostash.desktop.WindowsLinks.elsewhere(link) },
                    ).filterNotNull() + if (Core.links.canForget(s, m.id)) listOf(ContextMenuItem("Forget this link") { Core.links.forget(s); copies.again() }) else emptyList()
                }) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(androidx.compose.animation.animateColorAsState(if (hovered) Surface2 else Color(0x22FFFFFF), app.kinostash.android.ui.Motion.color(), label = "row").value)
                        .hoverable(hover).clickable { Core.player.play(request(s).copy(byHand = true)) }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (s.key == lastKey) app.kinostash.android.ui.StreamTag("Last played", strong = true)
                            if (s.key == bestKey) app.kinostash.android.ui.StreamTag(if (release?.has(s) == true) "★ Same release" else "★ Best pick", strong = true)
                            app.kinostash.android.ui.StreamFacts(s, maxDetails = 6, sound = sound)
                            mine?.let { app.kinostash.android.ui.StreamTag(it.short, strong = true) }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(listOf(s.name.lines().firstOrNull().orEmpty().trim(), s.sourceLabel).filter { it.isNotEmpty() }.distinct().joinToString("  ·  "), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(app.kinostash.android.data.ReleaseName.readable(s.description), fontSize = 12.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    app.kinostash.android.ui.ShareStreamButton(s, about)
                    app.kinostash.android.ui.DownloadCopyButton(s, about, filled = false)
                }
                }
                }
            }
            if (quality == null && tag == null) elsewhere(copies)
        }
    }
}


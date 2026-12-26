package app.kinostash.android.ui

import androidx.compose.material.icons.outlined.VerticalAlignTop
import app.kinostash.android.downloads.onDisk
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.outlined.Bolt
import kotlinx.coroutines.launch
import androidx.compose.material.icons.automirrored.outlined.Sort
import app.kinostash.android.Core
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.outlined.Download
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.formatBytes
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults

/** Downloads of one series or movie. */
private data class DownloadGroup(val key: String, val name: String, val poster: String?, val items: List<DownloadItem>) {
    val isSeries get() = items.any { it.season != null || it.metaType == "series" }
}

/**
 * The "Downloads" tab. Top level: one card per series/movie. Tapping a card shows that title's
 * downloads (episodes grouped by season), with progress, pause/resume/delete and offline playback.
 */
@Composable
fun DownloadsScreen() {
    val onPlay: (DownloadItem) -> Unit = { Core.player.playDownload(it) }
    val items by OfflineDownloads.store.items.collectAsState()
    val wifiOnly by OfflineDownloads.wifiOnly.collectAsState()
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<List<DownloadItem>?>(null) }

    var sort by remember { mutableStateOf(app.kinostash.android.downloads.DownloadSort.saved) }
    var sortMenu by remember { mutableStateOf(false) }
    val groups = remember(items, sort) {
        sort.sort(items.groupBy { it.groupKey }.values.toList()).map { list ->
            val newest = list.maxBy { it.addedAt }
            DownloadGroup(list.first().groupKey, newest.groupName, list.firstNotNullOfOrNull { it.poster }, list)
        }
    }
    var filter by rememberSaveable { mutableStateOf(app.kinostash.android.downloads.DownloadFilter.ALL) }
    val chips = remember(groups) { app.kinostash.android.downloads.DownloadFilter.available(groups.map { it.items }) }
    // A filter that no longer matches anything (or isn't offered any more) goes back to All.
    val effective = if (chips.any { it.first == filter && (it.second > 0 || filter == app.kinostash.android.downloads.DownloadFilter.ALL) }) filter else app.kinostash.android.downloads.DownloadFilter.ALL
    val shownGroups = remember(groups, effective) { groups.filter { effective.matches(it.items) } }
    val open = groups.find { it.key == openKey }
    LaunchedEffect(open == null, openKey) { if (open == null && openKey != null) openKey = null } // group emptied
    PlatformBackHandler(enabled = open != null) { openKey = null }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Pause/resume acts on what's on screen: everything, or the open title's downloads.
    val scopeItems = open?.items ?: items
    val running = scopeItems.filter { it.status.isActive }
    val pausedHere = scopeItems.filter { it.status == DownloadStatus.PAUSED }
    val fab = running.isNotEmpty() || pausedHere.isNotEmpty()
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    // Lazy, so a long downloads list only lays out what's on screen.
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        // Room under the last card for the floating button.
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = if (fab) 96.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (open == null) {
            item(key = "header") { DownloadsHeader(items, wifiOnly) }
            item(key = "storage") { StorageCard(compact = true) }
            if (groups.isEmpty()) item(key = "empty") {
                EmptyState(
                    Icons.Outlined.Download, "Nothing downloaded yet",
                    "Open a movie or episode and tap the download button next to a stream. Downloads keep going " +
                        "in the background and play with no internet.",
                )
            }
            if (chips.isNotEmpty() || groups.size >= 4) item(key = "filters") {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "sort") {
                        androidx.compose.foundation.layout.Box {
                            androidx.compose.material3.AssistChip(
                                onClick = { sortMenu = true }, label = { Text(sort.label) },
                                leadingIcon = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Sort, "Sort") },
                            )
                            androidx.compose.material3.DropdownMenu(sortMenu, { sortMenu = false }) {
                                app.kinostash.android.downloads.DownloadSort.entries.forEach { o ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(o.label, fontWeight = if (o == sort) androidx.compose.ui.text.font.FontWeight.Bold else null) },
                                        onClick = { sort = o; app.kinostash.android.downloads.DownloadSort.saved = o; sortMenu = false },
                                    )
                                }
                            }
                        }
                    }
                    items(chips, key = { it.first.name }) { (f, n) ->
                        androidx.compose.material3.FilterChip(
                            effective == f, { filter = f }, { Text(if (f == app.kinostash.android.downloads.DownloadFilter.ALL) f.label else "${f.label}  $n") },
                            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                        )
                    }
                }
            }
            // "Downloading first" splits the list under headings, so it's clear what's ready and what needs a look.
            val sectioned = sort == app.kinostash.android.downloads.DownloadSort.SMART &&
                shownGroups.map { app.kinostash.android.downloads.DownloadSort.section(it.items) }.distinct().size > 1
            shownGroups.forEachIndexed { i, g ->
                if (sectioned) {
                    val sec = app.kinostash.android.downloads.DownloadSort.section(g.items)
                    if (i == 0 || app.kinostash.android.downloads.DownloadSort.section(shownGroups[i - 1].items) != sec) {
                        item(key = "sec:" + sec.name, contentType = "section") { DownloadSectionTitle(sec.label, shownGroups.count { app.kinostash.android.downloads.DownloadSort.section(it.items) == sec }) }
                    }
                }
                item(key = "g:" + g.key, contentType = "group") { Box(motionItem()) { GroupCard(g) { openKey = g.key } } }
            }
        } else {
            item(key = "gh:" + open.key) { GroupHeader(open, onBack = { openKey = null }, onDeleteAll = { confirmDelete = open.items }) }
            val sorted = open.items.sortedWith(
                compareBy<DownloadItem>({ it.season ?: Int.MAX_VALUE }, { it.episode ?: Int.MAX_VALUE }, { it.addedAt }),
            )
            sorted.forEachIndexed { i, item ->
                if (open.isSeries && (i == 0 || sorted[i - 1].season != item.season)) item(key = "s:${item.season}", contentType = "season") {
                    Text(
                        item.season?.let { if (it == 0) "Specials" else "Season $it" } ?: "Other",
                        color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                item(key = item.id, contentType = "download") {
                    Box(motionItem()) { DownloadRow(
                        item = item,
                        label = if (open.isSeries) episodeLabel(item) else item.title,
                        onPlay = { onPlay(item) },
                        onPause = { OfflineDownloads.pause(item.id) },
                        onResume = { OfflineDownloads.resume(item.id) },
                        onDelete = { confirmDelete = listOf(item) },
                    ) }
                }
            }
        }
    }
    // A floating Pause / Resume, like a reader app's download queue: always in reach, out of the header.
    // Full label at the top of the list, just the icon once you scroll.
    val expanded by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    androidx.compose.animation.AnimatedVisibility(
        fab, Modifier.align(Alignment.BottomEnd).padding(16.dp),
        enter = app.kinostash.android.ui.Motion.popIn(),
        exit = app.kinostash.android.ui.Motion.popOut(),
    ) {
        val pausing = running.isNotEmpty()
        androidx.compose.material3.ExtendedFloatingActionButton(
            onClick = { if (pausing) running.forEach { OfflineDownloads.pause(it.id) } else pausedHere.forEach { OfflineDownloads.resume(it.id) } },
            expanded = expanded,
            icon = { Icon(if (pausing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null) },
            text = { Text(if (pausing) "Pause" else "Resume", maxLines = 1) },
            containerColor = Accent, contentColor = Color(0xFF1C1300),
        )
    }
    }

    confirmDelete?.let { list ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(if (list.size == 1) "Delete download?" else "Delete ${list.size} downloads?") },
            text = {
                Text(
                    if (list.size == 1) "\"${list.first().title}\" will be removed from your phone."
                    else "All downloads of \"${list.first().groupName}\" will be removed from your phone.",
                )
            },
            confirmButton = {
                TextButton(onClick = { list.forEach { OfflineDownloads.delete(it.id) }; confirmDelete = null }) { Text("Delete", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
    }
}

/** Title, what's offline, live speed, free space, and pause/resume everything. */
@Composable
private fun DownloadsHeader(items: List<DownloadItem>, wifiOnly: Boolean) {
    val completed = items.filter { it.status == DownloadStatus.COMPLETED }
    val atOnce by OfflineDownloads.maxActive.collectAsState()
    val moving by OfflineDownloads.moving.collectAsState()
    var menu by remember { mutableStateOf(false) }
    val change = remember { PlaceChange() }
    val places = placesNow(change.times to menu)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Downloads", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            // The settings people change from here, tucked away instead of a card each.
            androidx.compose.foundation.layout.Box {
                androidx.compose.material3.IconButton(onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, "Download options", tint = Muted)
                }
                androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Wi‑Fi only") },
                        trailingIcon = { androidx.compose.material3.Checkbox(wifiOnly, null, colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = Accent)) },
                        onClick = { OfflineDownloads.setWifiOnly(!wifiOnly) },
                    )
                    // (With a memory card in the phone.)
                    if (places != null && places.all.size > 1) {
                        androidx.compose.material3.HorizontalDivider()
                        Text("Save to", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 2.dp))
                        places.all.forEach { p ->
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("${p.name} · ${formatBytes(places.free[p.dir] ?: 0)} free") },
                                leadingIcon = { androidx.compose.material3.RadioButton(p.dir == places.here.dir, null, colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = Accent)) },
                                onClick = { menu = false; if (p.dir != places.here.dir) change.choose(p) },
                            )
                        }
                    }
                    androidx.compose.material3.HorizontalDivider()
                    Text("Downloads at once", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 2.dp))
                    OfflineDownloads.CONCURRENT_CHOICES.forEach { c ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(if (c == 1) "1 at a time" else "$c at a time") },
                            leadingIcon = { androidx.compose.material3.RadioButton(c == atOnce, null, colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = Accent)) },
                            onClick = { OfflineDownloads.setMaxActive(c); menu = false },
                        )
                    }
                }
            }
        }
        // One line: what's happening now, or what's ready.
        val line = app.kinostash.android.downloads.DownloadStatusText.overall(items)?.takeUnless { it.waiting && moving != null }?.line
            ?: moving?.let { app.kinostash.android.downloads.DownloadStatusText.moving(it) }
            ?: app.kinostash.android.downloads.DownloadStatusText.repairs(items)
            ?: completed.size.takeIf { it > 0 }?.let { "$it ready to watch offline" }
        change.Ask()
        if (line != null) Text(line, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        FailedBar(items, Modifier.padding(top = 10.dp))
    }
}

/** "3 downloads failed · Retry all", while two or more have failed (one has its own Retry on its card). */
@Composable
fun FailedBar(items: List<DownloadItem>, modifier: Modifier = Modifier) {
    val failed = items.count { it.status == DownloadStatus.FAILED }
    androidx.compose.animation.AnimatedVisibility(failed >= 2, modifier, enter = Motion.riseIn(), exit = Motion.riseOut()) {
        val red = Color(0xFFFF8A80)
        Row(
            Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(red.copy(alpha = 0.12f))
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = red, modifier = Modifier.size(18.dp))
            Text(
                "$failed downloads failed",
                color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 10.dp),
            )
            androidx.compose.material3.TextButton(onClick = { OfflineDownloads.retryFailed() }) {
                Icon(Icons.Outlined.Refresh, null, tint = Accent, modifier = Modifier.size(18.dp))
                Text("Retry all", color = Accent, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun Poster(url: String?, width: Int = 54, height: Int = 80) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.width(width.dp).height(height.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF202033)),
    )
}

@Composable
private fun GroupCard(g: DownloadGroup, onClick: () -> Unit) {
    val out = g.items.count(OfflineDownloads::isAway)
    val ready = g.items.count { it.status == DownloadStatus.COMPLETED && !OfflineDownloads.isAway(it) }
    val active = g.items.filter { it.status.isActive }
    val paused = g.items.filter { it.status == DownloadStatus.PAUSED }
    val failed = g.items.filter { it.status == DownloadStatus.FAILED }
    // Everything not finished yet (downloading or paused): one bar for how far along it is.
    val unfinished = active + paused
    val doneBytes = unfinished.sumOf { it.bytesDone }
    val totalBytes = unfinished.sumOf { it.bytesTotal }
    val summary = buildList {
        add(if (g.isSeries) "${g.items.size} episode${if (g.items.size == 1) "" else "s"}" else "Movie")
        if (ready > 0) add(if (g.isSeries) "$ready ready" else "ready to watch")
        app.kinostash.android.downloads.DownloadStatusText.together(unfinished)?.let { add(it) }
        app.kinostash.android.downloads.DownloadStatusText.checking(g.items)?.let { add(it) }
        if (failed.isNotEmpty()) add("${failed.size} failed")
        if (out > 0) add(Core.platform.awayTag.replaceFirstChar { it.lowercase() })
    }.joinToString(" · ")
    val size = g.items.sumOf { it.onDisk }

    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Surface1)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Poster(g.poster)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(g.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(summary, color = if (failed.isNotEmpty() && unfinished.isEmpty() && ready == 0) Color(0xFFFF8A80) else Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (size > 0) Text(formatBytes(size), color = Muted, fontSize = 12.sp)
                if (unfinished.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    // Amber while downloading, grey while paused.
                    ProgressBar(if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null, if (active.isNotEmpty()) Accent else Muted)
                }
                // One tap to get going again, without opening the title.
                when {
                    failed.isNotEmpty() -> TextButton(onClick = { failed.forEach { OfflineDownloads.resume(it.id) } }, contentPadding = PaddingValues(0.dp)) {
                        Icon(Icons.Outlined.Refresh, null, tint = Accent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                        Text(if (failed.size == 1) "Retry" else "Retry ${failed.size}", color = Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    active.isEmpty() && paused.isNotEmpty() -> TextButton(onClick = { paused.forEach { OfflineDownloads.resume(it.id) } }, contentPadding = PaddingValues(0.dp)) {
                        Icon(Icons.Outlined.Download, null, tint = Accent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                        Text("Resume download", color = Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    g.items.any { it.isHeldBack } -> TextButton(onClick = { g.items.filter { it.isHeldBack }.forEach { OfflineDownloads.startNow(it.id) } }, contentPadding = PaddingValues(0.dp)) {
                        Icon(Icons.Outlined.PlayArrow, null, tint = Accent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                        Text("Start now", color = Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Open", tint = Muted)
        }
    }
}

/** A plain rounded progress bar (no gap or end dot); [progress] null = still working out the size. */
@Composable
private fun ProgressBar(progress: Float?, color: Color) {
    val mod = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
    if (progress == null) LinearProgressIndicator(mod, color = color, trackColor = Color(0x22FFFFFF), gapSize = 0.dp)
    else GlidingBar(progress, color, Color(0x22FFFFFF), mod)
}

/**
 * Downloads report progress about once a second; easing linearly over most of that second makes the bar
 * creep forward continuously instead of stepping. Status colour changes (paused, failed) fade too.
 */
@Composable
fun GlidingBar(progress: Float, color: Color, track: Color, modifier: Modifier) {
    val p by androidx.compose.animation.core.animateFloatAsState(
        progress.coerceIn(0f, 1f), androidx.compose.animation.core.tween(800, easing = androidx.compose.animation.core.LinearEasing), label = "progress",
    )
    val c by androidx.compose.animation.animateColorAsState(color, Motion.color(), label = "barColor")
    LinearProgressIndicator(progress = { p }, modifier = modifier, color = c, trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
}

@Composable
private fun GroupHeader(g: DownloadGroup, onBack: () -> Unit, onDeleteAll: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Color.White) }
        Poster(g.poster, width = 40, height = 60)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(g.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${g.items.size} download${if (g.items.size == 1) "" else "s"} · " +
                    formatBytes(g.items.sumOf { it.onDisk }),
                color = Muted, fontSize = 12.sp,
            )
        }
        IconButton(onClick = onDeleteAll) { Icon(Icons.Outlined.Delete, "Delete all", tint = Muted) }
    }
}

private fun episodeLabel(i: DownloadItem): String = when {
    i.episode != null -> "E${i.episode}" + (i.episodeTitle?.let { " · $it" } ?: "")
    else -> i.title.substringAfter(" · ", i.title)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DownloadRow(
    item: DownloadItem,
    label: String,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val done = item.status == DownloadStatus.COMPLETED
    val moving by OfflineDownloads.moving.collectAsState()
    var more by remember { mutableStateOf(false) }
    // What it is, and how it's doing.
    val about: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            DownloadStatusTag(item)
        }
        if (item.subtitle.isNotBlank()) {
            Text(app.kinostash.android.downloads.DownloadStatusText.subtitle(item), color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val state: @Composable () -> Unit = {
        // (While it's checked or repaired, that's what the bar is about.)
        val checked = item.mending?.takeIf { done && item.repair || item.status == DownloadStatus.DOWNLOADING }
        if (!done || checked != null) {
            ProgressBar(
                if (checked != null) checked.percent?.let { it / 100f } else if (item.bytesTotal <= 0 && item.status == DownloadStatus.DOWNLOADING) null else item.progress,
                when (item.status) { DownloadStatus.FAILED -> Color(0xFFFF8A80); DownloadStatus.PAUSED -> Muted; else -> Accent },
            )
            Spacer(Modifier.height(4.dp))
        }
        Text(
            app.kinostash.android.downloads.DownloadStatusText.run { moving(item, moving) ?: detail(item) },
            color = if (item.status == DownloadStatus.FAILED) Color(0xFFFF8A80) else Muted,
            fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        FasterCopyButton(item)
        StartNowButton(item)
        RepairButton(item)
        if (OfflineDownloads.canMoveToFront(item, OfflineDownloads.store.items.value)) {
            TextButton(onClick = { OfflineDownloads.moveToFront(item.id) }, contentPadding = PaddingValues(0.dp)) {
                Icon(Icons.Outlined.VerticalAlignTop, null, tint = Accent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                Text("Download first", color = Accent, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
    val delete: @Composable () -> Unit = { IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, "Delete", tint = Muted, modifier = Modifier.size(20.dp)) } }
    val row = Modifier.fillMaxWidth().combinedClickable(enabled = item.status != DownloadStatus.FAILED, onLongClick = { more = true }.takeIf { done }, onClick = onPlay).padding(12.dp)
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Surface1)) {
        if (done) Column(row) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { about() }
                IconButton(onClick = onPlay) { Icon(Icons.Outlined.PlayArrow, "Play", tint = Color.White) }
            }
            Row {
                Column(Modifier.weight(1f).padding(top = 3.dp)) { state() }
                DownloadMore(item, more) { more = it }
                delete()
            }
        } else Row(row, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { about(); Spacer(Modifier.height(6.dp)); state() }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (item.status.isActive) {
                    IconButton(onClick = onPlay) { Icon(Icons.Outlined.PlayArrow, "Watch now", tint = Accent) }
                    IconButton(onClick = onPause) { Icon(Icons.Outlined.Pause, "Pause", tint = Color.White) }
                } else {
                    IconButton(onClick = onResume) { Icon(Icons.Outlined.Download, "Resume download", tint = Color.White) }
                }
                delete()
            }
        }
    }
}


/** A small coloured tag with a download's state ("Downloading", "Ready", "Failed", …). */
@Composable
fun DownloadStatusTag(item: DownloadItem) {
    val (label, tone) = app.kinostash.android.downloads.DownloadStatusText.tag(item)
    val color = when (tone) {
        app.kinostash.android.downloads.DownloadStatusText.Tone.ACTIVE -> Accent
        app.kinostash.android.downloads.DownloadStatusText.Tone.READY -> Color(0xFF7BD88F)
        app.kinostash.android.downloads.DownloadStatusText.Tone.FAILED -> Color(0xFFFF8A80)
        app.kinostash.android.downloads.DownloadStatusText.Tone.WAITING -> Color(0xFF8FC7FF)
        app.kinostash.android.downloads.DownloadStatusText.Tone.PAUSED -> Muted
    }
    Text(
        label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(50)).background(color.copy(alpha = 0.16f)).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
internal fun DownloadSectionTitle(label: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label.uppercase(), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Text("  $count", color = MutedFaint, fontSize = 12.sp)
    }
}

/** "Find a faster copy" under a torrent download that's stuck (or failed): swaps it for a better-seeded one. */
@Composable
internal fun FasterCopyButton(item: DownloadItem) {
    val stuck by app.kinostash.android.downloads.FasterCopy.stuck.collectAsState()
    if (!item.isTorrent || item.videoId == null) return
    if (item.id !in stuck && item.status != DownloadStatus.FAILED) return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var busy by remember(item.id) { mutableStateOf(false) }
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.TextButton(
            enabled = !busy,
            onClick = {
                busy = true
                scope.launch { Core.platform.toast(app.kinostash.android.downloads.FasterCopy.switch(item)); busy = false }
            },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 0.dp),
        ) {
            Icon(Icons.Outlined.Bolt, null, tint = Accent, modifier = Modifier.size(16.dp))
            Text(if (busy) " Looking for a faster copy…" else " Find a faster copy", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (item.id in stuck) Text("  Few people are sharing this one", color = Muted, fontSize = 11.sp)
    }
}

/** "Start now" under a download that waits for download hours or a charger: lets this one go anyway. */
@Composable
fun StartNowButton(item: DownloadItem) {
    if (!item.isHeldBack) return
    androidx.compose.material3.TextButton(
        onClick = { OfflineDownloads.startNow(item.id) },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) {
        Icon(Icons.Outlined.PlayArrow, null, tint = Accent, modifier = Modifier.size(16.dp))
        Text(" Start now", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** What else can be done about a finished download, behind ⋮: checking it for damage. */
@Composable
fun DownloadMore(item: DownloadItem, open: Boolean, size: androidx.compose.ui.unit.Dp = 20.dp, onOpen: (Boolean) -> Unit) {
    val choices = OfflineDownloads.choices(item).ifEmpty { return }
    Box {
        IconButton(onClick = { onOpen(true) }) { Icon(Icons.Outlined.MoreVert, "More", tint = Muted, modifier = Modifier.size(size)) }
        androidx.compose.material3.DropdownMenu(open, { onOpen(false) }) {
            choices.forEach { c ->
                androidx.compose.material3.DropdownMenuItem(
                    enabled = c.not == null, onClick = { onOpen(false); c.choose() },
                    text = { Column(Modifier.widthIn(max = 260.dp)) { Text(c.label); c.not?.let { Text(it, fontSize = 12.sp, lineHeight = 16.sp) } } },
                )
            }
        }
    }
}

/** "Repair" under a finished download that's known to be damaged: only the damaged parts are fetched again. (A link has nothing to compare it with.) */
@Composable
fun RepairButton(item: DownloadItem) {
    if (item.status != DownloadStatus.COMPLETED || item.repair || item.damaged <= 0 || !item.isTorrent) return
    androidx.compose.material3.TextButton(
        onClick = { OfflineDownloads.repair(item.id) },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) {
        Icon(Icons.Outlined.Refresh, null, tint = Accent, modifier = Modifier.size(16.dp))
        Text(" Repair", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Waiting only because of download hours or "only while charging" (Start now can let it go). */
val DownloadItem.isHeldBack: Boolean get() = status == DownloadStatus.QUEUED &&
    (error == app.kinostash.android.downloads.DownloadEngine.WINDOW_NOTE || error == app.kinostash.android.downloads.DownloadEngine.CHARGING_NOTE)

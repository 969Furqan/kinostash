@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.kinostash.android.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import app.kinostash.android.Core
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest

private val QUALITY_ORDER = app.kinostash.android.data.VideoQuality.KEYS

@Composable
fun StreamsScreen(type: String, metaId: String, videoId: String, onBack: () -> Unit, onOpenDownloads: () -> Unit) {
    // Opened straight from a link or notification, the title isn't cached yet: load it for the header.
    var meta by remember(type, metaId) { mutableStateOf(MetaCache.get(type, metaId)) }
    // Likely to play something from here: have the streaming server up before Play is pressed.
    LaunchedEffect(Unit) { Core.warmUp() }
    LaunchedEffect(type, metaId) { if (meta == null) meta = runCatching { MetaCache.load(type, metaId) }.getOrNull() }
    val video = meta?.videos?.find { it.id == videoId }
    val label = video?.let { v -> listOfNotNull(v.season?.let { s -> v.episode?.let { "S${s}E$it" } }, v.title).joinToString(" · ") }
    val title = listOfNotNull(meta?.name, label).joinToString(" · ").ifBlank { videoId }

    val copies = rememberCopies(type, videoId)
    var quality by remember { mutableStateOf<String?>(null) }
    var tag by remember { mutableStateOf<String?>(null) } // e.g. only HDR or only REMUX
    // Which torrent files are queued or downloading (not their progress).
    val queued by OfflineDownloads.store.items.collectDerived { all ->
        // Pair -> finished? (recomposes when one finishes, so "downloaded" shows up)
        all.filter { it.infoHash != null && it.status != DownloadStatus.FAILED }.associate { (it.infoHash to it.fileIdx) to (it.status == DownloadStatus.COMPLETED) }
    }
    var linkMenu by remember { mutableStateOf<StreamItem?>(null) }
    val lastKey by Core.lastStreams.byVideo.collectDerived { it[videoId] }
    // Every addon has answered: get the copy Play would pick ready (finds its peers in the background).
    LaunchedEffect(copies.list, copies.loading) { if (!copies.loading) Core.warmBest(type, metaId, copies.list) }

    // Another episode of a show: the one from the release you've been watching is what Play would take.
    val release = remember(metaId, videoId) { app.kinostash.android.player.TrackMemory.release(metaId) }
    fun request(s: StreamItem) = PlayRequest(
        stream = s, title = title, metaType = type, metaId = metaId, videoId = videoId,
        metaName = meta?.name ?: title, poster = meta?.poster, label = label,
    )

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Tap to watch · hold for the link · ⬇ to download", fontSize = 12.sp, color = Muted)
            }
        }
        val list = copies.list
        if (list.isEmpty() && copies.loading) { Loading(); return@Column }
        if (copies.loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = androidx.compose.ui.graphics.Color.Transparent)
        if (list.isEmpty()) {
            val (head, body) = StreamsNotice.empty(copies.failed, copies.asking)
            EmptyState(Icons.Outlined.CloudOff, head, body,
                action = { androidx.compose.material3.OutlinedButton(onClick = copies.again) { Text("Try again", color = Accent) } })
            return@Column
        }
        StreamsNotice.missing(copies.failed, copies.asking)?.let { note ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(note, fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                TextButton(onClick = copies.again) { Text("Try again", color = Accent, maxLines = 1) }
            }
        }
        val sound = remember(list, meta) { app.kinostash.android.player.Sound.wish(type, metaId, list) }
        val metered by app.kinostash.android.data.Connectivity.metered.collectAsState()
        val best = app.kinostash.android.data.StreamPicker.pick(list, app.kinostash.android.player.TrackMemory.quality(metaId), release = release, sound = sound, room = remember(list, metered) { app.kinostash.android.player.MobileData.room(type, metaId) })
        if (best != null) {
            ButtonPair(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                androidx.compose.material3.Button(
                    onClick = { Core.player.play(request(best)) },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent),
                                    ) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Play · ${app.kinostash.android.data.VideoQuality.label(best.quality) ?: "best"}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                androidx.compose.material3.OutlinedButton(
                    onClick = {
                        OfflineDownloads.enqueue(best,
                            DownloadMeta(
                                title = title, poster = meta?.poster, metaType = type, metaId = metaId, videoId = videoId,
                                showName = meta?.name ?: title, season = video?.season, episode = video?.episode, episodeTitle = video?.title,
                            ),
                        )
                        Core.platform.toast("Downloading ${app.kinostash.android.data.VideoQuality.label(best.quality) ?: ""} · ${best.seeders ?: 0} seeders")
                    },
                                    ) { Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(4.dp)); Text("Download", maxLines = 1) }
            }
            // A linked TV: send the same pick there instead.
            PlayOnTvButton({ request(best) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            if (Core.groups.hostedFor(metaId).isNotEmpty()) {
                var pick by remember { mutableStateOf(false) }
                TextButton(onClick = { pick = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Download best for a group…", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (pick) PickGroupDialog("Download for which group?", onlyHosted = true) { g ->
                    pick = false
                    if (g != null) Core.groups.shareDownload(
                        g.id, best,
                        DownloadMeta(title, meta?.poster, type, metaId, videoId, meta?.name ?: title, video?.season, video?.episode, video?.title),
                    )
                }
            }
        }
        val qualities = QUALITY_ORDER.filter { q -> list.any { it.quality == q } }
        val tagsHere = remember(list) { app.kinostash.android.data.StreamTags.ORDER.filter { t -> list.any { t in it.tags } } }
        if (qualities.size > 1 || tagsHere.isNotEmpty()) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(quality == null && tag == null, { quality = null; tag = null }, { Text("All") }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim)) }
                if (qualities.size > 1) items(qualities) { q ->
                    FilterChip(quality == q, { quality = if (quality == q) null else q }, { Text(app.kinostash.android.data.VideoQuality.label(q) ?: q) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
                }
                // Picture/sound filters, after the qualities; they combine with a quality.
                items(tagsHere) { t ->
                    FilterChip(tag == t, { tag = if (tag == t) null else t }, { Text(t) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
                }
            }
        }
        linkMenu?.let { StreamLinkDialog(it, metaId, onForget = copies.again) { linkMenu = null } }
        // Better copies from slower addons go in above the ones showing: stay with the best.
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        KeepTop(listState, list, quality, tag, lastKey)
        LazyColumn(state = listState, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // What you played last time for this video first, marked.
            // Last played first, then the best pick (what Play chooses), then the rest.
            val pinned = app.kinostash.android.data.LastStreams.pinFirst(sound.order(list).filter { (quality == null || it.quality == quality) && (tag == null || tag in it.tags) }, best?.key)
            val shown = app.kinostash.android.data.LastStreams.pinFirst(pinned, lastKey)
            val keys = app.kinostash.android.data.UniqueKeys.of(shown) { it.key }
            items(shown.size, key = { keys[it] }, contentType = { "stream" }) { i ->
                val s = shown[i]
                val downloaded = OfflineDownloads.completedFileFor(s) != null
                val inQueue = !downloaded && s.infoHash != null && queued[s.infoHash to s.fileIdx] == false
                Column(motionItem()) {
                SoundHeading(sound, shown, i)
                Card(colors = CardDefaults.cardColors(containerColor = Surface1)) {
                    Row(
                        // Long-press: copy the magnet or link, open it in another app, or share it.
                        Modifier.fillMaxWidth().combinedClickable(onClick = { Core.player.play(request(s).copy(byHand = true)) }, onLongClick = { linkMenu = s }).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The whole card plays; no separate play icon, so the text gets the width.
                        Column(Modifier.weight(1f)) {
                            // The facts as small tags (they wrap instead of being cut off); the description below is two lines.
                            androidx.compose.foundation.layout.FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (s.key == lastKey) StreamTag("Last played", strong = true)
                                if (best != null && s.key == best.key) StreamTag(if (release?.has(s) == true) "★ Same release" else "★ Best pick", strong = true)
                                StreamFacts(s, sound = sound)
                                if (downloaded) StreamTag("On this device", strong = true) else if (inQueue) StreamTag("Downloading", strong = true)
                            }
                            Spacer(Modifier.height(4.dp))
                            // The stream's name comes first; where sources are merged, which ones goes after it, or under it when short of room.
                            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(s.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.CenterVertically))
                                if (s.addonName.contains(" + ")) Text(s.sourceLabel, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.CenterVertically))
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(app.kinostash.android.data.ReleaseName.readable(s.description), fontSize = 12.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        ShareStreamButton(
                            s,
                            DownloadMeta(title, meta?.poster, type, metaId, videoId, meta?.name ?: title, video?.season, video?.episode, video?.title),
                        )
                        FilledTonalIconButton(
                            enabled = !downloaded && !inQueue,
                            onClick = {
                                OfflineDownloads.enqueue(s,
                                    DownloadMeta(
                                        title = title, poster = meta?.poster, metaType = type, metaId = metaId, videoId = videoId,
                                        showName = meta?.name ?: title, season = video?.season, episode = video?.episode,
                                        episodeTitle = video?.title,
                                    ),
                                )
                                Core.platform.toast("Added to Downloads")
                            },
                        ) {
                            Icon(if (downloaded || inQueue) Icons.Outlined.DownloadDone else Icons.Outlined.Download, "Download")
                        }
                    }
                }
                }
            }
        }
    }
}

/** Long-press menu for a stream: copy, open elsewhere, share. */
@Composable
private fun StreamLinkDialog(s: StreamItem, metaId: String, onForget: () -> Unit, onClose: () -> Unit) {
    val link = remember(s) { app.kinostash.android.data.StreamLinks.copyable(s) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text(app.kinostash.android.data.VideoQuality.label(s.quality)?.let { "$it · ${s.sourceLabel}" } ?: s.sourceLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (link == null) Text("This stream has no link that works outside Kinostash.", color = Muted, fontSize = 13.sp)
                else {
                    TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(link)); Core.platform.toast(if (s.infoHash != null) "Magnet link copied" else "Link copied"); onClose() }) {
                        Text(if (s.infoHash != null) "Copy magnet link" else "Copy link", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { Core.platform.openUrl(link); onClose() }) { Text("Open in another app", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    TextButton(onClick = { Core.platform.shareText(s.name, link); onClose() }) { Text("Share", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (Core.links.canForget(s, metaId)) TextButton(onClick = { Core.links.forget(s); onForget(); onClose() }) { Text("Forget this link", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
internal fun StreamTag(text: String, strong: Boolean = false, quiet: Boolean = false, dot: androidx.compose.ui.graphics.Color? = null) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(5.dp)
    Row(
        // Quiet tags (codec details) are outlined so the facts that matter (quality, size, speed) stand out.
        Modifier.clip(shape).then(
            if (quiet) Modifier.border(1.dp, Surface2, shape) else Modifier.background(if (strong) Accent else Surface2),
        ).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(7.dp).clip(androidx.compose.foundation.shape.CircleShape).background(dot))
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            color = when {
                strong -> androidx.compose.ui.graphics.Color(0xFF1A1205)
                quiet -> Muted
                else -> androidx.compose.ui.graphics.Color(0xFFD0D3DA)
            },
        )
    }
}

/** The stream's facts as tags: quality, size, how fast it should start, then picture/sound details. */
@Composable
internal fun StreamFacts(s: app.kinostash.android.data.StreamItem, maxDetails: Int = 3, sound: app.kinostash.android.data.SoundWish = app.kinostash.android.data.SoundWish.ANY) {
    app.kinostash.android.data.VideoQuality.label(s.quality)?.let { StreamTag(it, strong = true) }
    s.sizeLabel?.let { StreamTag(it) }
    app.kinostash.android.data.StreamLabels.healthLabel(s.seeders)?.let { StreamTag(it, dot = healthColor(s.seeders)) }
    sound.label(s)?.let { StreamTag(it) }
    s.tags.take(maxDetails).forEach { StreamTag(it, quiet = true) }
}

/** Above the first of [shown] that doesn't sound as you want: what these are ("In other languages"). */
@Composable
internal fun SoundHeading(sound: app.kinostash.android.data.SoundWish, shown: List<app.kinostash.android.data.StreamItem>, i: Int) {
    if (sound.any || i == 0) return
    val group = sound.group(shown[i])
    if (group == app.kinostash.android.data.SoundWish.AMONG || group == sound.group(shown[i - 1])) return
    Text(sound.heading(group), color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 8.dp))
}

internal fun healthColor(seeders: Int?): androidx.compose.ui.graphics.Color = when (app.kinostash.android.data.StreamLabels.health(seeders)) {
    app.kinostash.android.data.StreamLabels.Health.FAST -> androidx.compose.ui.graphics.Color(0xFF5BD18B)
    app.kinostash.android.data.StreamLabels.Health.GOOD -> androidx.compose.ui.graphics.Color(0xFFA5D46A)
    app.kinostash.android.data.StreamLabels.Health.SLOW -> androidx.compose.ui.graphics.Color(0xFFFFB74D)
    else -> androidx.compose.ui.graphics.Color(0xFFEF7070)
}

package app.kinostash.android.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.height
import app.kinostash.android.Core
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Partial
import app.kinostash.android.data.Release
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import app.kinostash.android.player.MobileData
import app.kinostash.android.data.Room

/** Shared logic for titles and episodes: watched marks, downloads, playing local copies. */
object TitleActions {
    /** A finished download of this video (movie id or episode id), if any. */
    fun downloaded(videoId: String, items: List<DownloadItem> = OfflineDownloads.store.items.value): DownloadItem? =
        items.firstOrNull { it.videoId == videoId && it.status == DownloadStatus.COMPLETED && it.filePath?.let { p -> java.io.File(p).exists() } == true }

    fun downloading(videoId: String, items: List<DownloadItem> = OfflineDownloads.store.items.value): DownloadItem? =
        items.firstOrNull { it.videoId == videoId && it.status.isActive }

    /** One of this video that isn't finished: on its way or waiting, else one you paused, else one that failed. (None when it's here already.) */
    fun unfinished(videoId: String, items: List<DownloadItem> = OfflineDownloads.store.items.value): DownloadItem? =
        OfflineDownloads.of(videoId, items)?.takeIf { it.status != DownloadStatus.COMPLETED }

    fun hasDownloads(metaId: String, items: List<DownloadItem> = OfflineDownloads.store.items.value) =
        items.any { it.metaId == metaId && it.status == DownloadStatus.COMPLETED }

    private fun entry(meta: MetaDetail, videoId: String, label: String?) =
        WatchEntry(videoId, meta.id, meta.type, meta.name, meta.poster, label, 1, 1, System.currentTimeMillis())

    /** The episode after [videoId] in airing order (specials left out), if it's already out. */
    fun nextEpisode(meta: MetaDetail, videoId: String): Video? {
        val ordered = meta.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        val i = ordered.indexOfFirst { it.id == videoId }
        if (i < 0) return null
        return ordered.getOrNull(i + 1)?.takeIf { (it.releasedAt ?: 0) <= System.currentTimeMillis() }
    }

    fun label(v: Video) = listOfNotNull(v.season?.let { s -> v.episode?.let { "S${s}E$it" } }, v.title).joinToString(" · ")

    fun setWatched(meta: MetaDetail, videos: List<Video>, watched: Boolean) =
        Core.history.setWatched(videos.map { entry(meta, it.id, label(it)) }, watched)

    fun setMovieWatched(meta: MetaDetail, watched: Boolean) =
        Core.history.setWatched(listOf(entry(meta, meta.id, null)), watched)

    /** Episodes that have aired (marking a whole series watched shouldn't include future ones). */
    fun aired(meta: MetaDetail) = meta.videos.filter { (it.season ?: 1) > 0 && (it.releasedAt ?: 0) <= System.currentTimeMillis() }

    /**
     * Play the downloaded copy directly if there is one, or an unfinished download from its own
     * source (needs internet). False when there's no download (caller shows streams).
     */
    fun playIfDownloaded(videoId: String): Boolean {
        val d = downloaded(videoId)
            ?: OfflineDownloads.store.items.value.firstOrNull { it.videoId == videoId && it.status != DownloadStatus.FAILED && it.status != DownloadStatus.COMPLETED }
            ?: return false
        Core.player.playDownload(d)
        return true
    }

    /**
     * Going on with something from outside the app: [videoId] was up when the list was made. You may have watched it since,
     * here or on another device; then it's whatever you left off in or comes next.
     */
    suspend fun goOn(type: String, metaId: String, videoId: String): String? {
        val now = Core.history.continueWatching().firstOrNull { it.metaId == metaId }?.videoId
            ?: if (!Core.history.isWatched(videoId)) videoId
            else runCatching { app.kinostash.android.ui.HomeRows.nextEpisodes(listOf(metaId)) }.getOrNull()?.firstOrNull()?.video?.id ?: videoId
        return watch(type, metaId, now)
    }

    /** "Watch" on a notification: the downloaded copy, else the best stream. Returns a message when nothing could play. */
    suspend fun watch(type: String, metaId: String, videoId: String): String? {
        if (playIfDownloaded(videoId)) return null
        val meta = runCatching { MetaCache.soon(type, metaId) }.getOrNull() ?: return "Couldn't load it. Check your internet and try again."
        val video = meta.videos.firstOrNull { it.id == videoId }
        Core.platform.toast("Starting ${video?.let { label(it).substringBefore(" · ") } ?: meta.name}…")
        return playBest(meta, video)
    }

    /** Episodes whose stream is being looked up before they join the download queue. */
    val preparing = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())

    /**
     * Queue several episodes at once. Runs in the app scope (keeps going if you leave the screen),
     * finds the best stream for each in turn, then the downloader works through the queue.
     */
    fun queueDownloads(meta: MetaDetail, videos: List<Video>, groupId: String? = null) {
        val todo = videos.filter { (groupId != null || downloaded(it.id) == null && downloading(it.id) == null) && it.id !in preparing.value }
        if (todo.isEmpty()) { Core.platform.toast("Already downloaded or in the queue"); return }
        preparing.value = preparing.value + todo.map { it.id }
        Core.platform.toast("Adding ${todo.size} episode${if (todo.size == 1) "" else "s"} to the download queue…")
        Core.appScope.launch {
            var queued = 0
            val failed = mutableListOf<String>()
            for (v in todo) {
                val msg = runCatching { autoDownload(meta, v, groupId) }.getOrElse { "Failed" }
                if (isComing(msg)) queued++ else failed += label(v).substringBefore(" · ")
                preparing.value = preparing.value - v.id
            }
            val text = "Queued $queued of ${todo.size}" + if (failed.isNotEmpty()) " · no stream for ${failed.take(4).joinToString(", ")}${if (failed.size > 4) "…" else ""}" else ""
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { Core.platform.toast(text, long = true) }
        }
    }

    /**
     * One tap to watch: your downloaded copy if there is one, otherwise the best stream by your
     * quality setting (the same pick as Download). Returns a message when nothing could play.
     * [party]: the watch party it's for. [open]: what plays it, when that isn't this device's player. [none]: gets the message
     * instead when every addon has answered and there's no copy yet.
     */
    suspend fun playBest(meta: MetaDetail, video: Video?, ask: Boolean = true, party: app.kinostash.android.groups.PartyRef? = null, none: ((String) -> Unit)? = null, open: ((app.kinostash.android.player.PlayRequest) -> Unit)? = null): String? {
        val videoId = video?.id ?: meta.id
        if (party == null && open == null && playIfDownloaded(videoId)) return null
        if (videoId in preparing.value) return null
        preparing.value = preparing.value + videoId
        try {
            // Carrying on with a video: the copy you were watching (the resume point is in that file);
            // otherwise the best one for your quality setting, or for the quality you changed this show to
            // while watching. One slow addon doesn't hold it up.
            // The next episode comes from the release you've been watching, when that's as good.
            val quality = app.kinostash.android.player.TrackMemory.quality(meta.id)
            val release = app.kinostash.android.player.TrackMemory.release(meta.id)
            val lastKey = Core.lastStreams.byVideo.value[videoId]?.takeIf { Core.history.positionFor(videoId) > 0 }
            // On mobile data: only what fits, if that's what you chose.
            var room = MobileData.room(meta.type, meta.id)
            // (Not when it was another episode that an addon had mixed in, unless you picked it.)
            fun watched(copies: List<StreamItem>) = copies.firstOrNull { lastKey != null && it.isPlayable && it.key == lastKey && room?.has(it) != false && (it.other == null || (release?.byHand == true && release.has(it))) }
            fun pick(copies: List<StreamItem>, room: Room?) = StreamPicker.pick(copies, quality, release = release, sound = sound(meta, copies), room = room)
            val copies = Core.addons.streamsSoon(meta.type, videoId) { list ->
                val wait = StreamPicker.patienceMs(pick(list, room), quality, release, sound(meta, list), room)
                if (watched(list) != null) 0 else if (lastKey != null && wait != null) StreamPicker.LONG_WAIT_MS else wait
            }
            fun best(copies: Partial<StreamItem>) = watched(copies.items) ?: pick(copies.items, room)
            var late = copies
            var best = best(copies) ?: secondChance(meta, videoId, copies)?.let { late = it; best(it) } ?: return nothing(meta, videoId, late).let { words ->
                if (none == null || late.failed.isNotEmpty() || !app.kinostash.android.data.Connectivity.online.value || late.items.any { it.opensElsewhere }) words else { none(words); null }
            }
            if (ask && !best.own && MobileData.mustAsk(best, meta.type, meta.id)) {
                val hours = MobileData.hours(meta.type, meta.id)
                val offers = app.kinostash.android.data.DataUse.entries.map { use -> MobileData.Offer(use, if (use.mbPerHour == null) best else pick(late.items, use.room(hours))) }
                // (With only one copy to play the answer changes nothing: it's asked another time.)
                if (offers.any { it.copy?.key != best.key }) {
                    MobileData.ask(offers) ?: return null
                    room = MobileData.room(meta.type, meta.id)
                    best = best(late) ?: best
                }
            }
            val label = video?.let { label(it) }
            val note = if (watched(late.items) != null) null
                else sound(meta, late.items).note(best) ?: room?.let { MobileData.note(best, pick(late.items, null)) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                note?.let { Core.platform.toast(it) }
                (open ?: Core.player::play)(
                    app.kinostash.android.player.PlayRequest(
                        stream = best, title = listOfNotNull(meta.name, label).joinToString(" · "), metaType = meta.type, metaId = meta.id,
                        videoId = videoId, metaName = meta.name, poster = meta.poster, label = label, party = party,
                    ),
                )
            }
            return null
        } finally {
            preparing.value = preparing.value - videoId
        }
    }

    /** The copy to download: a season comes from one release where it can (one torrent for all of it is quicker, too). */
    fun pickToDownload(meta: MetaDetail, copies: List<StreamItem>): StreamItem? {
        val last = OfflineDownloads.store.items.value.filter { it.metaId == meta.id && it.metaType != "movie" }.maxByOrNull { it.addedAt }
        val release = last?.let { Release(it.infoHash, it.groups) } ?: app.kinostash.android.player.TrackMemory.release(meta.id)
        return StreamPicker.pick(copies, Core.settings.quality, forDownload = true, maxBytes = Core.settings.downloadMaxBytes, release = release, sound = sound(meta, copies), hours = MobileData.hours(meta.type, meta.id))
    }

    /** What [meta] should sound like. */
    fun sound(meta: MetaDetail, copies: List<StreamItem>) = app.kinostash.android.player.Sound.wish(meta.type, meta.id, copies, meta.takeIf { !it.countriesGuessed } ?: MetaCache.get(meta.type, meta.id) ?: meta)

    /** Every addon's copies: a download is worth waiting for the best one. */
    private suspend fun allCopies(meta: MetaDetail, videoId: String): Partial<StreamItem> {
        val all = Core.addons.streamsFlow(meta.type, videoId).last()
        // (One that didn't answer gets a second chance when nobody else has it.)
        return if (all.items.none { it.isPlayable } && all.failed.isNotEmpty()) Core.addons.askMissing(meta.type, videoId) ?: all else all
    }

    /** Nothing to play yet, and an addon didn't answer: it's asked once more (often it has it by now), unless it's been failing for a while. */
    private suspend fun secondChance(meta: MetaDetail, videoId: String, copies: Partial<StreamItem>): Partial<StreamItem>? {
        if (!app.kinostash.android.data.Connectivity.online.value) return null
        val worthIt = Core.addons.addons.value.filter { a ->
            a.name in copies.failed && app.kinostash.android.data.AddonClient.health.statusOf(a.baseUrl)?.state != app.kinostash.android.data.AddonHealth.State.DOWN
        }.map { it.name }.distinct()
        if (worthIt.isEmpty()) return null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { Core.platform.toast(StreamsNotice.askingAgain(worthIt)) }
        return Core.addons.askMissing(meta.type, videoId)
    }

    /** Play on a title's own page: it says why there's nothing, and when nobody has it yet you can be told once somebody does. */
    suspend fun playOrTell(meta: MetaDetail, video: Video?) { playBest(meta, video, none = { TellMe.offer(it, meta, video) })?.let { Core.platform.toast(it) } }

    /** What to say when there's no copy to play or download among [copies]. */
    private suspend fun nothing(meta: MetaDetail, videoId: String, copies: Partial<StreamItem>): String {
        val online = app.kinostash.android.data.Connectivity.online.value; val elsewhere = copies.items.filter { it.opensElsewhere }.map { it.name }.distinct()
        return StreamsNotice.nothingToPlay(copies.failed, online, elsewhere, unlisted = online && copies.failed.isEmpty() && elsewhere.isEmpty() && Core.addons.isUnlisted(meta.type, videoId))
    }

    /** Plan a movie night in [groupId] at [at]: the best stream is shared, so it downloads to everyone beforehand. */
    suspend fun planNight(meta: MetaDetail, groupId: String, at: Long, video: Video? = null): String {
        val videoId = video?.id ?: meta.id
        val copies = Core.addons.streams(meta.type, videoId)
        val stream = StreamPicker.pick(copies, Core.settings.quality, forDownload = true, maxBytes = Core.settings.downloadMaxBytes, sound = sound(meta, copies))
        val title = listOfNotNull(meta.name, video?.let { label(it) }).joinToString(" · ")
        val dmeta = DownloadMeta(title, meta.poster, meta.type, meta.id, videoId, meta.name, video?.season, video?.episode, video?.title)
        Core.groups.planNight(groupId, stream, dmeta, at)
        return "${if (video != null) "Watch night" else "Movie night"} planned: $title, ${app.kinostash.android.groups.NightTimes.label(at, System.currentTimeMillis())}" +
            if (stream == null) " (no stream found to download ahead)" else ""
    }

    /** Start a watch party for [video] with [groupId] right now (your downloaded copy, else the best stream). Null when it started. */
    suspend fun watchTogetherNow(meta: MetaDetail, video: Video, groupId: String): String? {
        val have = downloaded(video.id)
        val stream = if (have != null) null else {
            val quality = app.kinostash.android.player.TrackMemory.quality(meta.id)
            fun pick(list: List<StreamItem>) = StreamPicker.pick(list, quality, sound = sound(meta, list))
            val copies = Core.addons.streamsSoon(meta.type, video.id) { StreamPicker.patienceMs(pick(it), quality, sound = sound(meta, it)) }
            var late = copies
            pick(copies.items) ?: secondChance(meta, video.id, copies)?.let { late = it; pick(it.items) } ?: return nothing(meta, video.id, late)
        }
        val dmeta = DownloadMeta(listOf(meta.name, label(video)).joinToString(" · "), meta.poster, meta.type, meta.id, video.id, meta.name, video.season, video.episode, video.title)
        app.kinostash.android.groups.WatchParties.startNight(groupId, app.kinostash.android.groups.MovieNight("now", dmeta, stream, System.currentTimeMillis(), Core.groups.myId, Core.groups.myName))
        return null
    }

    /** For a whole show: the next episode to watch (first aired one not watched yet), else the first aired one. */
    fun nextToWatch(meta: MetaDetail): Video? = aired(meta).let { a -> a.firstOrNull { !Core.history.isWatched(it.id) } ?: a.firstOrNull() }

    /** Whether those words of [autoDownload] say that it's on its way (or here already). */
    fun isComing(words: String) = COMING.any(words::startsWith)
    private val COMING = listOf("Downloading", "Already", "Trying")

    /** Downloads exactly this [copy], picked from the list. What there is of it already carries on, also when it was paused or had failed. Says what happens. */
    fun download(copy: StreamItem, about: DownloadMeta): String {
        val had = OfflineDownloads.of(copy, about.videoId)?.takeIf { !OfflineDownloads.isGone(it) }
        OfflineDownloads.enqueue(copy, about) ?: return "This stream can't be downloaded"
        return if (had != null) carriesOn(had) else "Added to Downloads · ${facts(copy)}".trimEnd(' ', '·')
    }

    /** What to say when [had] is asked for again. */
    private fun carriesOn(had: DownloadItem): String = when {
        had.status == DownloadStatus.COMPLETED -> "Already downloaded" + if (OfflineDownloads.isAway(had)) ", ${OfflineDownloads.awayWords(had)}" else ""
        had.status == DownloadStatus.FAILED -> "Trying the download again"
        had.status == DownloadStatus.PAUSED -> "Downloading again" + if (had.progress > 0) ", from ${(had.progress * 100).toInt()}%" else ""
        else -> "Already in Downloads: " + app.kinostash.android.downloads.DownloadStatusText.together(listOf(had))
    }

    private fun facts(s: StreamItem) = listOfNotNull(app.kinostash.android.data.VideoQuality.label(s.quality), s.sizeLabel).joinToString(" ")

    /**
     * Downloads a movie or an episode: the best copy by your quality setting. One you paused carries on instead; one that failed is
     * tried again with another copy, if there's one. Says what happens (see [isComing]).
     */
    suspend fun autoDownload(meta: MetaDetail, video: Video?, groupId: String? = null): String {
        val videoId = video?.id ?: meta.id
        if (groupId != null) {
            // For a group: share what's already here (same file for everyone), or pick the best stream.
            val title = listOfNotNull(meta.name, video?.let { label(it) }).joinToString(" · ")
            val dmeta = DownloadMeta(title, meta.poster, meta.type, meta.id, videoId, meta.name, video?.season, video?.episode, video?.title)
            val existing = OfflineDownloads.of(videoId)?.takeIf { it.status != DownloadStatus.FAILED }
            val stream = existing?.source ?: allCopies(meta, videoId).let { all ->
                StreamPicker.pick(all.items, Core.settings.quality, forDownload = true, maxBytes = Core.settings.downloadMaxBytes, sound = sound(meta, all.items)) ?: return nothing(meta, videoId, all)
            }
            Core.groups.shareDownload(groupId, stream, dmeta)
            return "Downloading for the group"
        }
        val had = OfflineDownloads.of(videoId)?.takeIf { !OfflineDownloads.isGone(it) }
        if (had != null && had.status != DownloadStatus.FAILED) {
            if (had.status == DownloadStatus.PAUSED) OfflineDownloads.resume(had.id)
            return carriesOn(had)
        }
        val all = allCopies(meta, videoId)
        // (Not one again that has just failed, as long as there's another.)
        val failed = app.kinostash.android.downloads.FasterCopy.tried(videoId) + listOfNotNull(had?.sourceUrl)
        val best = pickToDownload(meta, all.items.filter { OfflineDownloads.sourceUrlOf(it) !in failed }) ?: pickToDownload(meta, all.items)
        if (best == null) return if (had != null) { OfflineDownloads.resume(had.id); carriesOn(had) } else nothing(meta, videoId, all)
        val title = listOfNotNull(meta.name, video?.let { label(it) }).joinToString(" · ")
        OfflineDownloads.enqueue(best,
            DownloadMeta(
                title = title, poster = meta.poster, metaType = meta.type, metaId = meta.id, videoId = videoId,
                showName = meta.name, season = video?.season, episode = video?.episode, episodeTitle = video?.title,
            ),
        ) ?: return "This stream can't be downloaded"
        if (had != null && had.sourceUrl == OfflineDownloads.sourceUrlOf(best)) return carriesOn(had)
        return "Downloading ${if (had != null) "another copy: " else ""}${facts(best)}".trim() +
            (sound(meta, all.items).note(best)?.let { ". $it" } ?: "")
    }
}

/** Long-press menu for a whole title (poster in catalogs, search, library). */
@Composable
fun TitleMenu(type: String, id: String, name: String, poster: String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val library by Core.library.items.collectAsState()
    val inLibrary = library.any { it.id == id }
    var showCategories by remember { mutableStateOf(false) }
    val item = LibraryItem(id, type, name, poster, System.currentTimeMillis())

    if (showCategories) { CategoryDialog(item, onDismiss); return }
    var planNight by remember { mutableStateOf(false) }
    if (planNight) { PlanNightDialog(type, id) { planNight = false; onDismiss() }; return }
    var suggest by remember { mutableStateOf(false) }
    if (suggest) {
        PickGroupDialog("Suggest to which group?", onlyHosted = false) { g ->
            suggest = false
            if (g != null) { Core.groups.addToWatchlist(g.id, type, id, name, poster); Core.platform.toast("Added to ${Core.groups.live.value[g.id]?.name ?: g.name}'s watchlist") }
            onDismiss()
        }
        return
    }
    var pickGroup by remember { mutableStateOf(false) }
    if (pickGroup) {
        PickGroupDialog("Download for which group?", onlyHosted = true) { g ->
            pickGroup = false
            if (g != null) scope.launch {
                val meta = runCatching { MetaCache.load(type, id) }.getOrNull()
                Core.platform.toast(if (meta != null) TitleActions.autoDownload(meta, null, g.id) else "Couldn't load details")
                onDismiss()
            }
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name, maxLines = 2) },
        text = {
            Column {
                MenuItem(if (inLibrary) "Remove from library" else "Add to library") {
                    if (inLibrary) LibraryUndo.remove(id) else Core.library.add(item); onDismiss()
                }
                MenuItem("Add to category…") { showCategories = true }
                MenuItem("Mark as watched") {
                    scope.launch {
                        val meta = runCatching { MetaCache.load(type, id) }.getOrNull()
                        if (meta != null) {
                            if (type == "movie" || meta.videos.isEmpty()) TitleActions.setMovieWatched(meta, true)
                            else TitleActions.setWatched(meta, TitleActions.aired(meta), true)
                        }
                        onDismiss()
                    }
                }
                MenuItem("Mark as not watched") {
                    scope.launch {
                        val meta = runCatching { MetaCache.load(type, id) }.getOrNull()
                        if (meta != null) {
                            if (type == "movie" || meta.videos.isEmpty()) TitleActions.setMovieWatched(meta, false)
                            else TitleActions.setWatched(meta, meta.videos, false)
                        }
                        onDismiss()
                    }
                }
                if (Core.groups.groupsFor(id).isNotEmpty()) MenuItem("Suggest to a group's watchlist…") { suggest = true }
                if (Core.groups.groupsFor(id).isNotEmpty()) MenuItem(if (type == "movie") "Plan a movie night…" else "Plan a watch night (next episode)…") { planNight = true }
                if (type == "movie" && Core.groups.hostedFor(id).isNotEmpty()) MenuItem("Download for a group…") { pickGroup = true }
                if (type == "movie") MenuItem("Download (best quality)") {
                    scope.launch {
                        val meta = runCatching { MetaCache.load(type, id) }.getOrNull()
                        val msg = if (meta != null) TitleActions.autoDownload(meta, null) else "Couldn't load details"
                        Core.platform.toast(msg)
                        onDismiss()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** In a show's download menu: its new episodes download by themselves, ticked while they do. Not for a show that's over. */
@Composable
fun NewEpisodesItem(meta: MetaDetail, onDone: () -> Unit) {
    val smart = app.kinostash.android.downloads.SmartDownloads
    val shows by smart.followed.shows.collectAsState()
    val on = smart.looksAfter(shows.firstOrNull { it.metaId == meta.id })
    if (!on && meta.status.equals("Ended", true)) return
    androidx.compose.material3.DropdownMenuItem(
        text = { Text("New episodes automatically") },
        trailingIcon = if (on) { { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Check, "On", tint = Accent) } } else null,
        onClick = { onDone(); smart.follow(meta, !on) },
    )
}

@Composable
fun MenuItem(label: String, onClick: () -> Unit) {
    Text(label, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp))
}

/** Pick which of your library categories a title belongs to; create new ones here too. */
@Composable
fun CategoryDialog(item: LibraryItem, onDismiss: () -> Unit) {
    val cats by Core.library.categories.collectAsState()
    var chosen by remember { mutableStateOf(Core.library.categoriesOf(item.id)) }
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Categories") },
        text = {
            Column {
                if (cats.isEmpty()) Text("No categories yet. Create one below.", color = Muted, fontSize = 13.sp)
                cats.keys.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = if (c in chosen) chosen - c else chosen + c },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = c in chosen, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = Accent))
                        Spacer(Modifier.width(8.dp))
                        Text(c)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val add = { Core.library.createCategory(newName); chosen = chosen + newName.trim(); newName = "" }
                    OutlinedTextField(newName, { newName = it }, singleLine = true, placeholder = { Text("New category", maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.weight(1f),
                        keyboardOptions = lastField(), keyboardActions = submit(newName.isNotBlank(), add))
                    TextButton(enabled = newName.isNotBlank(), onClick = add) { Text("Add", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { Core.library.setCategories(item, chosen); onDismiss() }) { Text("Save", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** Plan a movie night for a movie: pick the group (when you're in several), then the time. */
@Composable
fun PlanNightDialog(type: String, id: String, videoId: String? = null, groupId: String? = null, onDone: () -> Unit) {
    val groups by Core.groups.groups.collectAsState()
    var group by remember { mutableStateOf(groups.firstOrNull { it.id == groupId } ?: groups.singleOrNull()) }
    val scope = rememberCoroutineScope()
    val g = group
    if (g == null) { PickGroupDialog("Movie night with which group?", onlyHosted = false) { picked -> if (picked == null) onDone() else group = picked }; return }
    val options = remember { app.kinostash.android.groups.NightTimes.options(System.currentTimeMillis()) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (type == "movie") "When's movie night?" else "When's watch night?") },
        text = {
            Column {
                Text("Everyone in ${Core.groups.live.value[g.id]?.name ?: g.name} gets it on their list and a reminder, and it downloads to their devices beforehand.", color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                options.forEach { (label, at) ->
                    MenuItem(label) {
                        scope.launch {
                            val meta = runCatching { MetaCache.load(type, id) }.getOrNull()
                            // A show: the episode picked, or the next one to watch.
                            val video = meta?.takeIf { type != "movie" && it.videos.isNotEmpty() }?.let { m -> videoId?.let { v -> m.videos.find { it.id == v } } ?: TitleActions.nextToWatch(m) }
                            Core.platform.toast(
                                when {
                                    meta == null -> "Couldn't load details"
                                    type != "movie" && meta.videos.isNotEmpty() && video == null -> "No aired episodes to plan"
                                    else -> TitleActions.planNight(meta, g.id, at, video)
                                },
                            )
                            onDone()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

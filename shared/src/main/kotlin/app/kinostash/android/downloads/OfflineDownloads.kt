package app.kinostash.android.downloads

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kinostash.android.data.PlaybackProblem
import app.kinostash.android.data.StreamItem
import app.kinostash.android.Core
import app.kinostash.android.platform.Prefs
import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

/** Info about what is being downloaded, for naming and grouping. */
data class DownloadMeta(
    val title: String,
    val poster: String?,
    val metaType: String,
    val metaId: String,
    val videoId: String,
    val showName: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
)

/**
 * Offline downloads. Torrents are downloaded through Stremio's streaming server: it already turns
 * any torrent file into an HTTP stream, so a download reads that stream from start to finish into
 * a file on the phone. Direct HTTP streams (e.g. debrid links) are fetched the same way.
 */
object OfflineDownloads {
    private var storeRef: DownloadStore? = null
    private lateinit var prefs: Prefs

    fun init() {
        storeRef = DownloadStore(Core.platform)
        prefs = Core.platform.prefs("downloads")
        _wifiOnly.value = prefs.getBoolean("wifi_only", true)
        _maxActive.value = prefs.getInt("max_active", DEFAULT_ACTIVE).coerceIn(1, CONCURRENT_CHOICES.last())
        locate()
        thread(name = "downloads-places") { runCatching { lookForPlaces(); Leftovers.tidy() } }
    }

    val store: DownloadStore get() = storeRef ?: error("OfflineDownloads.init() not called")

    private val _wifiOnly = MutableStateFlow(true)
    val wifiOnly: StateFlow<Boolean> = _wifiOnly

    fun setWifiOnly(value: Boolean) {
        prefs.edit().putBoolean("wifi_only", value).apply()
        _wifiOnly.value = value
        kick()
    }

    private val _streaming = MutableStateFlow(false)
    /** True while an online stream plays: downloads step aside so playback gets the bandwidth. */
    val streaming: StateFlow<Boolean> = _streaming

    private val streamers = HashSet<Any>()

    /** [player] streams something now, or no longer. (The next episode's player opens before the last one's is gone.) */
    fun setStreaming(player: Any, value: Boolean) {
        val any = synchronized(streamers) { if (value) streamers += player else streamers -= player; streamers.isNotEmpty() }
        if (_streaming.value == any) return
        _streaming.value = any
        if (!any) kick()
    }

    /** How many download at once by default; slow ones can still borrow a little extra (see Slots). */
    const val DEFAULT_ACTIVE = 2
    val CONCURRENT_CHOICES = listOf(1, 2, 3, 4, 5)

    private val _maxActive = MutableStateFlow(DEFAULT_ACTIVE)
    /** How many downloads run at the same time (Settings → Downloads, or the Downloads menu). */
    val maxActive: StateFlow<Int> = _maxActive

    fun setMaxActive(n: Int) {
        val v = n.coerceIn(1, CONCURRENT_CHOICES.last())
        prefs.edit().putInt("max_active", v).apply()
        _maxActive.value = v
        kick()
    }

    // --- Where they are ----------------------------------------------------------------------

    /** What's left of downloads that aren't in the list any more: their folders. */
    fun strays(): List<File> = Leftovers.strays()
    fun deleteStrays(list: List<File>) { thread(name = "delete-strays") { list.forEach { if (store.get(it.name) == null) Leftovers.remove(it) } } }

    /** Where new ones go. */
    fun rootDir(): File = Core.platform.downloadsDir

    /** A download's own folder. It stays where it was begun, also when new ones go somewhere else by now. */
    fun itemDir(id: String): File = File(storeRef?.get(id)?.folder?.let(::File) ?: rootDir(), id)

    /** Ones from before 1.22.0 don't say where they are: it's where their file is, or whichever folder has something of them. */
    private fun locate() {
        val lost = store.items.value.filter { it.folder == null }.ifEmpty { return }
        fun own(d: DownloadItem) = d.filePath?.let { File(it).parentFile }?.takeIf { it.name == d.id }?.parentFile
        val known = (Core.platform.downloadPlaces().map { it.dir } + store.items.value.mapNotNull(::own)).distinct()
        lost.forEach { d -> (own(d) ?: known.firstOrNull { File(it, d.id).isDirectory })?.let { at -> store.update(d.id, persist = false) { it.copy(folder = at.path) } } }
        store.flush()
    }

    /** Folders with downloads whose card or drive isn't there right now. */
    var away: Set<String> by app.kinostash.android.ui.appState { mutableStateOf(emptySet()) }
        private set
    fun isAway(d: DownloadItem) = d.folder != null && d.folder in away

    /** A card or a drive may have come or gone. (Looks at the disks: not from the main thread.) */
    @Synchronized fun lookForPlaces() {
        val now = store.items.value.mapNotNullTo(HashSet()) { it.folder }.apply { retainAll { !Core.platform.isThere(File(it)) } }
        val changed = now != away
        if (changed) away = now
        Leftovers.tidy()
        if (changed) kick()
    }

    /** New ones go to [dir] from now on. False: nothing can be saved there. */
    fun keepIn(dir: File): Boolean {
        val ok = runCatching { dir.mkdirs(); File.createTempFile("kinostash", null, dir).delete() }.getOrDefault(false)
        if (ok) Core.platform.keepDownloadsIn(dir) else Core.platform.toast("Kinostash can't save anything there. Pick another place.", long = true)
        return ok
    }

    /** Those that are kept somewhere else than in [place] (and could be moved there). */
    fun elsewhere(place: File, all: List<DownloadItem> = store.items.value) = all.filter { it.folder != null && it.folder != place.path && !isAway(it) }

    /** Moves [list] to [place], one after the other in the background (see [DownloadMover]). Whatever else was on its way somewhere stays. */
    fun move(list: List<DownloadItem>, place: File) {
        val ids = list.mapTo(HashSet()) { it.id }
        store.items.value.forEach { d -> store.update(d.id, persist = false) { it.copy(moveTo = place.path.takeIf { _ -> it.id in ids && it.folder != null && it.folder != place.path }) } }
        store.flush(force = true); kick()
    }

    /** What isn't moved yet stays where it is, the one that's under way included. */
    fun stopMoving() {
        store.items.value.filter { it.moveTo != null }.forEach { d -> store.update(d.id, persist = false) { it.copy(moveTo = null) } }
        store.flush(force = true)
    }

    private val _moving = MutableStateFlow<DownloadMover.Now?>(null)
    val moving: StateFlow<DownloadMover.Now?> = _moving
    internal fun movingNow(now: DownloadMover.Now?) { _moving.value = now }

    private val watched = HashMap<Any, String>()
    /** [player] shows the file of the download [id], or (null) no longer: until then it's left where it is. */
    fun setWatching(player: Any, id: String?) {
        val before = synchronized(watched) { if (id != null) watched.put(player, id) else watched.remove(player) }
        if (id == null && before != null) thread(name = "downloads-tidy") { runCatching { Leftovers.tidy() } }
    }
    fun isWatched(id: String) = synchronized(watched) { id in watched.values }

    /** Why [d], which is finished, can't be played from its file: null when it can. */
    fun missing(d: DownloadItem): String? {
        val f = d.filePath?.let(::File) ?: return "Its file is gone."
        return when { f.exists() -> null; !Core.platform.isThere(f) -> "It's ${awayWords(d)}."; else -> "Its file isn't there any more." }
    }

    /** "on the memory card, which isn't in the phone" */
    fun awayWords(d: DownloadItem): String = Core.platform.awayWords(File(d.folder ?: rootDir().path))

    internal fun sourceUrlOf(s: StreamItem): String? = when {
        s.infoHash != null -> "${ServerUrls.BASE_URL}/${s.infoHash}/${s.fileIdx ?: -1}"
        s.url?.startsWith("http") == true -> s.url
        else -> null
    }

    /** The most useful one first: here, on its way (or waiting), paused, failed; at last one whose file is gone. */
    private fun rank(d: DownloadItem) = when {
        d.status == DownloadStatus.COMPLETED -> if (isGone(d)) 4 else 0
        d.status.isActive -> 1
        d.status == DownloadStatus.PAUSED -> 2
        else -> 3
    }

    /** What there is of a video (whichever copy of it), if anything. */
    fun of(videoId: String, items: List<DownloadItem> = store.items.value): DownloadItem? =
        items.filter { it.videoId == videoId }.minByOrNull(::rank)

    /** What there is of exactly this [copy], if anything. ([videoId]: some addons don't say which file of a pack it is, so the same link may be other episodes, too.) */
    fun of(copy: StreamItem, videoId: String?, items: List<DownloadItem> = store.items.value): DownloadItem? {
        val url = sourceUrlOf(copy) ?: return null
        val open = copy.infoHash != null && copy.fileIdx == null && videoId != null
        return items.filter { it.sourceUrl == url && (!open || it.videoId == videoId) }.minByOrNull(::rank)
    }

    /** It was finished, and its file has been deleted since (not: it's on a card or a drive that isn't there right now). */
    fun isGone(d: DownloadItem): Boolean = d.status == DownloadStatus.COMPLETED && d.filePath?.let(::File).let { f -> f == null || !f.exists() && !isAway(d) && Core.platform.isThere(f) }

    /**
     * Downloads exactly this copy. When there's some of it already, that carries on instead (also when it was paused or had failed:
     * it's being asked for again). What failed, or is gone, of other copies of the same video isn't needed any more then.
     */
    fun enqueue(stream: StreamItem, meta: DownloadMeta): DownloadItem? {
        val url = sourceUrlOf(stream) ?: return null
        of(stream, meta.videoId)?.let { had ->
            val gone = isGone(had)
            if (gone) store.update(had.id) { it.copy(bytesDone = 0, filePath = null, folder = null, damaged = 0, repair = false) }
            if (gone || had.status == DownloadStatus.PAUSED || had.status == DownloadStatus.FAILED) resume(had.id)
            return store.get(had.id)
        }
        store.items.value.filter { it.videoId == meta.videoId && (it.status == DownloadStatus.FAILED || isGone(it)) }.forEach { delete(it.id) }
        // Intro/credits times, so the downloaded episode can skip them offline.
        runCatching { app.kinostash.android.player.SkipTimes.prefetch(meta.videoId) }
        val item = DownloadItem(
            id = UUID.randomUUID().toString().take(12),
            title = meta.title,
            subtitle = listOfNotNull(stream.quality?.uppercase(), stream.sizeLabel, stream.addonName).joinToString(" · "),
            poster = meta.poster,
            metaType = meta.metaType,
            metaId = meta.metaId,
            videoId = meta.videoId,
            sourceUrl = url,
            infoHash = stream.infoHash,
            fileIdx = stream.fileIdx,
            filename = stream.filename,
            trackers = stream.trackers,
            groups = stream.groups,
            headers = stream.headers,
            about = stream.description.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            subs = stream.subtitles,
            showName = meta.showName,
            season = meta.season,
            episode = meta.episode,
            episodeTitle = meta.episodeTitle,
        )
        store.add(item)
        kick()
        Core.platform.askToNotify("downloads") // (how it's going, and that it's ready)
        return item
    }

    /** A finished download of exactly this stream, if any. */
    fun completedFileFor(stream: StreamItem): File? {
        val url = sourceUrlOf(stream) ?: return null
        val item = storeRef?.items?.value?.firstOrNull { it.sourceUrl == url && it.status == DownloadStatus.COMPLETED } ?: return null
        return item.filePath?.let(::File)?.takeIf { it.exists() }
    }

    fun pause(id: String) {
        store.update(id) { it.copy(status = DownloadStatus.PAUSED, speed = 0) }
        kick()
    }

    fun resume(id: String) {
        DownloadEngine.current?.tryNow(id)
        store.get(id)?.videoId?.let(FasterCopy::askedAgain)
        store.update(id) { it.copy(status = DownloadStatus.QUEUED, error = null) }
        kick()
    }

    /** Downloads let off "only during set hours" / "only while charging" by Start now (this session). */
    val startNowIds = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())

    /** Start this one now despite download hours or charging, ahead of the queue. */
    fun startNow(id: String) {
        startNowIds.value = startNowIds.value + id
        DownloadEngine.current?.tryNow(id)
        // (Clear the waiting note first: with it, it wouldn't count as movable to the front.)
        store.update(id) { it.copy(error = null) }
        if (canMoveToFront(store.get(id) ?: return, store.items.value)) moveToFront(id)
        kick()
    }

    /** Puts every failed download back in the queue; returns how many. */
    fun retryFailed(): Int {
        val failed = store.items.value.filter { it.status == DownloadStatus.FAILED }
        failed.forEach { f -> DownloadEngine.current?.tryNow(f.id); store.update(f.id) { it.copy(status = DownloadStatus.QUEUED, error = null) } }
        if (failed.isNotEmpty()) kick()
        return failed.size
    }

    /** Waiting behind other downloads (so "Download first" would change something). */
    fun canMoveToFront(item: DownloadItem, all: List<DownloadItem>): Boolean =
        item.status == DownloadStatus.QUEUED && item.error == null &&
            all.any { it.id != item.id && it.status.isActive && it.addedAt <= item.addedAt }

    /** Put [id] at the front of the queue: it starts right away (others already running carry on). */
    fun moveToFront(id: String) {
        val first = store.items.value.filter { it.status.isActive }.minOfOrNull { it.addedAt } ?: return
        store.update(id) { it.copy(addedAt = first - 1) }
        kick()
    }

    /**
     * A player came across a damaged place in the file of [id]. A torrent's can be compared with the checksums that came with it, and put
     * right. (Unless that has been done: then it's how the release is.)
     */
    fun foundDamage(id: String) {
        val d = store.get(id)?.takeIf { it.status == DownloadStatus.COMPLETED && !it.repair && it.damaged != DownloadRepairs.AS_SHARED } ?: return
        if (d.damaged == 0) store.update(id) { it.copy(damaged = 1) }
        if (d.isTorrent) repair(id)
    }

    /**
     * The file of [id] is on. One from before downloads were compared with their checksums is compared now, in the background and once: what's
     * wrong inside a picture only looks broken, and no player says so.
     */
    fun compareOnce(id: String) {
        val d = store.get(id)?.takeIf { it.status == DownloadStatus.COMPLETED && it.isTorrent && it.damaged == 0 && !it.repair } ?: return
        if (DownloadEngine.hasChecksums(d.id)) return
        DownloadRepairs.quietly += id
        runCatching { Core.platform.startDownloads() }
    }

    /**
     * What's wrong in the file of [id] can be put right (or has been meanwhile): it's a torrent's, and it wasn't known to be as good as it gets
     * when it was opened. [then]: its [DownloadItem.damaged] at that moment.
     */
    fun canBeRepaired(id: String?, then: Int): Boolean =
        then != DownloadRepairs.AS_SHARED && id?.let(store::get)?.let { it.status == DownloadStatus.COMPLETED && it.isTorrent } == true

    /** The file of [id] can't be played on as it is: it's repaired first, and this is what the player says meanwhile. Null: there's nothing to be done about it. */
    fun repairFirst(id: String?, then: Int, code: String): PlaybackProblem? {
        if (id == null || !canBeRepaired(id, then)) return null
        foundDamage(id)
        return PlaybackProblem("This download is damaged", "Only the damaged parts are fetched again" + (if (Core.platform.isOnline()) "" else ", as soon as you're online") + ". It goes on by itself when that's done.",
            listOf(PlaybackProblem.Fix.OTHER_SOURCE), code, repairs = id)
    }

    /** Until that's done, or there's no more to be done. */
    suspend fun untilRepaired(id: String) { awaited += id; try { while (store.get(id)?.repair == true) delay(500) } finally { awaited -= id } }
    /** The ones a player waits for: it shows how that's going by itself. */
    internal val awaited: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** What a player says when it leaves out a damaged place in [d] (null: in something that's streamed). */
    fun damageNote(d: DownloadItem?): String = when {
        d == null -> "A damaged part of this copy was left out."
        d.damaged == DownloadRepairs.AS_SHARED -> "Part of this release is damaged, and left out. Another copy may be better."
        d.isTorrent -> "Part of this download is damaged. It's left out for now, and fetched again in the background."
        else -> "Part of this download is damaged, and left out. Downloading it again may help."
    }

    /** Compares all of a finished download, and fetches again what's damaged. */
    fun repair(id: String) {
        DownloadEngine.current?.repairNow(id)
        store.update(id) { it.copy(repair = it.status == DownloadStatus.COMPLETED && it.isTorrent, error = null, checkedAt = 0, mended = 0) }
        kick()
    }

    /** You've changed your mind: [id] stays as it is. (What was found out until then isn't forgotten.) */
    fun stopRepair(id: String) {
        store.update(id) { d ->
            val found = d.mending?.let { m -> if (m.comparing) maxOf(m.parts, d.damaged).takeIf { it > 0 } else m.parts }
            d.copy(repair = false, error = null, mending = null, damaged = found ?: d.damaged)
        }
        DownloadEngine.current?.stopRepair(id)
    }

    /** Something that can be done about a finished download. [not]: why it can't, with this one. */
    class Choice(val label: String, val not: String? = null, val choose: () -> Unit = {})

    /** What there is to choose from for [d], besides playing it and deleting it: checking it, or all there are of its title among [all]. */
    fun choices(d: DownloadItem, all: List<DownloadItem> = store.items.value): List<Choice> {
        if (d.status != DownloadStatus.COMPLETED || isAway(d)) return emptyList()
        val these = all.filter { it.groupKey == d.groupKey && it.status == DownloadStatus.COMPLETED && it.isTorrent && !isAway(it) }
        val (at, rest) = these.partition { it.repair }
        val what = if (d.episode != null || d.metaType == "series") "episodes" else "downloads"
        return listOfNotNull(
            if (d.repair) Choice(if (d.damaged > 0 || d.mending?.comparing == false) "Stop repairing" else "Stop checking") { stopRepair(d.id) }
            else Choice("Check for damage", "It came from a link, so there's nothing to compare it with.".takeIf { !d.isTorrent }) { repair(d.id) },
            if (rest.isNotEmpty() && these.size > 1) Choice("Check all ${these.size} $what") { rest.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }, { it.addedAt })).forEach { repair(it.id) } } else null,
            if (at.size > 1) Choice("Stop all ${at.size} checks") { at.forEach { stopRepair(it.id) } } else null,
        )
    }

    fun savePosition(id: String, positionMs: Long) = store.update(id, persist = false) { it.copy(positionMs = positionMs) }

    fun delete(id: String) {
        val dir = itemDir(id)
        Leftovers.expect(dir) // (the app may be closed before its files are gone)
        store.remove(id)
        // Stop its transfer first: an open file can't be deleted on Windows, and a transfer winding
        // down could write its files back into the folder after it's gone.
        thread(name = "delete-download") {
            runCatching { kotlinx.coroutines.runBlocking { DownloadEngine.current?.stopAndWait(id) } }
            Leftovers.remove(dir)
        }
    }

    fun kick() {
        if (store.items.value.any { it.hasWork }) runCatching { Core.platform.startDownloads() }
    }
}

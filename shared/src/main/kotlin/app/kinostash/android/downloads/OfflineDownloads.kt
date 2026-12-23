package app.kinostash.android.downloads

import app.kinostash.android.data.StreamItem
import app.kinostash.android.Core
import app.kinostash.android.platform.Prefs
import app.kinostash.android.server.ServerUrls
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

    fun rootDir(): File = Core.platform.downloadsDir
    fun itemDir(id: String) = File(rootDir(), id)

    internal fun sourceUrlOf(s: StreamItem): String? = when {
        s.infoHash != null -> "${ServerUrls.BASE_URL}/${s.infoHash}/${s.fileIdx ?: -1}"
        s.url?.startsWith("http") == true -> s.url
        else -> null
    }

    fun enqueue(stream: StreamItem, meta: DownloadMeta): DownloadItem? {
        val url = sourceUrlOf(stream) ?: return null
        store.items.value.firstOrNull { it.sourceUrl == url && it.status != DownloadStatus.FAILED }?.let { return it }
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

    fun savePosition(id: String, positionMs: Long) = store.update(id, persist = false) { it.copy(positionMs = positionMs) }

    fun delete(id: String) {
        store.remove(id)
        // Stop its transfer first: an open file can't be deleted on Windows, and a transfer winding
        // down could write its files back into the folder after it's gone.
        thread(name = "delete-download") {
            runCatching { kotlinx.coroutines.runBlocking { DownloadEngine.current?.stopAndWait(id) } }
            itemDir(id).deleteRecursively()
        }
    }

    fun kick() {
        if (store.items.value.any { it.status.isActive }) runCatching { Core.platform.startDownloads() }
    }
}

package app.kinostash.android.downloads

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class DownloadStatus {
    QUEUED, DOWNLOADING, WAITING_FOR_WIFI, PAUSED, COMPLETED, FAILED;

    /** Statuses the downloader keeps working on. */
    val isActive get() = this == QUEUED || this == DOWNLOADING || this == WAITING_FOR_WIFI
}

/**
 * One offline download. [sourceUrl] is either a local streaming-server URL
 * (`http://127.0.0.1:11470/<infoHash>/<fileIdx>`, for torrents) or a direct HTTP(S) link.
 */
data class DownloadItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val poster: String?,
    val metaType: String?,
    val metaId: String?,
    val videoId: String?,
    val sourceUrl: String,
    val infoHash: String?,
    val fileIdx: Int?,
    val filename: String?,
    val trackers: List<String> = emptyList(),
    /** What the addon calls the release it's from (see [app.kinostash.android.data.Release]). */
    val groups: List<String> = emptyList(),
    /** What the link's server wants to be told ("Referer: …"). */
    val headers: Map<String, String> = emptyMap(),
    /** What its addon called it: the release's name, often with more in it than the file's. */
    val about: String? = null,
    /** Subtitles that came with it. */
    val subs: List<app.kinostash.android.data.SubtitleItem> = emptyList(),
    /** Series/movie name and episode info, for grouping in the Downloads tab. */
    val showName: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val speed: Long = 0,
    /** Live torrent info from the streaming server (not persisted). */
    val peers: Int = -1,
    val torrentSpeed: Long = 0,
    val filePath: String? = null,
    val error: String? = null,
    val positionMs: Long = 0,
    val addedAt: Long = System.currentTimeMillis(),
    /** The [Place] it's kept in, from when it begins (null before that): it stays there, wherever new ones go by now. */
    val folder: String? = null,
    /** It's to be moved there (see [DownloadMover]). */
    val moveTo: String? = null,
    /** So many parts of it are known to be damaged; 0: none that anybody knows of. (See also [DownloadRepairs.AS_SHARED].) */
    val damaged: Int = 0,
    /** Finished, and to be compared and put right (see [DownloadRepairs]). */
    val repair: Boolean = false,
    /** How that's going, while it is; at the end of a torrent's download, too (not persisted). */
    val mending: Mend? = null,
    /** When it was last compared because somebody asked for it, and how many damaged parts were put right then ([DownloadRepairs.NOBODY]: nobody could say what's right). */
    val checkedAt: Long = 0,
    val mended: Int = 0,
) {
    /** There's something to be done about it. */
    val hasWork: Boolean get() = status.isActive || moveTo != null || repair

    val progress: Float get() = if (bytesTotal > 0) (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) else 0f

    /** Where it's from, as a copy to stream: while it isn't here (yet), and for friends who don't have it. */
    val source: app.kinostash.android.data.StreamItem? get() = if (infoHash == null && !sourceUrl.startsWith("http")) null else app.kinostash.android.data.StreamItem(
        "Download", subtitle, about.orEmpty(), infoHash, fileIdx, sourceUrl.takeIf { infoHash == null }, trackers, filename,
        groups = groups, videoSize = bytesTotal.takeIf { it > 0 }, headers = headers, subtitles = subs,
    )
    val isTorrent: Boolean get() = infoHash != null

    /** Key used to group downloads of the same series/movie in the Downloads tab. */
    val groupKey: String get() = metaId ?: showName ?: title
    val groupName: String get() = showName ?: title.substringBefore(" · ")

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("subtitle", subtitle); put("poster", poster)
        put("metaType", metaType); put("metaId", metaId); put("videoId", videoId)
        put("sourceUrl", sourceUrl); put("infoHash", infoHash); put("fileIdx", fileIdx); put("filename", filename)
        put("trackers", JSONArray(trackers)); put("showName", showName); put("season", season)
        put("episode", episode); put("episodeTitle", episodeTitle)
        if (groups.isNotEmpty()) put("groups", JSONArray(groups))
        if (headers.isNotEmpty()) put("headers", JSONObject(headers))
        if (about != null) put("about", about)
        if (subs.isNotEmpty()) put("subs", app.kinostash.android.groups.subsJson(subs))
        put("status", status.name); put("bytesDone", bytesDone); put("bytesTotal", bytesTotal)
        put("filePath", filePath); put("error", error); put("positionMs", positionMs); put("addedAt", addedAt)
        put("folder", folder); put("moveTo", moveTo)
        if (damaged != 0) put("damaged", damaged)
        if (repair) put("repair", true)
        if (checkedAt > 0) { put("checkedAt", checkedAt); put("mended", mended) }
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadItem {
            fun str(k: String) = if (o.has(k) && !o.isNull(k)) o.getString(k) else null
            var status = runCatching { DownloadStatus.valueOf(o.getString("status")) }.getOrDefault(DownloadStatus.QUEUED)
            // Nothing is mid-transfer after a restart; re-queue so the downloader picks it up again.
            if (status == DownloadStatus.DOWNLOADING) status = DownloadStatus.QUEUED
            // Older entries have no season/episode fields: recover them from the video id ("tt123:1:2").
            val ep = str("videoId")?.let { Regex(""":(\d+):(\d+)$""").find(it) }
            return DownloadItem(
                id = o.getString("id"),
                title = o.optString("title"),
                subtitle = o.optString("subtitle"),
                poster = str("poster"),
                metaType = str("metaType"),
                metaId = str("metaId"),
                videoId = str("videoId"),
                sourceUrl = o.getString("sourceUrl"),
                infoHash = str("infoHash"),
                fileIdx = if (o.has("fileIdx") && !o.isNull("fileIdx")) o.getInt("fileIdx") else null,
                filename = str("filename"),
                trackers = o.optJSONArray("trackers")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                groups = o.optJSONArray("groups")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                headers = app.kinostash.android.groups.headersFrom(o.optJSONObject("headers")),
                about = str("about"),
                subs = app.kinostash.android.groups.subsFrom(o.optJSONArray("subs")),
                showName = str("showName"),
                season = if (o.has("season") && !o.isNull("season")) o.getInt("season") else ep?.groupValues?.get(1)?.toIntOrNull(),
                episode = if (o.has("episode") && !o.isNull("episode")) o.getInt("episode") else ep?.groupValues?.get(2)?.toIntOrNull(),
                episodeTitle = str("episodeTitle"),
                status = status,
                bytesDone = o.optLong("bytesDone"),
                bytesTotal = o.optLong("bytesTotal"),
                filePath = str("filePath"),
                error = str("error"),
                positionMs = o.optLong("positionMs"),
                addedAt = o.optLong("addedAt", System.currentTimeMillis()),
                folder = str("folder"),
                moveTo = str("moveTo"),
                damaged = o.optInt("damaged"),
                repair = o.optBoolean("repair"),
                checkedAt = o.optLong("checkedAt"),
                mended = o.optInt("mended"),
            )
        }
    }
}

/** Thread-safe list of downloads, persisted as JSON in the app's private storage. */
class DownloadStore(platform: Platform) {
    private val file = app.kinostash.android.data.SavedFile(File(platform.filesDir, "offline_downloads.json"))
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<DownloadItem>> = _items
    private var dirty = false

    private fun load(): List<DownloadItem> =
        file.load { text -> app.kinostash.android.data.SavedFile.list(text) { a, i -> DownloadItem.fromJson(a.getJSONObject(i)) } }.orEmpty()

    fun get(id: String): DownloadItem? = _items.value.find { it.id == id }

    @Synchronized
    fun add(item: DownloadItem) {
        _items.value = _items.value + item
        flush(force = true)
    }

    /** Update an item. Pass persist=false for frequent progress updates and call [flush] later. */
    @Synchronized
    fun update(id: String, persist: Boolean = true, block: (DownloadItem) -> DownloadItem) {
        _items.value = _items.value.map { if (it.id == id) block(it) else it }
        dirty = true
        if (persist) flush(force = true)
    }

    @Synchronized
    fun remove(id: String) {
        _items.value = _items.value.filterNot { it.id == id }
        flush(force = true)
    }

    @Synchronized
    fun flush(force: Boolean = false) {
        if (!force && !dirty) return
        dirty = false
        val arr = JSONArray()
        _items.value.forEach { arr.put(it.toJson()) }
        file.save(arr.toString())
    }
}

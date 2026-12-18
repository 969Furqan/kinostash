package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One entry per video watched: powers resume and the "Continue watching" row. Stored locally only. */
data class WatchEntry(
    val videoId: String,
    val metaId: String,
    val type: String,
    val name: String,
    val poster: String?,
    val label: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
) {
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    // The last 3 minutes (credits) count as done; for a short video (an extra, a short film), its last quarter.
    val finished: Boolean get() = durationMs > 0 && (durationMs - positionMs < minOf(3 * 60_000L, durationMs / 4) || positionMs >= durationMs)
}

class WatchHistory(platform: Platform) {
    /** Called with a title's id when its watched state or resume point changes here (for Stremio sync). */
    var onChange: ((metaId: String) -> Unit)? = null
    /** Called once when a video is watched to the end in the player (not when marked by hand). */
    var onFinished: ((WatchEntry) -> Unit)? = null
    private val file = File(platform.profileDir, "watch_history.json")
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<WatchEntry>> = _entries

    /** Video ids marked watched: [isWatched] is a lookup instead of a scan (it runs once per poster). */
    @Volatile private var watched: Set<String> = finishedIds(_entries.value)
    private val _watchedIds = MutableStateFlow(watched)
    /** Changes only when something becomes watched or unwatched, not on every resume-point save. */
    val watchedIds: StateFlow<Set<String>> = _watchedIds

    private fun finishedIds(list: List<WatchEntry>) = list.asSequence().filter { it.finished }.map { it.videoId }.toHashSet()

    private fun publish(list: List<WatchEntry>) {
        _entries.value = list
        watched = finishedIds(list)
        _watchedIds.value = watched // StateFlow skips equal sets
    }
    private var lastSave = 0L

    private fun load(): List<WatchEntry> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            WatchEntry(
                o.getString("videoId"), o.getString("metaId"), o.getString("type"), o.getString("name"),
                o.optStr("poster"), o.optStr("label"), o.optLong("positionMs"), o.optLong("durationMs"), o.optLong("updatedAt"),
            )
        }
    }.getOrDefault(emptyList())

    fun positionFor(videoId: String): Long = _entries.value.find { it.videoId == videoId }?.takeIf { !it.finished }?.positionMs ?: 0L

    /** Most recent unfinished item per title. */
    fun continueWatching(): List<WatchEntry> =
        _entries.value.sortedByDescending { it.updatedAt }.distinctBy { it.metaId }.filter { !it.finished && it.positionMs > 30_000 }

    @Synchronized
    fun update(entry: WatchEntry, force: Boolean = false, notify: Boolean = true) {
        val before = _entries.value.firstOrNull { it.videoId == entry.videoId }
        publish(trim(_entries.value.filterNot { it.videoId == entry.videoId } + entry))
        val now = System.currentTimeMillis()
        if (force || now - lastSave > 10_000) { lastSave = now; save() }
        // Sync on player exit (force) and when an episode becomes watched, not on every progress tick.
        if (notify && (force || before?.finished != entry.finished)) onChange?.invoke(entry.metaId)
        // notify = false: synced from elsewhere (e.g. Stremio), not watched here.
        if (notify && entry.finished && before?.finished != true) runCatching { onFinished?.invoke(entry) }
    }

    /**
     * Keep every watched mark (long series can have 1000+ episodes), and only cap the in-progress
     * entries used for resume positions.
     */
    private fun trim(list: List<WatchEntry>): List<WatchEntry> {
        val sorted = list.sortedByDescending { it.updatedAt }
        val unfinished = sorted.filterNot { it.finished }.take(500).toSet()
        return sorted.filter { it.finished || it in unfinished }
    }

    fun isWatched(videoId: String) = videoId in watched

    /** Mark videos as watched (a finished history entry) or not watched (entry removed). */
    @Synchronized
    fun setWatched(items: List<WatchEntry>, watched: Boolean, notify: Boolean = true) {
        val ids = items.map { it.videoId }.toSet()
        val now = System.currentTimeMillis()
        val rest = _entries.value.filterNot { it.videoId in ids }
        publish(if (watched) {
            (rest + items.mapIndexed { i, e -> e.copy(positionMs = 1, durationMs = 1, updatedAt = now - i) }).sortedByDescending { it.updatedAt }
        } else rest)
        save()
        if (notify) items.map { it.metaId }.distinct().forEach { onChange?.invoke(it) }
    }

    /** Take a title off "Continue watching": drops its resume points, keeps what's marked watched. */
    @Synchronized
    fun dismissContinue(metaId: String): List<WatchEntry> {
        val (gone, kept) = _entries.value.partition { it.metaId == metaId && !it.finished }
        publish(kept)
        save()
        return gone
    }

    /** Put back entries [dismissContinue] took off (undo); newer entries for the same videos win. */
    @Synchronized
    fun restore(entries: List<WatchEntry>) {
        if (entries.isEmpty()) return
        val have = _entries.value.map { it.videoId }.toSet()
        publish(trim(_entries.value + entries.filterNot { it.videoId in have }))
        save()
    }

    @Synchronized
    fun remove(metaId: String) {
        publish(_entries.value.filterNot { it.metaId == metaId })
        save()
    }

    private fun save() = runCatching {
        val arr = JSONArray()
        _entries.value.forEach { e ->
            arr.put(JSONObject().put("videoId", e.videoId).put("metaId", e.metaId).put("type", e.type).put("name", e.name)
                .put("poster", e.poster).put("label", e.label).put("positionMs", e.positionMs)
                .put("durationMs", e.durationMs).put("updatedAt", e.updatedAt))
        }
        file.writeAtomic(arr.toString())
    }
}

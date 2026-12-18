package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchEntry
import kotlinx.coroutines.launch

/**
 * Smart downloads: finish a downloaded episode and the next ones download by themselves, so there's
 * always something ready offline. Off by default; set in Settings → Downloads.
 */
object SmartDownloads {
    private val prefs by lazy { Core.platform.prefs("downloads") }

    /** How many upcoming episodes to keep downloaded (0 = off). */
    var ahead: Int
        get() = prefs.getInt("smart_ahead", 0).coerceIn(0, 3)
        set(v) { prefs.edit().putInt("smart_ahead", v.coerceIn(0, 3)).apply() }

    /** The [count] aired episodes after [videoId], in order (specials left out). */
    fun nextEpisodes(meta: MetaDetail, videoId: String, count: Int, now: Long = System.currentTimeMillis()): List<Video> {
        if (count <= 0) return emptyList()
        val ordered = meta.videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        val i = ordered.indexOfFirst { it.id == videoId }
        if (i < 0) return emptyList()
        // Only episodes known to be out: one with no date yet is announced, not aired.
        return ordered.drop(i + 1).filter { v -> v.releasedAt?.let { it <= now } == true }.take(count)
    }

    /** Called when an episode is watched to the end. */
    fun onFinished(e: WatchEntry) {
        val n = runCatching { ahead }.getOrDefault(0)
        if (n == 0 || e.type != "series") return
        // Only for episodes watched from a download: people who download are the ones who want more.
        val items = OfflineDownloads.store.items.value
        if (items.none { it.videoId == e.videoId && it.status == DownloadStatus.COMPLETED }) return
        Core.appScope.launch {
            val meta = runCatching { Core.addons.meta("series", e.metaId) }.getOrNull() ?: return@launch
            val have = OfflineDownloads.store.items.value.mapNotNull { it.videoId }.toSet()
            var started = 0
            for (v in nextEpisodes(meta, e.videoId, n)) {
                if (v.id in have || Core.history.isWatched(v.id)) continue
                val result = runCatching { app.kinostash.android.ui.TitleActions.autoDownload(meta, v) }.getOrNull()
                if (result?.startsWith("Downloading") == true) started++
            }
            if (started > 0) Core.platform.toast(
                if (started == 1) "Smart downloads: downloading the next episode of ${meta.name}"
                else "Smart downloads: downloading the next $started episodes of ${meta.name}",
            )
        }
    }
}

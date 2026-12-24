package app.kinostash.android.downloads

import app.kinostash.android.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Garbage collection" for downloads: removes downloads you've finished watching, following the
 * options in Settings → Downloads → Auto-delete. Runs when the app starts and when you close the player.
 */
object AutoClean {
    private fun watchedAt(videoId: String?): Long? {
        videoId ?: return null
        return Core.history.entries.value.firstOrNull { it.videoId == videoId && it.over }?.updatedAt
    }

    /** Completed downloads that have been watched (newest watch last). */
    fun watchedDownloads(): List<DownloadItem> =
        OfflineDownloads.store.items.value.filter { it.status == DownloadStatus.COMPLETED && watchedAt(it.videoId) != null }

    /** Free where [d] is, or where new ones go. */
    fun freeBytes(d: DownloadItem? = null): Long =
        runCatching { usable(d?.folder?.let(::File) ?: OfflineDownloads.rootDir().apply { mkdirs() }) }.getOrDefault(Long.MAX_VALUE)

    /** (Replaced in tests.) */
    internal var usable: (File) -> Long = File::getUsableSpace

    fun sizeOf(d: DownloadItem) = d.filePath?.let { File(it).length() } ?: d.bytesTotal

    /** Downloads the current settings say should go now. [excludeVideoId] protects what's playing. */
    fun due(excludeVideoId: String? = null): List<DownloadItem> {
        val s = Core.settings
        val delay = s.autoDeleteDelay
        if (delay == AutoDeleteDelay.OFF) return emptyList()
        val now = System.currentTimeMillis()
        // Someone else on this device is partway through it: keep it for them.
        val othersWatching = runCatching { Core.profiles.inProgressElsewhere() }.getOrDefault(emptySet())
        return watchedDownloads().filter { d ->
            !OfflineDownloads.isAway(d) && (!s.autoDeleteOnlyWhenLow || freeBytes(d) < LOW_STORAGE_BYTES) &&
            d.videoId != excludeVideoId && d.videoId !in othersWatching &&
                (s.autoDeleteMovies || d.metaType != "movie") &&
                // (Watched before it was downloaded: then it's there to be watched once more.)
                watchedAt(d.videoId)?.let { it >= d.addedAt && now - it >= delay.ms } == true
        }
    }

    /** Delete what's due; shows a short message when anything was removed. */
    private val running = kotlinx.coroutines.sync.Mutex()

    fun run(excludeVideoId: String? = null) {
        Core.appScope.launch {
            // One at a time (app start and closing the player can ask together), so nothing's deleted twice.
            running.withLock { runOnce(excludeVideoId) }
        }
    }

    private fun runOnce(excludeVideoId: String?) {
        val list = due(excludeVideoId).filter { OfflineDownloads.store.get(it.id) != null }
        if (list.isEmpty()) return
        val freed = delete(list)
        Core.platform.toast("Auto-deleted ${list.size} watched download${if (list.size == 1) "" else "s"} (${formatBytes(freed)} freed)", long = true)
    }

    /** Delete [list] now; returns bytes freed. */
    fun delete(list: List<DownloadItem>): Long {
        var freed = 0L
        list.forEach { d -> freed += sizeOf(d); OfflineDownloads.delete(d.id) }
        return freed
    }
}

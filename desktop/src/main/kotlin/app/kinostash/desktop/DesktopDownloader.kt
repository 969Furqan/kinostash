package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.flow.MutableStateFlow

/** The shared download engine, running inside the desktop app (no service needed). */
object DesktopDownloader : DownloadEngine() {
    /** "2 downloading · 45%" for the window title, or null when idle. */
    val summary = MutableStateFlow<String?>(null)

    override fun networkAllowed() = Core.platform.isOnline() && (!OfflineDownloads.wifiOnly.value || Core.platform.isUnmetered())

    override fun onIdle(): Boolean { summary.value = null; KeepAwake.setDownloading(false); return true }

    override fun onActive(active: List<DownloadItem>) {
        val downloading = active.filter { it.status == app.kinostash.android.downloads.DownloadStatus.DOWNLOADING }
        val repair = app.kinostash.android.downloads.DownloadRepairs.now()
        KeepAwake.setDownloading(downloading.isNotEmpty() || OfflineDownloads.moving.value != null || repair != null) // no sleeping halfway through a download
        val pct = downloading.takeIf { it.isNotEmpty() }?.let { l -> (l.sumOf { it.progress.toDouble() } / l.size * 100).toInt() }
        val moving = OfflineDownloads.moving.value
        summary.value = when {
            downloading.isNotEmpty() -> "${downloading.size} downloading · $pct%"
            moving != null -> app.kinostash.android.downloads.DownloadStatusText.moving(moving)
            active.isNotEmpty() -> "${active.size} queued"
            else -> repair?.mending?.let { m -> listOfNotNull(app.kinostash.android.downloads.DownloadStatusText.verb(m) + " a download", m.percent?.let { "$it%" }).joinToString(" · ") }
        }
    }

    override fun onFinished(item: DownloadItem) = DesktopNotices.downloaded(item)
}

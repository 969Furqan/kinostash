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
        KeepAwake.setDownloading(downloading.isNotEmpty()) // no sleeping halfway through a download
        val pct = downloading.takeIf { it.isNotEmpty() }?.let { l -> (l.sumOf { it.progress.toDouble() } / l.size * 100).toInt() }
        summary.value = if (downloading.isEmpty()) "${active.size} queued" else "${downloading.size} downloading · $pct%"
    }

    override fun onFinished(title: String) = Core.platform.toast("Downloaded: $title")
}

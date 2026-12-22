package app.kinostash.android.downloads

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import app.kinostash.android.Core
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Keeps [PhoneDownloader] going while Kinostash is in use, and after it's left with downloads under
 * way, with a progress notification. Android only lets it start while the app is open; the rest of
 * the time [DownloadWorker] carries on.
 */
class DownloadService : Service(), PhoneDownloader.Host {
    @Volatile private var lastStartId = 0
    /** Since when nothing could download (no Wi-Fi, not plugged in, out of hours…); 0 while something can. */
    private var waitingSince = 0L
    @Volatile private var leaving = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PhoneDownloader.createChannel()
        if (!startInForeground(notification("Starting downloads…"))) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!startInForeground(notification("Downloading…"))) {
            // Its hours for today are used up: in the background, then, a bit at a time.
            PhoneDownloader.serviceRefused()
            DownloadWorker.schedule(this)
            stopSelf()
            return START_NOT_STICKY
        }
        lastStartId = startId
        Core.appScope.launch { PhoneDownloader.start(this@DownloadService) }
        // In case Android stops the app halfway through: picked up again in the background.
        DownloadWorker.schedule(this, DownloadWorker.CHECK_BACK_MS, replace = false)
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification = PhoneDownloader.progress(text).setOngoing(true).build()

    private fun startInForeground(n: Notification): Boolean = runCatching {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, PhoneDownloader.NOTIFICATION_ID, n, type)
    }.onFailure { Timber.e(it, "startForeground failed") }.isSuccess

    override fun onActive(active: List<DownloadItem>) {
        if (leaving) return
        // Nothing can go on for now: no use sitting there. [DownloadWorker] starts when it can.
        val now = SystemClock.elapsedRealtime()
        if (active.any { it.status == DownloadStatus.DOWNLOADING } || OfflineDownloads.streaming.value) waitingSince = 0L
        else if (waitingSince == 0L) waitingSince = now
        else if (now - waitingSince > LET_GO_MS) { handOver(); return }
        PhoneDownloader.show(PhoneDownloader.progress(active).setOngoing(true).build())
    }

    override fun onIdle(): Boolean {
        // Only stop if no new start request arrived meanwhile.
        if (!stopSelfResult(lastStartId)) return false
        DownloadWorker.cancel(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        return true
    }

    private fun handOver() {
        leaving = true
        DownloadWorker.schedule(this, DownloadWorker.waitMs())
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // Android 15+ gives a service like this about 6 hours a day in the background; opening the app
    // starts them afresh. Until then it goes on a bit at a time.
    override fun onTimeout(startId: Int, fgsType: Int) {
        PhoneDownloader.serviceRefused()
        handOver()
    }

    override fun onDestroy() {
        Core.appScope.launch {
            PhoneDownloader.stop(this@DownloadService)
            // (One more progress update may have come in after the notification was taken away.)
            if (!PhoneDownloader.running) PhoneDownloader.hide()
        }
        super.onDestroy()
    }

    companion object {
        /** This long with nothing able to download, and the service leaves it to [DownloadWorker]. */
        private const val LET_GO_MS = 10 * 60_000L
        const val EXTRA_OPEN_DOWNLOADS = "app.kinostash.android.OPEN_DOWNLOADS"
    }
}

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
    @Volatile private var gone = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PhoneDownloader.createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // (Only here, not in onCreate too: once a refused service has stopped itself, Android doesn't refuse
        // it again, it just does nothing, and it would look as if it was going.)
        if (!startInForeground(notification("Downloading…"))) {
            // Its hours for today are used up, or the phone has only just started: in the background, then, a bit at a time.
            PhoneDownloader.serviceRefused()
            DownloadWorker.schedule(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Core.appScope.launch {
            PhoneDownloader.start(this@DownloadService)
            if (gone) PhoneDownloader.stop(this@DownloadService) // stopped before this got its turn
        }
        // In case Android stops the app halfway through: it starts this again by itself after a moment (since
        // Android 12 mostly without letting it into the foreground, and then a job goes on from there). Some
        // phones don't, so a job has a look later too.
        DownloadWorker.schedule(this, DownloadWorker.CHECK_BACK_MS, replace = false)
        return START_STICKY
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
        if (active.any { it.status == DownloadStatus.DOWNLOADING } || OfflineDownloads.streaming.value || OfflineDownloads.moving.value != null || DownloadRepairs.now() != null) waitingSince = 0L
        else if (waitingSince == 0L) waitingSince = now
        else if (now - waitingSince > LET_GO_MS) { if (handOver()) return else waitingSince = 0L }
        PhoneDownloader.show(PhoneDownloader.progress(active).setOngoing(true).build())
    }

    override fun onIdle(): Boolean {
        // Only stop if no new start request arrived meanwhile.
        if (!stopSelfResult(lastStartId)) return false
        DownloadWorker.cancel(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        return true
    }

    /** Leaves the rest to [DownloadWorker]. False: it was started again just now, so it stays. */
    private fun handOver(): Boolean {
        // (Never a plain stopSelf(): with a new start on its way Android closes the app for it.)
        if (!stopSelfResult(lastStartId)) return false
        leaving = true
        DownloadWorker.schedule(this, DownloadWorker.waitMs())
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        return true
    }

    // Android 15+ gives a service like this about 6 hours a day in the background; opening the app
    // starts them afresh. Until then it goes on a bit at a time.
    override fun onTimeout(startId: Int, fgsType: Int) {
        PhoneDownloader.serviceRefused()
        handOver()
    }

    override fun onDestroy() {
        gone = true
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

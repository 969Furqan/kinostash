package app.kinostash.android.downloads

import app.kinostash.android.downloads.DownloadEngine
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.kinostash.android.ui.MainActivity
import timber.log.Timber

/** Runs the shared [DownloadEngine] in a foreground service, with a progress notification. */
class DownloadService : Service() {
    @Volatile private var lastStartId = 0

    private val engine = object : DownloadEngine() {
        override fun networkAllowed(): Boolean {
            val cm = getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            return !OfflineDownloads.wifiOnly.value || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }

        override fun onIdle(): Boolean {
            holdLocks(false)
            // Only stop if no new start request arrived meanwhile.
            if (!stopSelfResult(lastStartId)) return false
            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            return true
        }

        override fun onActive(active: List<DownloadItem>) {
            holdLocks(active.any { it.status == DownloadStatus.DOWNLOADING })
            updateNotification(active)
        }
        override fun onFinished(title: String) = notifyDone(title)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
        if (!startInForeground(buildNotification("Starting downloads…", null))) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!startInForeground(buildNotification("Downloading…", null))) {
            stopSelf()
            return START_NOT_STICKY
        }
        lastStartId = startId
        engine.ensureRunning()
        // Not sticky: unfinished downloads continue when the app is opened again, instead of
        // Android restarting the service in the background.
        return START_NOT_STICKY
    }

    private fun startInForeground(n: Notification): Boolean = runCatching {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }.onFailure { Timber.e(it, "startForeground failed") }.isSuccess

    // Android 15+ limits data-sync services to ~6 hours a day; opening the app resets it. Leave the
    // downloads in line (not paused), so they carry on by themselves the next time Kinostash opens.
    override fun onTimeout(startId: Int, fgsType: Int) {
        OfflineDownloads.store.items.value.filter { it.status.isActive }.forEach { item ->
            OfflineDownloads.store.update(item.id) { it.copy(status = DownloadStatus.QUEUED, speed = 0, error = DownloadEngine.LIMIT_NOTE) }
        }
        OfflineDownloads.store.flush(force = true)
        stopSelf()
    }

    // --- Staying awake while downloading ---------------------------------------------------------
    // With the screen off Android lets the CPU sleep and puts Wi-Fi into power saving, which slows
    // downloads to a crawl. Both locks are held only while something is actually transferring.

    private val wakeLock by lazy {
        getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "kinostash:downloads")
            .apply { setReferenceCounted(false) }
    }

    @Suppress("DEPRECATION") // HIGH_PERF still keeps Wi-Fi out of power saving with the screen off
    private val wifiLock by lazy {
        applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kinostash:downloads")
            ?.apply { setReferenceCounted(false) }
    }

    private fun holdLocks(on: Boolean) = runCatching {
        if (on) {
            // Re-armed every second while downloading; lapses by itself if the engine ever stops calling.
            wakeLock.acquire(5 * 60_000L)
            wifiLock?.takeIf { !it.isHeld }?.acquire()
        } else {
            if (wakeLock.isHeld) wakeLock.release()
            wifiLock?.takeIf { it.isHeld }?.release()
        }
    }.onFailure { Timber.w(it, "download locks") }

    override fun onDestroy() {
        holdLocks(false)
        engine.shutdown()
        super.onDestroy()
    }

    private fun updateNotification(active: List<DownloadItem>) {
        val downloading = active.filter { it.status == DownloadStatus.DOWNLOADING }
        val done = active.sumOf { it.bytesDone }
        val total = active.sumOf { it.bytesTotal }
        val text = when {
            active.all { it.status == DownloadStatus.WAITING_FOR_WIFI } -> "Waiting for Wi-Fi (${active.size})"
            active.all { it.error == DownloadEngine.CHARGING_NOTE } -> "Waiting to be plugged in (${active.size})"
            active.all { it.error == DownloadEngine.WINDOW_NOTE } -> app.kinostash.android.Core.settings.let { s ->
                "Scheduled for ${app.kinostash.android.downloads.DownloadWindow.clock(s.downloadFrom)} (${active.size})"
            }
            active.all { app.kinostash.android.downloads.StorageGuard.isNote(it.error) } -> "Waiting for free space (${active.size})"
            downloading.isEmpty() -> "Preparing ${active.size} download(s)…"
            else -> DownloadStatusText.overall(active)?.line ?: "${downloading.size} downloading"
        }
        val pct = if (total > 0) (done * 100 / total).toInt() else null
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text, pct)) }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra(EXTRA_OPEN_DOWNLOADS, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildNotification(text: String, percent: Int?): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloads")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .apply { if (percent != null) setProgress(100, percent, false) else setProgress(0, 0, true) }
            .build()

    private fun notifyDone(title: String) {
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Download complete")
            .setContentText(title)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(title.hashCode(), n) }
    }

    companion object {
        private const val CHANNEL_ID = "offline_downloads"
        private const val NOTIFICATION_ID = 11471
        const val EXTRA_OPEN_DOWNLOADS = "app.kinostash.android.OPEN_DOWNLOADS"
        const val STREAMING_NOTE = DownloadEngine.STREAMING_NOTE
    }
}

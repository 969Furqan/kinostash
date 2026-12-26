package app.kinostash.android.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.kinostash.android.App
import app.kinostash.android.Core
import app.kinostash.android.PhoneNotices
import app.kinostash.android.ui.MainActivity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * The phone's downloader: one engine for the whole app, so a file is never written by two at once.
 * It's kept alive by whoever may run it at the moment: [DownloadService] while Kinostash is in use,
 * [DownloadWorker] when Android gives it some time in the background.
 */
object PhoneDownloader {
    interface Host {
        /** What's downloading or waiting, about once a second. */
        fun onActive(active: List<DownloadItem>)
        /** Nothing left to do. True: this host lets go (false: something new just came in). */
        fun onIdle(): Boolean
    }

    private val app: Context get() = App.instance
    @Volatile private var host: Host? = null
    private val hostLock = Any()
    /** Starting and stopping, one after the other. */
    private val turn = Mutex()

    private val engine = object : DownloadEngine() {
        override fun networkAllowed(): Boolean {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            return !OfflineDownloads.wifiOnly.value || Core.platform.isUnmetered()
        }

        override fun onIdle(): Boolean {
            holdLocks(false)
            return synchronized(hostLock) { (host?.onIdle() ?: true).also { if (it) host = null } }
        }

        override fun onActive(active: List<DownloadItem>) {
            holdLocks(active.any { it.status == DownloadStatus.DOWNLOADING } || OfflineDownloads.moving.value != null || DownloadRepairs.now() != null)
            host?.onActive(active)
        }

        override fun onFinished(item: DownloadItem) = PhoneNotices.downloaded(app, item)
    }

    val running: Boolean get() = host != null
    fun isHost(h: Host) = host === h

    /** [h] keeps the downloader going from now on. Whoever did before lets go; transfers just carry on. */
    suspend fun start(h: Host) = turn.withLock {
        synchronized(hostLock) { host = h }
        engine.ensureRunning()
    }

    /** [h] can't keep it going any longer: unless another took over, transfers stop and wait in line. */
    suspend fun stop(h: Host) = turn.withLock {
        if (host !== h) return@withLock
        engine.standDown()
        synchronized(hostLock) { if (host === h) host = null }
        holdLocks(false)
    }

    // --- The foreground service ---------------------------------------------------------------

    @Volatile private var refusedAt = 0L
    /** Android wouldn't let the service run (since Android 15 it gets about 6 hours a day in the background). */
    fun serviceRefused() { refusedAt = SystemClock.elapsedRealtime() }
    /** Kinostash is in front again: that gives the service its hours back. */
    fun appOpened() { refusedAt = 0L }

    /** Stands in for Android in tests. */
    internal var startForeground: (Context) -> Unit = { ContextCompat.startForegroundService(it, Intent(it, DownloadService::class.java)) }

    /** Starts [DownloadService]; false when Android doesn't allow it (mostly: Kinostash isn't open). */
    fun startService(ctx: Context): Boolean {
        if (refusedAt != 0L && SystemClock.elapsedRealtime() - refusedAt < 60 * 60_000L) return false
        return runCatching { startForeground(ctx) }.isSuccess
    }

    // --- Staying awake while downloading ------------------------------------------------------
    // With the screen off Android lets the CPU sleep and puts Wi-Fi into power saving, which slows
    // downloads to a crawl. Both locks are held only while something is actually transferring.

    private val wakeLock by lazy {
        app.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "kinostash:downloads")
            .apply { setReferenceCounted(false) }
    }

    @Suppress("DEPRECATION") // HIGH_PERF still keeps Wi-Fi out of power saving with the screen off
    private val wifiLock by lazy {
        app.getSystemService(android.net.wifi.WifiManager::class.java)
            ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kinostash:downloads")
            ?.apply { setReferenceCounted(false) }
    }

    @Synchronized private fun holdLocks(on: Boolean) {
        runCatching {
            if (on) {
                // Re-armed every second while downloading; lapses by itself if the engine ever stops calling.
                wakeLock.acquire(5 * 60_000L)
                wifiLock?.takeIf { !it.isHeld }?.acquire()
            } else {
                if (wakeLock.isHeld) wakeLock.release()
                wifiLock?.takeIf { it.isHeld }?.release()
            }
        }.onFailure { Timber.w(it, "download locks") }
    }

    // --- Notifications ------------------------------------------------------------------------

    private val notifications get() = app.getSystemService(NotificationManager::class.java)

    fun createChannel() = notifications.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW))

    /** "2 downloading · 4.2 MB/s · about 18 min left", or what they're waiting for. */
    fun describe(active: List<DownloadItem>, repairs: String? = DownloadStatusText.repairs(OfflineDownloads.store.items.value)): String = when {
        active.none { it.status == DownloadStatus.DOWNLOADING } && OfflineDownloads.moving.value != null -> DownloadStatusText.moving(OfflineDownloads.moving.value!!)
        active.none { it.status == DownloadStatus.DOWNLOADING } && repairs != null -> repairs
        active.isEmpty() -> OfflineDownloads.store.items.value.let { all -> if (all.any { it.moveTo != null }) "Moving downloads…" else all.firstOrNull { it.repair && it.error != null }?.error ?: "Checking a download…" }
        active.all { it.status == DownloadStatus.WAITING_FOR_WIFI } -> "Waiting for Wi-Fi (${active.size})"
        active.all { it.error == DownloadEngine.CHARGING_NOTE } -> "Waiting to be plugged in (${active.size})"
        active.all { it.error == DownloadEngine.STREAMING_NOTE } -> "Paused while you're streaming (${active.size})"
        active.all { it.error == DownloadEngine.WINDOW_NOTE } -> "Scheduled for ${DownloadWindow.clock(Core.settings.downloadFrom)} (${active.size})"
        active.all { StorageGuard.isNote(it.error) } -> "Waiting for free space (${active.size})"
        active.all { it.error == DownloadEngine.AWAY_NOTE } -> "Waiting for the memory card (${active.size})"
        active.none { it.status == DownloadStatus.DOWNLOADING } -> "Preparing ${active.size} download(s)…"
        else -> DownloadStatusText.overall(active)?.line ?: "${active.size} downloading"
    }

    private fun openDownloads(): PendingIntent = MainActivity.pending(app, DownloadService.EXTRA_OPEN_DOWNLOADS)

    fun progress(text: String, percent: Int? = null): NotificationCompat.Builder = NotificationCompat.Builder(app, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("Downloads")
        .setContentText(text)
        .setOnlyAlertOnce(true)
        .setContentIntent(openDownloads())
        .apply { if (percent != null) setProgress(100, percent, false) else setProgress(0, 0, true) }

    fun progress(active: List<DownloadItem>): NotificationCompat.Builder {
        val total = active.sumOf { it.bytesTotal }
        val moving = OfflineDownloads.moving.value?.takeIf { active.none { it.status == DownloadStatus.DOWNLOADING } }
        val repair = DownloadRepairs.now()?.takeIf { active.none { it.status == DownloadStatus.DOWNLOADING } }
        return progress(describe(active), moving?.percent ?: if (repair != null) repair.mending?.percent else if (total > 0) (active.sumOf { it.bytesDone } * 100 / total).toInt() else null)
    }

    fun show(n: Notification) { runCatching { notifications.notify(NOTIFICATION_ID, n) } }
    fun hide() { runCatching { notifications.cancel(NOTIFICATION_ID) } }

    private const val CHANNEL_ID = "offline_downloads"
    const val NOTIFICATION_ID = 11471
}

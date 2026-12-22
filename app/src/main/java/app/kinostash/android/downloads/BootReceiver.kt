package app.kinostash.android.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.kinostash.android.ui.MainActivity

/**
 * After the phone restarts (or Kinostash is updated) with downloads unfinished, they carry on in the
 * background. Where the phone doesn't let Kinostash do anything there, a notification says so: one
 * tap opens the app and they go on.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val waiting = runCatching { OfflineDownloads.store.items.value.count { it.status.isActive } }.getOrDefault(0)
        if (waiting == 0) return
        DownloadWorker.schedule(context)
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        if (android.os.Build.VERSION.SDK_INT < 28 || !am.isBackgroundRestricted) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).putExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (waiting == 1) "1 download to finish" else "$waiting downloads to finish")
            .setContentText("Tap to carry on downloading")
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    companion object {
        private const val CHANNEL_ID = "offline_downloads"
        private const val NOTIFICATION_ID = 11472
    }
}

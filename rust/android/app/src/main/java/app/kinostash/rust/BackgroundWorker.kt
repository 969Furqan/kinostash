package app.kinostash.rust

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/**
 * Twice a day, while the app is closed: new episodes of series in the library, and a new app
 * version (both following the settings). The checks run in Rust; this posts the notifications.
 */
class BackgroundWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val json = runCatching { Native.backgroundCheck(applicationContext) }.getOrElse { return Result.retry() }
        val list = runCatching { JSONArray(json) }.getOrNull() ?: return Result.success()
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(
            applicationContext, 0, Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        for (i in 0 until list.length()) {
            val n = list.getJSONObject(i)
            val channel = n.getString("channel")
            if (nm.getNotificationChannel(channel) == null) {
                val name = if (channel == "updates") "App updates" else "New episodes"
                nm.createNotificationChannel(NotificationChannel(channel, name, NotificationManager.IMPORTANCE_DEFAULT))
            }
            val text = n.getString("text")
            val notification = Notification.Builder(applicationContext, channel)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(n.getString("title"))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            runCatching { nm.notify(n.getInt("id"), notification) }
        }
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<BackgroundWorker>(12, TimeUnit.HOURS).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("background-check", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

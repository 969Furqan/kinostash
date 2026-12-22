package app.kinostash.android.data

import app.kinostash.android.Core
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.kinostash.android.App
import app.kinostash.android.ui.MainActivity
import java.util.concurrent.TimeUnit

/** Twice a day: refresh the release schedules of library series and notify about episodes that came out. */
class EpisodeNotifier(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = Core
        val on = app.settings.episodeNotifications
        if (on) runCatching { app.upcoming.refresh() }
        val prefs = app.platform.prefs("episode_notifier")
        val now = System.currentTimeMillis()
        val (fresh, told) = app.upcoming.news(prefs.getStringSet("told", null), prefs.getLong("last_check", now - Upcoming.DAY), now)
        prefs.edit().putLong("last_check", now).putStringSet("told", told).apply()
        if (!on || fresh.isEmpty()) return Result.success() // (turned on again later: no pile of old ones)

        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "New episodes", NotificationManager.IMPORTANCE_DEFAULT))
        fresh.groupBy { it.metaId }.forEach { (metaId, eps) ->
            val first = eps.first()
            val text = eps.joinToString(", ") { listOf(it.code, it.title).filter { s -> s.isNotBlank() }.joinToString(" ") }
            val n = NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("New episode: ${first.showName}")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(MainActivity.pending(applicationContext, MainActivity.EXTRA_OPEN_TITLE, "series|$metaId"))
                .build()
            runCatching { nm.notify(metaId.hashCode(), n) }
        }
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "new_episodes"

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<EpisodeNotifier>(12, TimeUnit.HOURS).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("episode-notifier", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

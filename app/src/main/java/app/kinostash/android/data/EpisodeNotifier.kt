package app.kinostash.android.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.kinostash.android.Core
import java.util.concurrent.TimeUnit

/** Twice a day: refresh the release schedules of library series and notify about episodes that came out, and about what you've been waiting for. */
class EpisodeNotifier(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        News.look().forEach(Core.platform::tell)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<EpisodeNotifier>(12, TimeUnit.HOURS).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("episode-notifier", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

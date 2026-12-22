package app.kinostash.android.downloads

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Smart downloads while Kinostash isn't open: looks for a show's next episode when it's due ([SmartDownloads.check]). */
class SmartDownloadsWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        // (Also sets when to look next.) What it finds, [DownloadWorker] downloads.
        SmartDownloads.check()
        return Result.success()
    }

    companion object {
        private const val WORK = "smart-downloads"

        /** Look [at] this time, or as soon after as Android allows; null: there's nothing to look for. */
        fun schedule(ctx: Context, at: Long?) {
            runCatching {
                val wm = WorkManager.getInstance(ctx)
                if (at == null) { wm.cancelUniqueWork(WORK); return }
                val req = PeriodicWorkRequestBuilder<SmartDownloadsWorker>(12, TimeUnit.HOURS)
                    .setNextScheduleTimeOverride(maxOf(at, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(15)))
                    // On the network its downloads may use: on mobile data they'd only be waiting for Wi-Fi.
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(if (OfflineDownloads.wifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
                    .build()
                wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
            }.onFailure { timber.log.Timber.w(it, "couldn't schedule smart downloads") }
        }
    }
}

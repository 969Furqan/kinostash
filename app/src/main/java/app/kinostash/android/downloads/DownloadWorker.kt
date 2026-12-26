package app.kinostash.android.downloads

import android.content.Context
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.kinostash.android.Core
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * Carries on with the downloads while Kinostash isn't open. Android starts it when there's a
 * network they may use (and power, if that's asked for) and lets it run for ten minutes at a time;
 * it asks for the next ten as long as it gets anywhere.
 */
class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params), PhoneDownloader.Host {
    @Volatile private var idle = false
    @Volatile private var bytes = -1L
    @Volatile private var movedAt = 0L
    private var moves = 0

    override suspend fun doWork(): Result {
        when {
            waiting() == 0 -> return Result.success()
            // The app is at it itself, or you're watching something: have a look later, in case that gets cut off.
            PhoneDownloader.running || OfflineDownloads.streaming.value -> { again(CHECK_BACK_MS); return Result.success() }
            !DownloadWindow.open() -> { again(waitMs()); return Result.success() }
            // Where Android allows it, the app's own service takes it from here, with no time limit.
            PhoneDownloader.startService(applicationContext) -> { again(CHECK_BACK_MS); return Result.success() }
        }
        movedAt = SystemClock.elapsedRealtime()
        PhoneDownloader.createChannel()
        PhoneDownloader.start(this)
        try {
            withTimeoutOrNull(RUN_MS) {
                while (!idle && PhoneDownloader.isHost(this@DownloadWorker) && SystemClock.elapsedRealtime() - movedAt < STUCK_MS) delay(500)
            }
        } finally {
            withContext(NonCancellable) {
                PhoneDownloader.stop(this@DownloadWorker)
                if (!PhoneDownloader.running) PhoneDownloader.hide()
            }
        }
        when {
            waiting() == 0 -> Unit
            PhoneDownloader.running -> again(CHECK_BACK_MS) // the app was opened: it took over
            moves > 1 -> again(waitMs())
            // Nobody to get it from right now: longer and longer between tries, not ten minutes for nothing each time.
            else -> inputData.getInt(QUIET, 0).let { n -> again(maxOf(waitMs(), QUIET_WAIT_MS shl n.coerceAtMost(4)), n + 1) }
        }
        return Result.success()
    }

    override fun onActive(active: List<DownloadItem>) {
        val now = active.sumOf { it.bytesDone } + (OfflineDownloads.moving.value?.done ?: 0) + (DownloadRepairs.now()?.mending?.done ?: 0)
        if (now != bytes) { bytes = now; movedAt = SystemClock.elapsedRealtime(); moves++ }
        // (Goes away by itself if Android stops the app without a word.)
        PhoneDownloader.show(PhoneDownloader.progress(active).setTimeoutAfter(60_000).build())
    }

    override fun onIdle(): Boolean { idle = true; return true }

    private fun again(delayMs: Long, quiet: Int = 0) = enqueue(applicationContext, delayMs, ExistingWorkPolicy.APPEND_OR_REPLACE, quiet)

    companion object {
        private const val WORK = "downloads"
        private const val QUIET = "quiet"
        /** Android stops a background job after ten minutes: stop in good order before that. */
        private const val RUN_MS = 9 * 60_000L
        /** This long without a single byte, and it's no use going on now. */
        private const val STUCK_MS = 3 * 60_000L
        private const val QUIET_WAIT_MS = 30 * 60_000L
        /** While the app itself is downloading: when to look whether it still is. */
        const val CHECK_BACK_MS = 20 * 60_000L

        private fun waiting() = OfflineDownloads.store.items.value.count { it.hasWork }

        /** Carry on downloading in the background, [delayMs] from now at the earliest. */
        fun schedule(ctx: Context, delayMs: Long = 0, replace: Boolean = true) =
            enqueue(ctx, delayMs, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, 0)

        fun cancel(ctx: Context) { runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(WORK) } }

        /** Until the download hours begin, if they're on. (Waiting for Wi-Fi or power is Android's part.) */
        fun waitMs(now: LocalTime = LocalTime.now()): Long {
            if (DownloadWindow.open(now)) return 0
            val from = LocalTime.of(Core.settings.downloadFrom.coerceIn(0, 23), 0)
            return Math.floorMod(java.time.Duration.between(now, from).toMillis(), TimeUnit.DAYS.toMillis(1)) + 60_000
        }

        private fun enqueue(ctx: Context, delayMs: Long, policy: ExistingWorkPolicy, quiet: Int) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(if (OfflineDownloads.wifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresCharging(Core.settings.downloadWhileCharging)
                    .setRequiresBatteryNotLow(true)
                    .build()
                val req = OneTimeWorkRequestBuilder<DownloadWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setInputData(workDataOf(QUIET to quiet))
                    .build()
                WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, policy, req)
            }.onFailure { timber.log.Timber.w(it, "couldn't schedule downloads") }
        }
    }
}

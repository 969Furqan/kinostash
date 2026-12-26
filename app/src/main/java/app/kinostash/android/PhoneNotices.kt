package app.kinostash.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.os.bundleOf
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.kinostash.android.data.Notice
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.MainActivity
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.TitleActions
import java.util.concurrent.TimeUnit

/** The phone's notifications about what's ready to watch and what's new, with buttons to do so. */
object PhoneNotices {
    private const val ID = 7
    private const val ITEMS = "kinostash.items"
    private fun manager(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    /** While Android asks whether these may be shown: what they'd have been about, for when the answer is yes. */
    private var meanwhile: MutableList<DownloadItem>? = null
    @Synchronized fun asking() { if (meanwhile == null) meanwhile = mutableListOf() }
    fun answered(ctx: Context, yes: Boolean) {
        val missed = synchronized(this) { meanwhile.orEmpty().also { meanwhile = null } }
        if (yes) missed.forEach { downloaded(ctx, it) }
    }

    /** [item] is downloaded. The ones of the same show that you haven't looked at yet are told about together. */
    fun downloaded(ctx: Context, item: DownloadItem) {
        if (synchronized(this) { meanwhile?.takeIf { !Core.platform.mayNotify() }?.add(item) } != null) return
        val shown = manager(ctx).activeNotifications
        fun about(key: String) = shown.firstOrNull { it.tag == key }?.notification?.extras?.getStringArrayList(ITEMS).orEmpty()
        val before = about(Notice.readyKey(item.groupKey))
        // (It was new, and now it's here: one of them will do.)
        for (key in listOf(Notice.newKey(item.groupKey), Notice.hereKey(item.groupKey))) if (about(key) == listOf(item.videoId)) manager(ctx).cancel(key, ID)
        show(ctx, Notice.downloaded((before + item.id).distinct().mapNotNull { OfflineDownloads.store.get(it) }.ifEmpty { listOf(item) }))
    }

    fun show(ctx: Context, n: Notice) {
        val done = n.kind == Notice.Kind.DOWNLOADED || n.kind == Notice.Kind.CHECKED
        val nm = manager(ctx)
        val channel = when (n.kind) { Notice.Kind.DOWNLOADED, Notice.Kind.CHECKED -> "offline_downloads"; Notice.Kind.NEW_EPISODES -> "new_episodes"; Notice.Kind.AVAILABLE -> "available" }
        nm.createNotificationChannel(when (n.kind) {
            Notice.Kind.DOWNLOADED, Notice.Kind.CHECKED -> NotificationChannel(channel, "Downloads", NotificationManager.IMPORTANCE_LOW)
            Notice.Kind.NEW_EPISODES -> NotificationChannel(channel, "New episodes", NotificationManager.IMPORTANCE_DEFAULT)
            Notice.Kind.AVAILABLE -> NotificationChannel(channel, "What you're waiting for", NotificationManager.IMPORTANCE_DEFAULT)
        })
        val title = if (n.metaType != null && n.metaId != null) "${n.metaType}|${n.metaId}" else null
        val b = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(if (done) android.R.drawable.stat_sys_download_done else android.R.drawable.ic_media_play)
            .setContentTitle(n.title).setContentText(n.text).setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
            .setAutoCancel(true).setOnlyAlertOnce(done)
            .addExtras(bundleOf(ITEMS to ArrayList(n.items)))
            .setContentIntent(if (done || title == null) MainActivity.pending(ctx, DownloadService.EXTRA_OPEN_DOWNLOADS) else MainActivity.pending(ctx, MainActivity.EXTRA_OPEN_TITLE, title))
        if (title != null) n.watch?.let { w -> b.addAction(android.R.drawable.ic_media_play, listOfNotNull("Watch", w.code).joinToString(" "), MainActivity.pending(ctx, MainActivity.EXTRA_WATCH, "$title|${w.videoId}")) }
        if (title != null && n.download.isNotEmpty()) b.addAction(android.R.drawable.stat_sys_download, "Download", PendingIntent.getBroadcast(
            ctx, n.key.hashCode(), Intent(ctx, NoticeReceiver::class.java).putExtra(NoticeReceiver.TITLE, title).putExtra(NoticeReceiver.VIDEOS, n.download.toTypedArray()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ))
        runCatching { nm.notify(n.key, ID, b.build()) }
    }

    /** You've seen to what they said about this title. */
    fun clear(ctx: Context, metaId: String) = runCatching { for (key in listOf(Notice.readyKey(metaId), Notice.newKey(metaId), Notice.hereKey(metaId))) manager(ctx).cancel(key, ID) }
}

/** "Download" on a "New episode" notification. */
class NoticeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val title = i.getStringExtra(TITLE) ?: return
        val videos = i.getStringArrayExtra(VIDEOS) ?: return
        PhoneNotices.clear(ctx, title.substringAfter('|'))
        Core.platform.toast("Looking for the best copy…")
        // (As a job of the system's, so it isn't lost when the app is closed, or without internet for the moment.)
        WorkManager.getInstance(ctx).enqueue(
            OneTimeWorkRequestBuilder<EpisodeDownload>().setInputData(Data.Builder().putString(TITLE, title).putStringArray(VIDEOS, videos).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES).build(),
        )
    }

    companion object {
        const val TITLE = "title"
        const val VIDEOS = "videos"
    }
}

/** Finds copies of the episodes and puts them into the download queue. One that's only just out may not have any yet: it keeps looking for a day and a half. */
class EpisodeDownload(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val (type, id) = (inputData.getString(NoticeReceiver.TITLE) ?: return Result.success()).split('|', limit = 2)
        val later = if (runAttemptCount < TRIES) Result.retry() else Result.failure()
        val meta = runCatching { MetaCache.load(type, id) }.getOrNull() ?: return later
        val left = inputData.getStringArray(NoticeReceiver.VIDEOS).orEmpty().mapNotNull { v -> meta.videos.firstOrNull { it.id == v } }.filter { v ->
            // (Later on, only what still has none: one you've paused since stays paused.)
            if (runAttemptCount == 0 || OfflineDownloads.of(v.id) == null) TitleActions.autoDownload(meta, v)
            OfflineDownloads.of(v.id) == null
        }
        if (left.isEmpty()) return Result.success()
        if (runAttemptCount == 0) Core.platform.toast("No copy of ${meta.name} ${TitleActions.label(left.first()).substringBefore(" · ")} yet. Kinostash keeps looking.", long = true)
        return later
    }

    companion object {
        /** After 10, 20, 40… minutes, then every 5 hours. */
        private const val TRIES = 10
    }
}

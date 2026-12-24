package app.kinostash.android

import android.app.Application
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.server.StremioServer
import timber.log.Timber

class App : Application() {
    /** For app-wide background work (sync etc.). */
    val appScope get() = Core.appScope

    lateinit var server: StremioServer
        private set

    override fun onCreate() {
        super.onCreate()
        // The restart helper's own process (after a restore) needs none of the app started.
        if (getProcessName().endsWith(":restart")) return
        instance = this
        CrashReporter.install(this)
        Timber.plant(Timber.DebugTree())
        val platform = AndroidPlatform(this)
        Core.init(platform)
        Core.player = app.kinostash.android.ui.HereOrOnTv(object : app.kinostash.android.player.PlayerLauncher {
            override fun play(req: app.kinostash.android.player.PlayRequest) {
                // Peers are found while the player opens, not after.
                if (req.filePath == null && app.kinostash.android.downloads.Unfinished.of(req) == null) Core.warmUp(req.stream)
                app.kinostash.android.player.notePlayed(req, req.stream)
                PhoneNotices.clear(this@App, req.metaId)
                app.kinostash.android.player.PlayerActivity.start(this@App, req)
            }
            override fun playDownload(d: app.kinostash.android.downloads.DownloadItem) {
                PhoneNotices.clear(this@App, d.groupKey)
                app.kinostash.android.player.PlayerActivity.startDownload(this@App, d)
            }
        })
        server = StremioServer(this)
        Core.server = server
        Core.updates = app.kinostash.android.update.AndroidUpdates(this)
        OfflineDownloads.init()
        platform.watchCards()
        Core.groups.start()
        app.kinostash.android.downloads.AutoClean.run()
        app.kinostash.android.downloads.SmartDownloads.start()
        app.kinostash.android.data.GoingOn.start()
        runCatching { app.kinostash.android.data.EpisodeNotifier.schedule(this) }
        app.kinostash.android.update.AppUpdater.init(this)
        runCatching { app.kinostash.android.update.UpdateWorker.schedule(this) }
        app.kinostash.android.data.StartTimes.step("app")
    }

    companion object {
        lateinit var instance: App
            private set
    }
}

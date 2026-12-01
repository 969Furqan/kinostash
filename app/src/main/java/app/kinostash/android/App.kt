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
        instance = this
        CrashReporter.install(this)
        Timber.plant(Timber.DebugTree())
        Core.init(AndroidPlatform(this))
        server = StremioServer(this)
        OfflineDownloads.init(this)
        app.kinostash.android.downloads.AutoClean.run(this)
        runCatching { app.kinostash.android.data.EpisodeNotifier.schedule(this) }
        app.kinostash.android.update.AppUpdater.init(this)
        runCatching { app.kinostash.android.update.UpdateWorker.schedule(this) }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}

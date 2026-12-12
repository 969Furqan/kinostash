package app.kinostash.android.tv

import android.app.Application
import app.kinostash.android.AndroidPlatform
import app.kinostash.android.Core
import app.kinostash.android.CrashReporter
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.server.StremioServer

/** Kinostash on a TV: the same library, addons, sync and player as the phone, without downloads. */
class TvApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName().endsWith(":restart")) return
        CrashReporter.install(this)
        Core.init(TvPlatform(this))
        PlayerActivity.screen = TvPlayerActivity::class.java
        Core.player = object : app.kinostash.android.player.PlayerLauncher {
            override fun play(req: app.kinostash.android.player.PlayRequest) {
                if (req.filePath == null) Core.warmUp(req.stream)
                Core.lastStreams.record(req.videoId, req.stream)
                PlayerActivity.start(this@TvApp, req)
            }
            override fun playDownload(d: app.kinostash.android.downloads.DownloadItem) {} // no downloads on TV
        }
        Core.server = StremioServer(this)
        Core.updates = app.kinostash.android.update.AndroidUpdates(this)
        // The download list stays empty on TV; the player and Home only look it up.
        OfflineDownloads.init()
        app.kinostash.android.update.AppUpdater.init(this)
    }
}

/** The phone's platform, minus what a TV doesn't do. */
class TvPlatform(ctx: android.content.Context) : AndroidPlatform(ctx) {
    override fun startDownloads() {}
    override fun hasBattery() = false
    override fun isCharging() = true
}

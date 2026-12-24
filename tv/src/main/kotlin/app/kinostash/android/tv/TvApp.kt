package app.kinostash.android.tv

import android.app.Application
import app.kinostash.android.AndroidPlatform
import app.kinostash.android.Core
import app.kinostash.android.CrashReporter
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.server.StremioServer
import kotlinx.coroutines.launch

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
                app.kinostash.android.player.notePlayed(req, req.stream)
                PlayerActivity.start(this@TvApp, req)
            }
            override fun playDownload(d: app.kinostash.android.downloads.DownloadItem) {} // no downloads on TV
        }
        Core.server = StremioServer(this)
        Core.updates = app.kinostash.android.update.AndroidUpdates(this)
        // The download list stays empty on TV; the player and Home only look it up.
        OfflineDownloads.init()
        app.kinostash.android.update.AppUpdater.init(this)
        app.kinostash.android.data.GoingOn.start()
        // Play on TV and the remote, from linked phones and computers.
        registerActivityLifecycleCallbacks(Foreground)
        app.kinostash.android.data.TvLink.receiver = TvReceiver
        app.kinostash.android.data.StartTimes.step("app")
    }
}

/** The phone's platform, minus what a TV doesn't do. */
class TvPlatform(private val ctx: android.content.Context) : AndroidPlatform(ctx) {
    override val goingOnWords get() = "Go on from the TV's home screen" to "What you're watching is in the TV's own row for that (Continue watching or Play next), too"
    override suspend fun goingOn(list: List<app.kinostash.android.data.GoOn>) = WatchNext.update(ctx, list)
    override fun startDownloads() {}
    override fun hasBattery() = false
    override fun isCharging() = true
}

/** Whether one of the app's screens is showing (a TV can only start the player then). */
object Foreground : android.app.Application.ActivityLifecycleCallbacks {
    @Volatile var started = 0
        private set
    override fun onActivityStarted(a: android.app.Activity) { started++ }
    override fun onActivityStopped(a: android.app.Activity) { started = (started - 1).coerceAtLeast(0) }
    override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
    override fun onActivityResumed(a: android.app.Activity) {}
    override fun onActivityPaused(a: android.app.Activity) {}
    override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
    override fun onActivityDestroyed(a: android.app.Activity) {}
}

/** What the TV does when a linked phone or computer sends something to play, or presses a remote button. */
object TvReceiver : app.kinostash.android.data.TvLink.Receiver {
    override fun play(req: app.kinostash.android.player.PlayRequest, resumeMs: Long?): Boolean {
        if (Foreground.started == 0) return false // Android won't let a background app open the player
        // Carry on from where the phone was (handed straight to the player: the one closing here saves
        // its own position on the way out, which mustn't win).
        TvPlayerActivity.current?.get()?.takeIf { !it.isFinishing }?.finish()
        if (resumeMs != null && resumeMs > 0) app.kinostash.android.player.ResumePoint.startNextAt(req.videoId, resumeMs)
        if (req.stream != null) Core.player.play(req)
        else Core.appScope.launch { // a downloaded file on the phone: the TV picks its own copy
            val meta = runCatching { app.kinostash.android.ui.MetaCache.soon(req.metaType, req.metaId) }.getOrNull() ?: return@launch
            TitleActions.playBestOrSay(meta, meta.videos.find { it.id == req.videoId })
        }
        return true
    }

    override fun command(cmd: String, value: Long) {
        val a = TvPlayerActivity.current?.get()?.takeIf { !it.isFinishing } ?: return
        when (cmd) {
            "toggle" -> a.togglePlay()
            "seek" -> a.seekBy(value)
            "seekTo" -> a.seekTo(value)
            "next" -> a.upNext.playNow()
            "stop" -> a.finish()
        }
    }
}

package app.kinostash.android.update

import android.content.Context

/** [AppUpdates] on Android: APKs from GitHub Releases, installed with the system package installer. */
class AndroidUpdates(private val ctx: Context) : AppUpdates {
    override val state get() = AppUpdater.state
    override val lastCheck get() = AppUpdater.lastCheck
    override suspend fun check(quiet: Boolean) = AppUpdater.check(ctx, quiet)
    override suspend fun downloadAndInstall(rel: AppRelease) = AppUpdater.downloadAndInstall(ctx, rel)
    override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) = AppUpdater.installPrepared(ctx, ready)
    override suspend fun reinstall(installing: UpdateState.Installing) = AppUpdater.reinstall(ctx, installing)
    override fun reschedule() { runCatching { UpdateWorker.schedule(ctx) } }
}

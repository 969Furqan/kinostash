package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.player.MobileData
import app.kinostash.android.server.Keeping
import app.kinostash.android.server.NodeStreamingServer
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.server.Window
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Stremio's streaming server on Windows, run with the official Node.js. */
class DesktopServer(folder: File = File(Core.platform.filesDir, "stremio-server"), free: () -> Long = { folder.apply { mkdirs() }.usableSpace }) : NodeStreamingServer(folder) {
    /** What's streamed is on the disk where there's room for it, and doesn't stay there. */
    val films = FilmsOnDisk(object : FilmsOnDisk.Local, Keeping.Torrents by torrents {
        override suspend fun start(hash: String, trackers: List<String>, window: Window?) {
            start(hash, ServerUrls.createBody(hash, trackers, share = !MobileData.saving, window = window))
            withTimeoutOrNull(1_500) { while (torrents.there()?.contains(hash) != true) delay(15) }
        }
        override suspend fun limit(bytes: Long) { ask("/settings", org.json.JSONObject().put("cacheSize", bytes)) }
    }, File(folder, "stremio-cache"), Core.appScope, free)
    override val keeping get() = films
    override fun reading(who: Any, stream: app.kinostash.android.data.StreamItem?) = films.playing(who, stream?.infoHash, stream?.trackers.orEmpty())

    override fun nodeCommand(script: File): List<String> = listOf(NodeRuntime.ensure(Core.platform.filesDir).absolutePath)

    override fun environment(env: MutableMap<String, String>) {}

    override fun killStale(pid: Int) {
        ProcessHandle.of(pid.toLong()).ifPresent { h ->
            val cmd = h.info().command().orElse("")
            if (cmd.contains("node", ignoreCase = true)) { h.destroy(); Thread.sleep(500) }
        }
    }
}

package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.server.NodeStreamingServer
import java.io.File

/** Stremio's streaming server on Windows/Linux, run with the official Node.js. */
class DesktopServer : NodeStreamingServer(File(Core.platform.filesDir, "stremio-server")) {
    override fun nodeCommand(script: File): List<String> = listOf(NodeRuntime.ensure(Core.platform.filesDir).absolutePath)

    override fun environment(env: MutableMap<String, String>) {}

    override fun killStale(pid: Int) {
        ProcessHandle.of(pid.toLong()).ifPresent { h ->
            val cmd = h.info().command().orElse("")
            if (cmd.contains("node", ignoreCase = true)) { h.destroy(); Thread.sleep(500) }
        }
    }
}

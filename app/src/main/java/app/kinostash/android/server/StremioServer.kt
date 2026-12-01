package app.kinostash.android.server

import android.content.Context
import java.io.File

/**
 * The streaming server on Android: Node is nodejs-mobile's `libnode.so`, started by a tiny launcher
 * (`libstremionode.so`, see node-launcher/) from the app's native library directory.
 */
class StremioServer(private val context: Context) : NodeStreamingServer(File(context.filesDir, "stremio-server")) {
    private val nativeDir get() = context.applicationInfo.nativeLibraryDir

    override fun nodeCommand(script: File): List<String> {
        val exe = File(nativeDir, "libstremionode.so")
        check(exe.exists()) { "Node launcher missing" }
        check(File(nativeDir, "libnode.so").exists()) { "Node runtime missing for this CPU" }
        return listOf(exe.absolutePath)
    }

    override fun environment(env: MutableMap<String, String>) {
        val tmp = File(context.cacheDir, "stremio-server-tmp").apply { mkdirs() }
        env["LD_LIBRARY_PATH"] = nativeDir
        env["HOME"] = context.filesDir.absolutePath
        env["TMPDIR"] = tmp.absolutePath
        env["TMP"] = tmp.absolutePath
    }

    override fun killStale(pid: Int) {
        val cmd = runCatching { File("/proc/$pid/cmdline").readText() }.getOrNull()
        if (cmd != null && cmd.contains("libstremionode")) {
            android.os.Process.killProcess(pid)
            Thread.sleep(500)
        }
    }

    override fun log(line: String) { android.util.Log.i("StremioServer", line) }
}

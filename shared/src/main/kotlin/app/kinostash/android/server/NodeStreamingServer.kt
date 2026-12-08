package app.kinostash.android.server

import app.kinostash.android.Core
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Runs Stremio's streaming server (`server.js`, the one the official Stremio app uses) on Node as a
 * separate process listening on 127.0.0.1:11470. `server.js` is downloaded from Stremio's own
 * download server and kept up to date by [ServerUpdater]. Each platform says how to start Node.
 */
abstract class NodeStreamingServer(private val dir: File) : StreamingServer {
    /** Command line that runs [script] with Node. May download/prepare Node first (blocking). */
    protected abstract fun nodeCommand(script: File): List<String>
    /** Extra environment for the Node process. */
    protected abstract fun environment(env: MutableMap<String, String>)
    /** Kill a server left over from a previous run, if [pid] is still one. */
    protected abstract fun killStale(pid: Int)
    protected open fun log(line: String) {}

    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    override val state: StateFlow<ServerState> = _state

    private val _pendingUpdate = MutableStateFlow<String?>(null)
    /** A newer server.js downloaded and waiting for the next start. */
    override val pendingUpdate: StateFlow<String?> = _pendingUpdate

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var process: Process? = null

    private val pidFile get() = File(dir.apply { mkdirs() }, "node.pid")
    override val logFile: File get() = File(dir, "server.log")
    private val updater by lazy { ServerUpdater(Core.platform.prefs("stremio_server_updates"), File(dir, "bin")) }

    /** Start the server if needed and wait until it answers. Throws if it can't start. */
    override suspend fun ensureRunning() {
        mutex.withLock {
            if (_state.value is ServerState.Ready && process?.isAlive == true && reachable()) return
            _state.value = ServerState.Starting
            try {
                withContext(Dispatchers.IO) { killStaleFromPidFile() }
                val order = withContext(Dispatchers.IO) { updater.launchOrder() }
                var lastError = "no server version available"
                for ((version, script) in order) {
                    val p = withContext(Dispatchers.IO) { launch(script) }
                    process = p
                    watch(p)
                    if (waitReady(p, 30_000)) {
                        // Before any torrent starts: the server reads these when it creates one.
                        withContext(Dispatchers.IO) { runCatching { applyTorrentProfile() } }
                        updater.markGood(version)
                        _state.value = ServerState.Ready(version)
                        scope.launch {
                            runCatching { updater.checkForUpdate() }
                            _pendingUpdate.value = updater.candidateVersion
                        }
                        return
                    }
                    lastError = if (p.isAlive) "server $version did not answer in time" else "server $version exited"
                    withContext(Dispatchers.IO) { stopNow(p) }
                    updater.markBad(version)
                }
                throw IllegalStateException(lastError)
            } catch (t: Throwable) {
                _state.value = ServerState.Failed(t.message ?: t.javaClass.simpleName)
                throw t
            }
        }
    }

    /** Send the chosen [app.kinostash.android.data.TorrentProfile] to the server. */
    fun applyTorrentProfile() {
        val body = org.json.JSONObject()
        Core.settings.torrentProfile.values.forEach { (k, v) -> body.put(k, v) }
        val c = URL("${ServerUrls.BASE_URL}/settings").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 3_000; c.readTimeout = 5_000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        c.inputStream.use { it.readBytes() }
        c.disconnect()
    }

    /** Torrents already started by [prewarm] (the server keeps them while they're in use). */
    private val warmed = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /** Torrents someone actually played (a speculative warm-up of these is kept). */
    private val played = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    override fun prewarm(infoHash: String?, trackers: List<String>, speculative: Boolean) {
        if (!speculative) infoHash?.lowercase()?.let { played.add(it) }
        scope.launch {
            runCatching { ensureRunning() }.onFailure { return@launch }
            val hash = infoHash?.lowercase() ?: return@launch
            if (!warmed.add(hash)) return@launch
            runCatching {
                val c = URL(ServerUrls.createUrl(hash)).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true
                c.connectTimeout = 3_000; c.readTimeout = 60_000 // answers once the torrent's metadata is in
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(ServerUrls.createBody(hash, trackers).toByteArray()) }
                c.inputStream.use { it.readBytes() }
                c.disconnect()
            }.onFailure { warmed.remove(hash) }
            if (speculative) {
                // Not played within a couple of minutes: stop it, so it doesn't use bandwidth in the background.
                kotlinx.coroutines.delay(2 * 60_000L)
                val inUse = hash in played || app.kinostash.android.downloads.OfflineDownloads.store.items.value
                    .any { it.infoHash?.lowercase() == hash && it.status.isActive }
                if (!inUse) {
                    runCatching {
                        (URL("${ServerUrls.BASE_URL}/$hash/remove").openConnection() as HttpURLConnection).run {
                            connectTimeout = 2_000; readTimeout = 5_000
                            try { inputStream.use { it.readBytes() } } finally { disconnect() }
                        }
                    }
                    warmed.remove(hash)
                    return@launch
                }
            }
            // Forget it after a while: the server drops idle torrents and would need asking again.
            kotlinx.coroutines.delay(5 * 60_000L); warmed.remove(hash)
        }
    }

    /** Stop the server (blocking up to a few seconds: call off the main thread). */
    fun stop() {
        process?.let { stopNow(it) }
        process = null
        _state.value = ServerState.Stopped
    }

    /** URL the player / downloader should read for a torrent file. */
    fun torrentUrl(infoHash: String, fileIdx: Int?, trackers: List<String>, download: Boolean = false) =
        ServerUrls.torrentUrl(infoHash, fileIdx, trackers, download)

    // --- process ---------------------------------------------------------------------------

    private fun launch(script: File): Process {
        val pb = ProcessBuilder(nodeCommand(script) + script.absolutePath).directory(dir).redirectErrorStream(true)
        pb.environment().apply {
            put("APP_PATH", dir.absolutePath) // server settings + torrent cache
            put("NO_CORS", "1")
            put("NO_HTTPS_SERVER", "1")
            put("CASTING_DISABLED", "1")
            environment(this)
        }
        logFile.delete()
        val p = pb.start()
        pidOf(p)?.let { pidFile.writeText(it.toString()) }
        scope.launch {
            runCatching {
                logFile.bufferedWriter().use { log ->
                    p.inputStream.bufferedReader().forEachLine { line ->
                        log(line)
                        if (logFile.length() < 2_000_000) { log.write(line); log.newLine(); log.flush() }
                    }
                }
            }
        }
        return p
    }

    private fun watch(p: Process) {
        scope.launch {
            runCatching { p.waitFor() }
            if (process === p) {
                process = null
                pidFile.delete()
                _state.value = ServerState.Stopped // the next ensureRunning() starts it again
            }
        }
    }

    private fun stopNow(p: Process) {
        runCatching { p.destroy() }
        if (!runCatching { p.waitFor(3, TimeUnit.SECONDS) }.getOrDefault(false)) runCatching { p.destroyForcibly() }
        pidFile.delete()
    }

    private fun killStaleFromPidFile() {
        val pid = runCatching { pidFile.readText().trim().toInt() }.getOrNull() ?: return
        runCatching { killStale(pid) }
        pidFile.delete()
    }

    private fun pidOf(p: Process): Int? = runCatching { (Process::class.java.getMethod("pid").invoke(p) as Long).toInt() }.getOrNull()
        ?: runCatching { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) }.getOrNull()

    private suspend fun waitReady(p: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!p.isAlive) return false
            if (reachable()) return true
            delay(250)
        }
        return false
    }

    private suspend fun reachable(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("$BASE_URL/settings").openConnection() as HttpURLConnection
            c.connectTimeout = 500; c.readTimeout = 1_500
            try { c.responseCode in 200..499 } finally { c.disconnect() }
        }.getOrDefault(false)
    }

    companion object {
        const val BASE_URL = ServerUrls.BASE_URL
    }
}

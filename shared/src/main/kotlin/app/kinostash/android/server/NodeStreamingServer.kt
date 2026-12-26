package app.kinostash.android.server

import app.kinostash.android.Core
import app.kinostash.android.data.AddonHttp.await
import app.kinostash.android.data.TorrentInfo
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs Stremio's streaming server (`server.js`, the one the official Stremio app uses) on Node as a
 * separate process listening on 127.0.0.1 (see [ServerUrls.base]). `server.js` is downloaded from Stremio's own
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
    @Volatile private var starts = 0
    override val run: Int? get() = starts.takeIf { _state.value is ServerState.Ready && process?.isAlive == true }

    private val pidFile get() = File(dir.apply { mkdirs() }, "node.pid")
    override val logFile: File get() = File(dir, "server.log")
    private val updater by lazy { ServerUpdater(Core.platform.prefs("stremio_server_updates"), File(dir, "bin")) }

    /** Start the server if needed and wait until it answers. Throws if it can't start. */
    override suspend fun ensureRunning() {
        mutex.withLock {
            // (Busy, it can take a moment to answer. That's no reason to cut off a film that's playing.)
            if (_state.value is ServerState.Ready && process?.isAlive == true && (reachable() || reachable(4_000))) return
            _state.value = ServerState.Starting
            try {
                withContext(Dispatchers.IO) { end(); killStaleFromPidFile() }
                val order = withContext(Dispatchers.IO) { updater.launchOrder() }
                var lastError = "no server version available"
                for ((version, script) in order) {
                    val at = AtomicReference<String?>()
                    val p = withContext(Dispatchers.IO) { launch(script, at, version) }
                    process = p
                    watch(p)
                    if (waitReady(p, at, 30_000)) {
                        // Before any torrent starts: the server reads these when it creates one.
                        warmed.clear()
                        withContext(Dispatchers.IO) { runCatching { applyTorrentProfile() }; runCatching { keeping.started() } }
                        ServerUrls.own = peer::source
                        updater.markGood(version)
                        starts++
                        _state.value = ServerState.Ready(version)
                        lookAfter()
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
        val c = URL("${ServerUrls.base}/settings").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 3_000; c.readTimeout = 5_000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        c.inputStream.use { it.readBytes() }
        c.disconnect()
    }

    // --- How each torrent is kept --------------------------------------------------------------

    /** A quick word with the server: its answer, or null. With [body] it's told something. */
    protected suspend fun ask(path: String, body: org.json.JSONObject? = null): String? = withContext(Dispatchers.IO) {
        runCatching {
            val r = okhttp3.Request.Builder().url(ServerUrls.base + path).apply { if (body != null) post(body.toString().toRequestBody("application/json".toMediaType())) }.build()
            quick.newCall(r).execute().use { it.body?.string() }
        }.getOrNull()
    }
    private val quick by lazy { okhttp3.OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build() }

    protected val torrents = object : Keeping.Torrents {
        override suspend fun there(): Set<String>? = ask("/stats.json")?.let { said -> runCatching { org.json.JSONObject(said).keys().asSequence().toSet() }.getOrNull() }
        override suspend fun remove(hash: String) { ask("/$hash/remove") }
    }
    protected open val keeping: Keeping by lazy { Keeping(torrents) }
    /** Starts a torrent. (Its answer, what's in it, comes once somebody has told it: that can take any time.) */
    protected fun start(hash: String, body: String) {
        scope.launch { runCatching { withTimeoutOrNull(3 * 60_000L) { patient.newCall(okhttp3.Request.Builder().url(ServerUrls.createUrl(hash)).post(body.toRequestBody("application/json".toMediaType())).build()).await { } } } }
    }
    override suspend fun windowFor(infoHash: String, size: Long?, download: Boolean): Window? = keeping.windowFor(infoHash.lowercase(), size, download)

    /** Has the server tell what's in its torrents. (A film it keeps on the disk it may know from the last time, and then it only has that in a file of its own.) */
    private val peer by lazy { LocalPeer(File(dir, "torrents")) { hash -> runBlocking { ask("/$hash/stats.json") }?.let { said -> runCatching { !org.json.JSONObject(said).isNull("files") }.getOrDefault(false) } == true } }
    override fun torrentFile(infoHash: String): File? =
        peer.file(infoHash) ?: File(dir, "stremio-cache/${infoHash.lowercase()}/cache").takeIf { HASH.matches(it.parentFile.name) && it.isFile }

    /** Torrents already started by [prewarm] (the server keeps them while they're in use). */
    private val warmed = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /** Torrents someone actually played (a speculative warm-up of these is kept). */
    private val played = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    override fun prewarm(infoHash: String?, trackers: List<String>, speculative: Boolean, size: Long?) {
        if (!speculative) infoHash?.lowercase()?.let { played.add(it) }
        scope.launch {
            runCatching { ensureRunning() }.onFailure { return@launch }
            val hash = infoHash?.lowercase() ?: return@launch
            if (!warmed.add(hash)) return@launch
            runCatching {
                val window = windowFor(hash, size)
                val c = URL(ServerUrls.createUrl(hash)).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true
                c.connectTimeout = 3_000; c.readTimeout = 60_000 // answers once the torrent's metadata is in
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(ServerUrls.createBody(hash, trackers, share = !app.kinostash.android.player.MobileData.saving, window = window).toByteArray()) }
                c.inputStream.use { it.readBytes() }
                c.disconnect()
            }.onFailure { warmed.remove(hash) }
            if (speculative && dropUnlessUsed(hash)) return@launch
            // Forget it after a while: the server drops idle torrents and would need asking again.
            kotlinx.coroutines.delay(5 * 60_000L); warmed.remove(hash)
        }
    }

    /** Not played within a couple of minutes: stop it, so it doesn't use bandwidth in the background. */
    private suspend fun dropUnlessUsed(hash: String): Boolean {
        delay(2 * 60_000L)
        val inUse = hash in played || app.kinostash.android.downloads.OfflineDownloads.store.items.value
            .any { it.infoHash?.lowercase() == hash && it.status.isActive }
        if (inUse) return false
        withContext(Dispatchers.IO) {
            runCatching {
                (URL("${ServerUrls.base}/$hash/remove").openConnection() as HttpURLConnection).run {
                    connectTimeout = 2_000; readTimeout = 5_000
                    try { inputStream.use { it.readBytes() } } finally { disconnect() }
                }
            }
        }
        warmed.remove(hash)
        return true
    }

    /** For questions the server answers once others on the internet did, however long that takes. */
    private val patient by lazy { okhttp3.OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
        // (Torrents nobody has never get an answer: they mustn't take the place of others.)
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 64 }).build() }

    override suspend fun look(infoHash: String, trackers: List<String>, maxMs: Long): TorrentInfo? {
        val hash = infoHash.lowercase()
        ensureRunning()
        val ask = okhttp3.Request.Builder().url(ServerUrls.createUrl(hash))
            .post(ServerUrls.createBody(hash, trackers, window = windowFor(hash)).toRequestBody("application/json".toMediaType())).build()
        try {
            return withTimeoutOrNull(maxMs) { patient.newCall(ask).await { r -> r.body?.string() } }?.let(TorrentInfo::from)
        } finally {
            if (warmed.add(hash)) scope.launch { if (!dropUnlessUsed(hash)) { delay(3 * 60_000L); warmed.remove(hash) } }
        }
    }

    // --- Is it still there? ----------------------------------------------------------------------

    /** Somebody reads from it: a film, or a torrent that's being downloaded. */
    @Volatile private var needed = false
    private val looksAfter = java.util.concurrent.atomic.AtomicBoolean()

    /** While it's needed: see [Pulse]. */
    private fun lookAfter() {
        if (looksAfter.getAndSet(true)) return
        scope.launch {
            combine(OfflineDownloads.streaming, OfflineDownloads.store.items) { plays, items ->
                plays || items.any { it.infoHash != null && it.status == DownloadStatus.DOWNLOADING }
            }.distinctUntilChanged().collectLatest {
                needed = it
                // (On its own: the downloads let go of it for that, and then it's not needed for a moment.)
                if (it) Pulse.watch(pulseMs, { _state.value !is ServerState.Ready || reachable(pulseWaitMs) }) { scope.launch { runCatching { revive() } }.join() }
            }
        }
    }
    protected open val pulseMs get() = Pulse.EVERY_MS
    protected open val pulseWaitMs get() = Pulse.WAIT_MS

    /** It runs, and doesn't answer any more. Who reads from it notices when it's stopped, and comes back. */
    private suspend fun revive() {
        if (process == null) return // (it has been stopped this very moment, and that was meant)
        // (Somebody else is at it: that's as good.)
        if (mutex.tryLock()) try { _state.value = ServerState.Stopped } finally { mutex.unlock() }
        // (The report in Settings has it: nobody notices otherwise.)
        val last = runCatching { logFile.useLines { l -> l.filter { it.isNotBlank() }.lastOrNull() } }.getOrNull()
        app.kinostash.android.data.ProblemLog.record("Streaming server", "It didn't answer any more, and was started afresh." + (last?.let { " The last thing it said: ${it.take(200)}" } ?: ""))
        DownloadEngine.current?.serverGone()
        ensureRunning()
    }

    /** Stops the one that's running, whatever it's doing. */
    private fun end() {
        val p = process ?: return
        process = null
        runCatching { p.destroyForcibly(); p.waitFor(3, TimeUnit.SECONDS) }
    }

    /** Stop the server (blocking up to a few seconds: call off the main thread). */
    fun stop() {
        // (First: it isn't missed, see [watch].)
        val p = process; process = null
        p?.let { stopNow(it) }
        _state.value = ServerState.Stopped
        ServerUrls.own = null
    }

    /** URL the player / downloader should read for a torrent file. */
    fun torrentUrl(infoHash: String, fileIdx: Int?, trackers: List<String>, download: Boolean = false) =
        ServerUrls.torrentUrl(infoHash, fileIdx, trackers, download)

    // --- process ---------------------------------------------------------------------------

    /** Start [script]. [at] is set to the address it says it's at, once it does. */
    private fun launch(script: File, at: AtomicReference<String?>, version: String): Process {
        val pb = ProcessBuilder(nodeCommand(script) + script.absolutePath).directory(dir).redirectErrorStream(true)
        pb.environment().apply {
            put("APP_PATH", dir.absolutePath) // server settings + torrent cache
            put("NO_CORS", "1")
            put("NO_HTTPS_SERVER", "1")
            put("CASTING_DISABLED", "1")
            // Before it clears up, it starts other programs to be told how much room there is ("df", or "cmd" and "wmic"): in the middle of
            // a film, again and again, and where Android translates programs (on a PC, on many Chromebooks) now and then it never gets
            // through that. This has it do without. (What else that may mean in a later version nobody knows: only for the one that's been checked.)
            if (version == ServerUpdater.BASELINE_VERSION) put("WEBOS_ENV", "1")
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
                        ADDRESS.find(line)?.let { at.compareAndSet(null, it.groupValues[1]) }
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
                val ran = _state.value is ServerState.Ready
                process = null
                pidFile.delete()
                _state.value = ServerState.Stopped // the next ensureRunning() starts it again
                // In the middle of a film or a download: right away.
                if (needed && ran) runCatching { ensureRunning() }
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

    /**
     * Wait until [p] answers where it says it is. The usual port alone proves nothing: Stremio's own
     * server may be the one there, or a program Android has put to sleep, which never answers.
     */
    private suspend fun waitReady(p: Process, at: AtomicReference<String?>, timeoutMs: Long): Boolean {
        val started = System.currentTimeMillis()
        fun waited() = System.currentTimeMillis() - started
        while (waited() < timeoutMs) {
            if (!p.isAlive) return false
            // (A later version may put it in other words: then it's looked for.)
            val address = at.get() ?: if (waited() > 5_000) withContext(Dispatchers.IO) { PORTS.map { "http://127.0.0.1:$it" }.firstOrNull(::isOurs) } else null
            if (address != null) {
                ServerUrls.base = address
                if (reachable()) return true
            }
            delay(250)
        }
        return false
    }

    /** Is it this app's server that answers at [address]? It says which folder it was given. */
    private fun isOurs(address: String): Boolean = runCatching {
        val c = URL("$address/settings").openConnection() as HttpURLConnection
        c.connectTimeout = 500; c.readTimeout = 1_500
        val said = try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
        org.json.JSONObject(said).getJSONObject("values").getString("appPath") == dir.absolutePath
    }.getOrDefault(false)

    private suspend fun reachable(waitMs: Int = 1_500): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            // (Not its settings: on Windows it starts two other programs to answer that.)
            val c = URL("${ServerUrls.base}/heartbeat").openConnection() as HttpURLConnection
            c.connectTimeout = 500; c.readTimeout = waitMs
            try { c.responseCode in 200..499 } finally { c.disconnect() }
        }.getOrDefault(false)
    }

    companion object {
        /** What it prints when it's there: "EngineFS server started at http://127.0.0.1:11470". */
        private val ADDRESS = Regex("""started at (http://127\.0\.0\.1:\d+)""")
        private val HASH = Regex("[0-9a-f]{40}")
        /** The ones it tries, in this order. */
        private val PORTS = 11470..11474
    }
}

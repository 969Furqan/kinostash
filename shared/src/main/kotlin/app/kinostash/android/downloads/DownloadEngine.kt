package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.downloads.Segments.Companion.onTheDisk
import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The downloader, shared by Android (run inside a foreground service) and desktop. Works through
 * the queue in [OfflineDownloads.store]: at most [OfflineDownloads.maxActive] at a time, pausing
 * while you stream or without an allowed network, retrying with backoff, saving subtitles.
 */
abstract class DownloadEngine {
    /** Whether downloading is allowed on the current network (Wi-Fi-only setting etc.). */
    protected abstract fun networkAllowed(): Boolean
    /** Nothing left to do. Return true to stop the engine (false: keep waiting). */
    protected abstract fun onIdle(): Boolean
    /** Progress update for the active downloads (notification, tray…). */
    protected abstract fun onActive(active: List<DownloadItem>)
    /** A download completed. */
    protected abstract fun onFinished(item: DownloadItem)

    private var loop: Job? = null
    /** [ensureRunning] was called since the loop last looked: it mustn't end without looking again. */
    private var asked = false

    /** Start working through the queue (no-op if already running). Safe from any thread. */
    @Synchronized
    fun ensureRunning() {
        current = this
        asked = true
        if (loop?.isActive != true) loop = scope.launch { runLoop() }
    }

    /** You asked for [id] again: it needn't wait for its next try, and earlier failures don't count. */
    fun tryNow(id: String) { retryAt.remove(id); failures.remove(id) }

    /** Stop [id]'s transfer and wait (briefly) for it to wind down, e.g. before deleting its files. */
    suspend fun stopAndWait(id: String) {
        stopJob(id)
        kotlinx.coroutines.withTimeoutOrNull(5_000) { alone(id) {} }
    }

    /**
     * One at a time per download: a transfer that was told to stop may still be writing its last when the next one starts, or
     * when its files are to be moved. ([jobs] doesn't know it any more by then.)
     */
    private val turns = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private suspend fun <T> alone(id: String, work: suspend () -> T): T {
        val turn = turns.getOrPut(id) { kotlinx.coroutines.sync.Mutex() }
        turn.lock()
        try { return work() } finally { turn.unlock() }
    }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, t -> System.err.println("DownloadEngine coroutine failed: $t") },
    )
    private val store get() = OfflineDownloads.store
    private val jobs = ConcurrentHashMap<String, Job>()
    private val calls = ConcurrentHashMap<String, Call>()
    /** The parallel range requests of split (multi-connection) downloads. */
    private val rangeCalls = ConcurrentHashMap<String, MutableSet<Call>>()
    /** Downloads whose host refused parallel range requests: these use one connection. */
    private val noSplit = ConcurrentHashMap.newKeySet<String>()

    /** And these only ever send the whole file. */
    private val plain = ConcurrentHashMap.newKeySet<String>()

    private class SplitRefused(msg: String) : IOException(msg)
    /** The host answered a part request with an error (busy, rate-limited…), not with the part. */
    private class PartRefused(code: Int) : IOException("HTTP $code")
    /** How many times each download's parts kept being refused even after retrying. */
    private val partRefusals = ConcurrentHashMap<String, Int>()
    private val statsJobs = ConcurrentHashMap<String, Job>()
    private val retryAt = ConcurrentHashMap<String, Long>()
    private val failures = ConcurrentHashMap<String, Int>()
    /** Downloads being restarted on purpose to find fresh peers (not a failure). */
    private val refreshing = ConcurrentHashMap.newKeySet<String>()

    // --- Watched while they come in (see [Unfinished]) -------------------------------------------

    private fun isWatched(id: String) = Unfinished.front(id) != null

    /** Somebody watches [id] from now on, and then it's worked on, wherever it is in the line, and what comes next for them first; or not any more. */
    fun watched(id: String) {
        val front = Unfinished.front(id)
        if (front != null) {
            front.most = mostAhead(id)
            tryNow(id)
            if (jobs[id]?.isActive == true) scope.launch(Dispatchers.IO) {
                if (store.get(id)?.infoHash != null && SpeedLimit.bytesPerSec > 0) boostServerSpeed(ServerUrls.base)
                Unfinished.incoming(id)?.turnThere()
            }
        }
        wake.trySend(Unit)
    }

    /** All of it, except on mobile data: there it's the next minutes, as for any other film. */
    private fun mostAhead(id: String): Long {
        val d = store.get(id) ?: return Long.MAX_VALUE
        if (d.bytesTotal <= 0 || !app.kinostash.android.player.MobileData.saving && networkAllowed()) return Long.MAX_VALUE
        val minute = (d.bytesTotal / (60 * app.kinostash.android.player.MobileData.hours(d.metaType ?: "movie", d.metaId.orEmpty()))).toLong()
        return (minute * 5).coerceAtMost(MOST_ON_MOBILE).coerceAtLeast(minute * 3 / 2)
    }

    /** Now and then: have the connections gone on somewhere else than where it's needed? */
    private fun look(id: String, front: Front, seg: Segments, coming: Unfinished.Incoming) {
        front.most = mostAhead(id)
        val from = front.at; val ahead = seg.there(from)
        front.hurry = ahead < Front.PLENTY
        if (from + ahead >= seg.total) return
        if (ahead < minOf(Front.PLENTY, front.most / 2)) coming.needs(from + ahead)
        else if (front.enough(ahead)) coming.turnThere()
    }

    /** Something has changed: [runLoop] looks at once. */
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var lastFlush = 0L
    private var lastLook = 0L
    private val mover = DownloadMover(scope) { id, move -> stopJob(id); alone(id, move) }
    /** Finished downloads that turned out to be damaged. */
    private val repairs = DownloadRepairs(scope, ::networkAllowed, { id, repair -> alone(id, repair) }, ::mendingOf, ::join, ::hangUp, ::releaseTorrent)
    internal fun repairNow(id: String) = repairs.tryNow(id)
    internal fun stopRepair(id: String) = repairs.stop(id)
    /** When each running download dropped below [SLOW_SPEED] (cleared once it speeds up). */
    private val slowSince = ConcurrentHashMap<String, Long>()
    /** Torrents already started ahead of their turn. */
    private val warmed = ConcurrentHashMap.newKeySet<String>()

    /** Links whose server wants certain headers, and those. */
    private val toTell = ConcurrentHashMap<okhttp3.HttpUrl, Map<String, String>>()

    private val http = OkHttpClient.Builder()
        .addInterceptor { c -> c.proceed(c.request().let { r -> toTell[r.url]?.let { h -> r.newBuilder().apply { h.forEach { (k, v) -> header(k, v) } }.build() } ?: r }) }
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS) // the server may wait a while for torrent pieces
        .retryOnConnectionFailure(true)
        .build()
    /** For a quick word with the streaming server on this device. */
    private val local = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    // --- Server speed caps --------------------------------------------------------------------
    // Stremio's server caps torrent speed by default (soft ~1.6 MB/s, hard ~2.5 MB/s) and keeps
    // about 55 peer connections per torrent: plenty for watching, but it limits downloads. While
    // downloads run we raise both and put the previous values back afterwards. These apply to
    // torrents the server starts after the change.

    /** Where they were raised, and which of the server's starts that was: started again, it has its usual ones. */
    private class Raised(val base: String, val run: Int?, val cap: Long)
    private var raised: Raised? = null

    @Synchronized private fun boostServerSpeed(base: String) {
        val run = Core.server.run
        // With a speed limit set, the server keeps to it too (rather than racing ahead of what we read). Not while somebody watches one of them.
        val cap = SpeedLimit.bytesPerSec.takeIf { it > 0 && !Unfinished.any } ?: BOOST_SPEED
        if (raised?.run == run && raised?.cap == cap) return
        runCatching {
            postSettings(base, org.json.JSONObject().apply {
                put("btDownloadSpeedSoftLimit", cap)
                put("btDownloadSpeedHardLimit", cap)
                put("btMaxConnections", BOOST_CONNECTIONS)
            })
            raised = Raised(base, run, cap)
        }.onFailure { System.err.println("DownloadEngine: couldn't raise server speed caps ${it}") }
    }

    @Synchronized private fun restoreServerSpeed() {
        val was = raised ?: return
        raised = null
        if (was.run != Core.server.run) return
        runCatching {
            val usual = Core.settings.torrentProfile.values
            postSettings(was.base, org.json.JSONObject().apply { for (k in SPEED_KEYS) usual[k]?.let { put(k, it) } })
        }.onFailure { System.err.println("DownloadEngine: couldn't restore server speed caps ${it}") }
    }

    private fun postSettings(base: String, body: org.json.JSONObject) {
        val req = Request.Builder().url("$base/settings")
            .post(body.toString().toRequestBody("application/json".toMediaTypeOrNull()))
            .build()
        local.newCall(req).execute().close()
    }

    /**
     * Stop working for now: transfers stop where they are and go back in line. [ensureRunning]
     * carries on from there. Returns once they've let go of their files (or after a few seconds).
     */
    suspend fun standDown() {
        val l = synchronized(this) { loop.also { loop = null } }
        l?.cancel(); l?.join() // no new transfer starts from here on
        mover.standDown(); repairs.standDown()
        val running = jobs.values.toList()
        val torrents = jobs.keys.mapNotNull { store.get(it)?.infoHash }.toSet()
        jobs.keys.forEach { stopJob(it) }
        kotlinx.coroutines.withTimeoutOrNull(5_000) { running.forEach { it.join() } }
        store.items.value.filter { it.status == DownloadStatus.DOWNLOADING }.forEach { item ->
            store.update(item.id, persist = false) { if (it.status == DownloadStatus.DOWNLOADING) it.copy(status = DownloadStatus.QUEUED, speed = 0) else it }
        }
        store.flush(force = true)
        // Before anyone carries on: the streaming server goes back to its own speeds, and needn't stay
        // connected to the torrents' peers (what's downloaded is kept).
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            restoreServerSpeed()
            if (!OfflineDownloads.streaming.value) torrents.forEach { h ->
                runCatching { local.newCall(Request.Builder().url("${ServerUrls.base}/$h/remove").build()).execute().close() }
            }
        }
    }

    private suspend fun runLoop() {
        while (scope.isActive) {
            synchronized(this) { asked = false }
            runCatching { schedule() }.onFailure { System.err.println("DownloadEngine: download schedule failed ${it}") }
            val now = System.currentTimeMillis()
            if (now - lastFlush > 5_000) { store.flush(); lastFlush = now }

            val moving = mover.goOn() or repairs.goOn()
            if (now - lastLook > 5_000) { lastLook = now; scope.launch(Dispatchers.IO) { OfflineDownloads.lookForPlaces() } }

            val active = store.items.value.filter { it.status.isActive }
            if (active.isEmpty() && !moving && jobs.values.none { it.isActive }) {
                store.flush(force = true)
                restoreServerSpeed()
                // Leave only if nothing was added meanwhile; a kick from now on starts a new loop.
                if (onIdle()) synchronized(this) {
                    if (!asked && store.items.value.none { it.hasWork }) { loop = null; return }
                }
            } else {
                onActive(active)
            }
            kotlinx.coroutines.withTimeoutOrNull(1_000) { wake.receive() }
        }
    }

    private fun stopJob(id: String) {
        jobs.remove(id)?.cancel() // first, so the transfer knows it was stopped rather than cut off
        repairs.stop(id)
        statsJobs.remove(id)?.cancel()
        calls.remove(id)?.let { runCatching { it.cancel() } }
        hangUp(id)
    }

    private fun hangUp(id: String) { rangeCalls.remove(id)?.forEach { runCatching { it.cancel() } } }

    /** It waits, and says what for. */
    private fun hold(item: DownloadItem, note: String) {
        stopJob(item.id)
        if (item.status != DownloadStatus.QUEUED || item.error != note) store.update(item.id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, error = note) }
    }

    /**
     * Who lacks room, and how much. It's given out in the order of the line: what those before still need isn't free any more, so that
     * one gets finished instead of all of them stopping halfway. Ones that are running only stop when hardly anything is left.
     */
    private fun shortOfRoom(active: List<DownloadItem>, running: (DownloadItem) -> Boolean): Map<String, Long> {
        val free = HashMap<String?, Long>(); val left = HashMap<String?, Long>(); val short = HashMap<String, Long>()
        fun takes(d: DownloadItem) = OfflineDownloads.itemDir(d.id).let { Segments.takes(File(it, "download.part"), File(it, "download.segments")) }
        fun needs(d: DownloadItem) = if (d.bytesTotal > 0) (d.bytesTotal - maxOf(d.bytesDone, takes(d))).coerceAtLeast(0) else 0
        val (going, waiting) = active.partition(running)
        going.forEach { d ->
            val now = free.getOrPut(d.folder) { AutoClean.freeBytes(d) }
            left[d.folder] = (left[d.folder] ?: now) - needs(d)
            if (StorageGuard.mustStop(now)) short[d.id] = StorageGuard.RESERVE
        }
        waiting.sortedBy { it.addedAt }.forEach { d ->
            val now = left[d.folder] ?: free.getOrPut(d.folder) { AutoClean.freeBytes(d) }
            val missing = StorageGuard.shortfall(d, now, takes(d))
            if (missing != null) short[d.id] = missing else left[d.folder] = now - needs(d)
        }
        return short
    }

    /** Now that its size is known: is there room for all of it? (If not, [schedule] says so, and it waits: better than a full disk halfway.) */
    private fun fits(id: String): Boolean =
        id !in shortOfRoom(store.items.value.filter { d -> d.id == id || d.status.isActive && jobs[d.id]?.isActive == true }) { it.id != id }

    private var lastSpaceToast = 0L
    /** What each one that waits for room was said to lack. */
    private val lacked = HashMap<String, Long>()

    private fun schedule() {
        val items = store.items.value
        // Stop transfers for anything paused, finished or deleted.
        jobs.keys.forEach { id ->
            val item = items.find { it.id == id }
            if (item == null || !item.status.isActive) stopJob(id)
        }

        val netOk = networkAllowed()
        val streaming = OfflineDownloads.streaming.value
        val active = items.filter { it.status.isActive }.sortedBy { it.addedAt }
        val now = System.currentTimeMillis()
        val running = active.filter { it.status == DownloadStatus.DOWNLOADING && jobs[it.id]?.isActive == true }
        slowSince.keys.retainAll(running.map { it.id }.toSet())
        running.forEach { if (it.speed >= SLOW_SPEED) slowSince.remove(it.id) else slowSince.putIfAbsent(it.id, now) }
        val slots = Slots.count(OfflineDownloads.maxActive.value, slowSince.values, now)
        val powerOk = !Core.settings.downloadWhileCharging || Core.platform.isCharging()
        val hoursOk = DownloadWindow.open()
        val startNow = OfflineDownloads.startNowIds.value.let { ids -> ids.filterTo(HashSet()) { id -> active.any { it.id == id } } }
            .also { if (it.size != OfflineDownloads.startNowIds.value.size) OfflineDownloads.startNowIds.value = it }
        val short = shortOfRoom(active.filter { it.moveTo == null && !OfflineDownloads.isAway(it) }) { jobs[it.id]?.isActive == true }
        // Waiting out a retry delay isn't using a slot: the next in line goes meanwhile. Nor is waiting for room, for its card, or to be moved.
        fun waits(d: DownloadItem) = (retryAt[d.id] ?: 0L) > now || d.id in short || d.moveTo != null || OfflineDownloads.isAway(d)
        val slotIndex = active.filter { jobs[it.id]?.isActive == true || !waits(it) }
            .withIndex().associate { (i, it) -> it.id to i }
        active.forEach { item ->
            val index = slotIndex[item.id] ?: Int.MAX_VALUE
            val isRunning = jobs[item.id]?.isActive == true
            val missing = short[item.id]
            val seen = isWatched(item.id)
            when {
                item.moveTo != null -> hold(item, MOVING_NOTE)
                OfflineDownloads.isAway(item) -> hold(item, AWAY_NOTE)
                // Not enough room: wait (no failed retries), carry on by itself once space is freed.
                (seen || !streaming && netOk) && missing != null -> {
                    stopJob(item.id)
                    // (While another one runs it's a little more or less every second: that's no news.)
                    val said = lacked[item.id]?.takeIf { kotlin.math.abs(it - missing) < 5L * 1024 * 1024 + it / 50 && StorageGuard.isNote(item.error) } ?: missing.also { lacked[item.id] = it }
                    val note = StorageGuard.note(said)
                    if (item.status != DownloadStatus.QUEUED || item.error != note) {
                        if (!StorageGuard.isNote(item.error) && now - lastSpaceToast > 10 * 60_000L) { // once, not per download
                            lastSpaceToast = now
                            Core.platform.toast("Not enough free space to download \"${item.title}\". Free up ${formatBytes(missing)} and it carries on.", long = true)
                        }
                        store.update(item.id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, error = note) }
                    }
                }
                // Somebody watches it: whatever the others wait for, it goes on.
                seen -> if (!reachable(item)) hold(item, OFFLINE_NOTE) else if (!isRunning && (retryAt[item.id] ?: 0L) <= now) begin(item)
                // Give the video being watched all the bandwidth; resume when the player closes.
                streaming -> hold(item, STREAMING_NOTE)
                !netOk -> {
                    stopJob(item.id)
                    if (item.status != DownloadStatus.WAITING_FOR_WIFI) {
                        store.update(item.id, persist = false) { it.copy(status = DownloadStatus.WAITING_FOR_WIFI, speed = 0) }
                    }
                }
                // "Only while charging" and not plugged in: wait, carry on when it's plugged in.
                !powerOk && item.id !in startNow -> hold(item, CHARGING_NOTE)
                // Outside the download hours: wait, start by itself when they begin.
                !hoursOk && item.id !in startNow -> hold(item, WINDOW_NOTE)
                // Waiting before trying again: keep its note, don't hold a slot.
                !isRunning && (retryAt[item.id] ?: 0L) > now -> Unit
                // Over the limit: wait (one already running is left to finish, no stop-start churn).
                index >= slots && jobs[item.id]?.isActive != true -> {
                    stopJob(item.id)
                    // (What it was waiting for before is over: now it's only its turn.)
                    val over = item.error in WAITS || StorageGuard.isNote(item.error)
                    if (item.status != DownloadStatus.QUEUED || over) {
                        store.update(item.id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, error = if (over) null else it.error) }
                    }
                }
                jobs[item.id]?.isActive == true -> Unit
                (retryAt[item.id] ?: 0L) > System.currentTimeMillis() -> Unit
                else -> begin(item)
            }
        }
        // The next torrent in line finds its peers now, so it starts at speed when its turn comes.
        if (netOk && powerOk && hoursOk && !streaming) active.drop(slots).firstOrNull { it.infoHash != null && it.moveTo == null && !OfflineDownloads.isAway(it) }?.let { next ->
            val hash = next.infoHash!!
            if (warmed.add(hash)) scope.launch(Dispatchers.IO) {
                runCatching { Core.server.ensureRunning() }.onSuccess { startTorrent(next, hash) }
            }
        }
    }

    /** How a transfer is doing. (It may have been paused this very moment: then it stays that.) */
    private fun going(id: String, now: (DownloadItem) -> DownloadItem) = store.update(id, persist = false) { if (it.status.isActive) now(it) else it }

    /** Whether anything of it can come in at the moment. (From your own network it can without internet.) */
    private fun reachable(item: DownloadItem) = Core.platform.isOnline() || item.infoHash == null && app.kinostash.android.data.Connectivity.onOwnNetwork(item.sourceUrl)

    private fun begin(item: DownloadItem) {
        val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) { alone(item.id) { download(item.id) } }
        jobs[item.id] = job
        job.start()
    }

    private suspend fun resolveUrl(item: DownloadItem): String {
        if (!item.sourceUrl.startsWith(ServerUrls.BASE_URL)) {
            item.sourceUrl.toHttpUrlOrNull()?.let { if (item.headers.isEmpty()) toTell.remove(it) else toTell[it] = item.headers }
            return item.sourceUrl
        }
        // Torrent: make sure Stremio's streaming server is up, then read the whole file from it.
        Core.server.ensureRunning()
        boostServerSpeed(ServerUrls.base)
        val hash = item.infoHash ?: throw IOException("missing info hash")
        startTorrent(item, hash)
        return ServerUrls.torrentUrl(hash, item.fileIdx, item.trackers, download = true)
    }

    private suspend fun download(id: String) {
        val me = kotlin.coroutines.coroutineContext[Job]
        /** A newer transfer of the same download has taken over (pause and resume in quick succession). */
        fun superseded() = jobs[id].let { it != null && it !== me }
        // Where new ones go now is where this one stays.
        if (store.get(id)?.folder == null) store.update(id) { it.copy(folder = OfflineDownloads.rootDir().path) }
        val start = store.get(id) ?: return
        val place = Place.of(File(start.folder ?: return))
        val dir = OfflineDownloads.itemDir(id).apply { mkdirs() }
        val part = File(dir, "download.part")
        val segFile = File(dir, "download.segments")
        var myCall: Call? = null
        var myStats: Job? = null
        try {
            store.update(id) { it.copy(status = DownloadStatus.DOWNLOADING, error = null, mending = null) }
            // Default-language subtitles go along with the video, for offline playback.
            scope.launch(Dispatchers.IO) { runCatching { OfflineSubtitles.fetch(start) } }
            val url = resolveUrl(start)
            start.infoHash?.let { hash ->
                statsJobs.remove(id)?.cancel()
                myStats = scope.launch(Dispatchers.IO) { pollTorrentStats(id, url, hash) }
                statsJobs[id] = myStats!!
            }
            if (place.card && !segFile.exists() && id !in plain) {
                val total = probeRanges(url)
                if (total != null && total > place.mostPerFile) return tooBigFor(place, id, total)
                // (A torrent over one connection: the streaming server looks ahead by itself, and small pieces kept it from that.
                // From slow sharers it got 140 KB/s with them, and 360 without.)
                if (total != null && total >= Segments.MIN_SIZE) return downloadInOrder(id, url, part, total, several = start.infoHash == null && id !in noSplit)
            }
            // Several connections at once when the source allows it (big files only). For a torrent this
            // means reading four parts of the file at once, so the streaming server fetches pieces for all
            // four from different peers instead of crawling from start to end near one spot.
            if (id !in noSplit && (segFile.exists() || !place.card && (!part.exists() || part.length() == 0L))) {
                // (A probe that fails to get an answer throws: retried later, keeping what's downloaded.)
                val total = probeRanges(url)
                if (total != null && total >= Segments.MIN_SIZE) {
                    downloadSplit(id, url, part, segFile, total)
                    return
                }
                // Can't split (any more): a half-done split file is useless to a single stream.
                if (segFile.exists()) { segFile.delete(); part.delete() }
            }
            Unfinished.cannot(id, forGood = true) // (from start to end over one connection: a player needs other places in it, too)
            var done = if (part.exists()) part.length() else 0L
            // (Up to its last byte, for a torrent: asked for "the rest", the streaming server on a computer gets all of the film at once, and keeps it.)
            val last = if (start.infoHash != null) runCatching { probeRanges(url) }.getOrNull()?.let { "${it - 1}" }.orEmpty() else ""
            val req = Request.Builder().url(url).header("Range", "bytes=$done-$last").build()
            val call = http.newCall(req)
            calls[id] = call
            myCall = call
            call.execute().use { resp ->
                if (resp.code == 416 && done > 0) { // we already have everything
                    finish(id, part, done, resp.header("Content-Type"))
                    return
                }
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("Empty response")
                val append = resp.code == 206 && done > 0
                if (!append) done = 0 // server ignored the range: start over
                val total = when {
                    resp.code == 206 -> resp.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: (done + body.contentLength())
                    else -> body.contentLength()
                }
                if (total > place.mostPerFile) return tooBigFor(place, id, total)
                store.update(id) { it.copy(bytesTotal = if (total > 0) total else it.bytesTotal, bytesDone = done) }
                if (!fits(id)) return

                val buf = ByteArray(256 * 1024)
                var lastTick = System.currentTimeMillis()
                var bytesSinceTick = 0L
                FileOutputStream(part, append).use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            SpeedLimit.take(n)
                            out.write(buf, 0, n)
                            done += n
                            bytesSinceTick += n
                            val now = System.currentTimeMillis()
                            if (now - lastTick >= 1_000) {
                                val speed = smoothSpeed(store.get(id)?.speed ?: 0, bytesSinceTick * 1000 / (now - lastTick))
                                lastTick = now; bytesSinceTick = 0
                                failures.remove(id) // making progress
                                going(id) { it.copy(bytesDone = done, speed = speed, status = DownloadStatus.DOWNLOADING, error = null) }
                                if (store.get(id)?.status?.isActive != true) return // paused / deleted
                            }
                        }
                    }
                }
                if (total > 0 && done < total) throw IOException("Connection ended early (${done}/${total})")
                finish(id, part, done, resp.header("Content-Type"))
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (superseded()) return // the newer transfer owns the item now
            val current = store.get(id) ?: return
            if (!current.status.isActive) { // cancelled because it was paused
                store.update(id) { it.copy(bytesDone = Segments.progressOf(part, segFile), speed = 0) }
                return
            }
            // Stopped on purpose (you're streaming, Wi-Fi went, unplugged, out of hours…): not a failure, no retry backoff.
            if (me?.isCancelled == true || OfflineDownloads.streaming.value || !networkAllowed()) {
                if (isWatched(id)) retryAt[id] = System.currentTimeMillis() + 1_500 // (somebody waits for it)
                store.update(id, persist = false) { it.copy(bytesDone = Segments.progressOf(part, segFile), speed = 0) }
                return
            }
            if (refreshing.remove(id)) { // fresh peer search: straight back in line, keeping what we have
                store.update(id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = Segments.progressOf(part, segFile), error = REFRESH_NOTE) }
                return
            }
            if (StorageGuard.isTooBig(t)) return tooBigFor(place, id, maxOf(current.bytesTotal, Place.FAT32_MOST + 1)) // (it didn't say so before)
            if (StorageGuard.isDiskFull(t)) { // disk filled up: wait for space rather than counting a failure
                store.update(id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = Segments.progressOf(part, segFile), error = StorageGuard.note(StorageGuard.RESERVE)) }
                return
            }
            if (t is SplitRefused) { // not a failure: go again right away, over one connection
                store.update(id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = Segments.progressOf(part, segFile)) }
                return
            }
            // A torrent waiting a long time for its next piece isn't broken, just slow: try again soon,
            // without counting it towards giving up (the stats poller swaps or refreshes dead ones).
            if (current.infoHash != null && (t is java.net.SocketTimeoutException || t.cause is java.net.SocketTimeoutException)) {
                retryAt[id] = System.currentTimeMillis() + 5_000L
                store.update(id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = Segments.progressOf(part, segFile), error = REFRESH_NOTE) }
                return
            }
            // Its card was pulled out, or the drive unplugged: that's no failure either.
            if (!Core.platform.isThere(place.dir)) {
                OfflineDownloads.lookForPlaces()
                store.update(id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, error = AWAY_NOTE) }
                return
            }
            // The device went offline (the network check can lag behind): wait, don't count it.
            if (!Core.platform.isOnline()) {
                retryAt[id] = System.currentTimeMillis() + 15_000L
                store.update(id, persist = false) { it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = Segments.progressOf(part, segFile), error = OFFLINE_NOTE) }
                return
            }
            // A dead link or an error page won't get better: give up on this copy sooner.
            val permanent = DownloadCheck.isPermanent(t.message)
            val count = (failures[id] ?: 0) + if (permanent) 3 else 1
            failures[id] = count
            System.err.println("DownloadEngine: download $id failed (attempt $count): $t")
            if (count >= 8) {
                val reason = t.message ?: t.javaClass.simpleName
                val d = store.items.value.find { it.id == id }
                app.kinostash.android.data.ProblemLog.record(
                    "Download", "Gave up after $count attempts: ${d?.title ?: id} (${if (d?.infoHash != null) "torrent" else "link"}) · $reason", t,
                )
                failures.remove(id)
                fun giveUp() = store.update(id) { it.copy(status = DownloadStatus.FAILED, speed = 0, error = reason) }
                // Another copy of the same episode or movie takes its place when there is one.
                val replacing = d != null && FasterCopy.replaceFailed(d, reason.replaceFirstChar { it.lowercase() }) { giveUp() }
                if (replacing) {
                    retryAt[id] = System.currentTimeMillis() + 10 * 60_000L
                    store.update(id) { it.copy(status = DownloadStatus.QUEUED, speed = 0, error = REPLACING_NOTE) }
                } else giveUp()
            } else {
                retryAt[id] = System.currentTimeMillis() + 10_000L * count
                store.update(id) {
                    it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = Segments.progressOf(part, segFile), error = "Retrying… (${t.message?.takeIf { m -> m != "Canceled" } ?: "connection problem"})")
                }
            }
        } finally {
            // Only this transfer's own entries: a newer one for the same download may be running.
            myCall?.let { calls.remove(id, it) }
            myStats?.let { statsJobs.remove(id, it); it.cancel() }
            if (me != null) jobs.remove(id, me)
            if (!superseded()) {
                refreshing.remove(id)
                rangeCalls.remove(id)
                store.update(id, persist = false) { it.copy(peers = -1, torrentSpeed = 0) }
            }
        }
    }

    /**
     * The file's size if the host serves byte ranges (needed to split it); null when it answered
     * without them. Throws when there's no proper answer (timeout, server error): that says nothing
     * about ranges, so a half-done split download must not be thrown away over it.
     */
    private fun probeRanges(url: String): Long? =
        http.newCall(Request.Builder().url(url).header("Range", "bytes=0-0").build()).execute().use { r ->
            when {
                r.code == 206 -> r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.takeIf { it > 0 }
                r.code == 200 -> null
                else -> throw IOException("HTTP ${r.code}")
            }
        }

    /** Download [total] bytes over [Segments.CONNECTIONS] connections, resuming saved progress. */
    private suspend fun downloadSplit(id: String, url: String, part: File, segFile: File, total: Long) {
        val before = Segments.load(segFile, total)?.takeIf { part.exists() }
        store.update(id) { it.copy(bytesTotal = total, bytesDone = before?.doneBytes ?: 0) }
        if (!fits(id)) return
        val seg = before ?: run { part.delete(); Segments.plan(total, holes = Segments.createWithHoles(part)).also { it.save(segFile) } }
        var contentType: String? = null
        val torrent = store.get(id)?.infoHash != null
        val mine = java.util.Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
        rangeCalls[id] = mine
        // Calls that were ended to have their connection go where somebody watches.
        val turned = java.util.Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
        fun turn() = mine.forEach { turned += it; runCatching { it.cancel() } }
        val coming = Unfinished.Incoming(part, seg, ::turn)
        var check: Mending? = null
        // A part refused even after retrying (busy, rate-limited…): counted once per go, below.
        val refusedThisTime = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            java.io.RandomAccessFile(part, "rw").use { raf ->
                if (raf.length() != total) raf.setLength(total)
                Unfinished.begins(id, coming)
                val channel = raf.channel

                /** What's missing in [range]. A dropped connection goes on where it got to a few times, instead of stopping every other one with it. */
                suspend fun fetch(range: Segments.Range, first: Boolean) {
                    var attempt = 0
                    while (!range.complete) {
                        val call = http.newCall(Request.Builder().url(url).header("Range", "bytes=${range.next}-${range.end}").build())
                        mine += call
                        try {
                            call.execute().use { resp ->
                                // A whole file back (200): the host ignores ranges, so one connection it is. Any
                                // other error (busy, rate-limited, a hiccup) is retried like a dropped connection.
                                if (resp.code == 200) throw SplitRefused("The host sent the whole file for a part of it")
                                if (resp.code != 206) throw PartRefused(resp.code)
                                contentType = contentType ?: resp.header("Content-Type")
                                val input = resp.body?.byteStream() ?: throw IOException("Empty response")
                                val buf = ByteArray(128 * 1024)
                                while (!range.complete) {
                                    val n = input.read(buf, 0, minOf(buf.size.toLong(), range.size - range.done).coerceAtLeast(1).toInt())
                                    if (n < 0) throw IOException("Connection ended early")
                                    if (Unfinished.front(id)?.hurry != true) SpeedLimit.take(n)
                                    // The range's end may have moved (another connection took its back half): keep only what's still ours.
                                    synchronized(range) {
                                        val keep = minOf(n.toLong(), range.size - range.done).toInt()
                                        if (keep > 0) {
                                            val bb = java.nio.ByteBuffer.wrap(buf, 0, keep)
                                            var pos = range.next
                                            while (bb.hasRemaining()) pos += channel.write(bb, pos)
                                            range.done += keep
                                        }
                                    }
                                }
                            }
                        } catch (e: IOException) {
                            if (turned.remove(call)) return
                            if (e is SplitRefused || call.isCanceled() || store.get(id)?.status?.isActive != true) throw e
                            // (Too many connections for this host: the first one will do for somebody who watches.)
                            val front = Unfinished.front(id)
                            if (e is PartRefused && front != null) { front.alone = true; if (!first) return }
                            if (++attempt > PART_RETRIES) {
                                // Refused again and again, on a second go too: this host won't serve parts
                                // at all, so one connection it is. A first time, it may just be busy: the
                                // download tries again later, keeping what it has.
                                if (e is PartRefused) refusedThisTime.set(true)
                                throw e
                            }
                            delay((if (front != null) 250L else 1_000L) * attempt)
                        } finally { mine -= call; turned -= call }
                    }
                }

                kotlinx.coroutines.coroutineScope {
                    val compares = if (torrent) launch(Dispatchers.IO) { beside(id) {
                        check = mending(id, part, total, seg.right) { !seg.complete }
                        check?.alongside(all = { seg.complete }, may = { Unfinished.front(id)?.hurry != true }, there = { from, to -> seg.there(from) > to - from })
                    } } else null
                    val workers = List(Segments.CONNECTIONS) { n ->
                        launch(Dispatchers.IO) {
                          try {
                            // Its end first: that's where many files say what's where in them, and without that nothing of them can be played yet.
                            if (n == 0 && !isWatched(id) && seg.there(total - TAIL) == 0L) seg.nextFrom(total - TAIL, TAIL)?.let { r -> try { fetch(r, true) } finally { seg.leave(r) } }
                            var block = BLOCK
                            while (store.get(id)?.status?.isActive == true && !seg.complete) {
                                val front = Unfinished.front(id)
                                // From start to end, one block after the other: so what's there can be watched without the rest. When they're
                                // all taken, a connection helps with the slowest one, until none is worth splitting. (Then it waits, and doesn't
                                // leave: somebody may open the film in these last moments, and for them it's mostly the first one that works.)
                                val r = if (front != null) front.next(seg, n, torrent) else seg.nextFrom(0, block) ?: seg.next()
                                if (r == null) { delay(if (n == 0) 50 else 150); continue }
                                val had = r.done; val t = System.nanoTime()
                                try { fetch(r, n == 0) } finally { seg.leave(r) }
                                // (Big enough to be busy with one for a while, as a host needn't be asked every other second; but only a small part of the file.)
                                block = ((r.done - had) * BLOCK_SECONDS * 1_000_000_000L / maxOf(1, System.nanoTime() - t)).coerceIn(BLOCK, (total / 32).coerceIn(BLOCK, 8 * BLOCK))
                            }
                          } catch (t: Throwable) {
                            // Stop the other connections too (their blocking reads ignore coroutine cancellation).
                            mine.forEach { runCatching { it.cancel() } }
                            throw t
                          }
                        }
                    }
                    // Progress once a second; progress saved every few seconds; stop when paused.
                    val ticker = launch {
                        var last = seg.doneBytes; var lastAt = System.currentTimeMillis(); var saved = lastAt
                        while (true) {
                            delay(1_000)
                            val now = System.currentTimeMillis(); val d = seg.doneBytes
                            if (d > last) failures.remove(id) // only real progress clears the failure count
                            going(id) { it.copy(bytesDone = d, speed = smoothSpeed(it.speed, (d - last) * 1000 / maxOf(1, now - lastAt)), status = DownloadStatus.DOWNLOADING, error = null, mending = check?.takeIf { seg.complete }?.now()) }
                            last = d; lastAt = now
                            if (now - saved > SAVE_MS) { seg.save(segFile, part); saved = now }
                            Unfinished.front(id)?.let { look(id, it, seg, coming) }
                            if (store.get(id)?.status?.isActive != true) { mine.forEach { runCatching { it.cancel() } }; return@launch }
                        }
                    }
                    try { workers.forEach { it.join() }; compares?.join() } finally { ticker.cancel() }
                    // A worker that failed already cancelled this scope; join() doesn't rethrow, so check.
                    workers.firstOrNull { it.isCancelled }?.let { if (!seg.complete) throw IOException("A part of the download failed") }
                }
            }
        } catch (t: SplitRefused) {
            // The host won't serve parts in parallel: start again over a single connection.
            noSplit += id
            segFile.delete(); part.delete()
            throw t
        } catch (t: IOException) {
            // Parts refused on two goes in a row: this host won't serve them, so one connection it is.
            // Once, it may just have been busy: try again later, keeping what's downloaded.
            if (refusedThisTime.get() && partRefusals.merge(id, 1, Int::plus)!! >= 2) {
                partRefusals.remove(id)
                noSplit += id
                segFile.delete(); part.delete()
                throw SplitRefused("The host keeps refusing parts of the file")
            }
            throw t
        } finally {
            if (segFile.exists() || part.exists()) seg.save(segFile, part)
        }
        if (!seg.complete) throw IOException("Connection ended early (${seg.doneBytes}/$total)")
        partRefusals.remove(id)
        finish(id, part, total, contentType, check)
    }

    // --- Is what came in right? -----------------------------------------------------------------

    /**
     * Compares a torrent's download with the checksums that came with it (see [Mending]); null when they aren't known. The streaming server
     * has them as soon as it knows what's in the torrent ([wait] for that, given for how long already), and they stay with the download.
     */
    private suspend fun mending(id: String, file: File, size: Long, right: java.util.BitSet, wait: (ms: Long) -> Boolean): Mending? {
        val item = store.get(id) ?: return null; val hash = item.infoHash ?: return null
        val kept = File(OfflineDownloads.itemDir(id), CHECKSUMS)
        val from = System.nanoTime(); var sums = Checksums.read(kept)
        while (sums == null) {
            Core.server.torrentFile(hash)?.let { at -> sums = Checksums.read(at)?.also { runCatching { at.copyTo(kept, overwrite = true) } } }
            if (sums != null) break
            if (!wait((System.nanoTime() - from) / 1_000_000)) return null
            delay(300)
        }
        val index = sums!!.which(item.fileIdx, size) ?: return null
        return Mending(sums!!, index, file, File(OfflineDownloads.itemDir(id), "download.again"), right) { i, a, b, each -> again(id, ServerUrls.torrentUrl(hash, i, item.trackers, download = true), a, b, each) }
    }

    /** What's at [url] from [from] up to and including [to], once more. A dropped connection goes on where it was, a few times. */
    private suspend fun again(id: String, url: String, from: Long, to: Long, each: (ByteArray, Int) -> Unit) {
        val calls = rangeCalls.getOrPut(id) { java.util.Collections.newSetFromMap(ConcurrentHashMap()) }
        var at = from; var attempt = 0; val b = ByteArray(64 * 1024)
        while (at <= to) {
            val call = http.newCall(Request.Builder().url(url).header("Range", "bytes=$at-$to").build())
            calls += call
            try {
                call.execute().use { r ->
                    if (r.code != 206) throw PartRefused(r.code)
                    val input = r.body?.byteStream() ?: throw IOException("Empty response")
                    while (at <= to) { val n = input.read(b, 0, minOf(b.size.toLong(), to - at + 1).toInt()); if (n < 0) throw IOException("Connection ended early"); SpeedLimit.take(n); each(b, n); at += n }
                }
            } catch (e: IOException) {
                if (call.isCanceled() || ++attempt > PART_RETRIES) throw e
                delay(1_000L * attempt)
            } finally { calls -= call }
        }
    }

    /** Whatever goes wrong with comparing, the download itself goes on. */
    private suspend fun beside(id: String, compare: suspend () -> Unit) = try { compare() } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        System.err.println("DownloadEngine: couldn't compare $id: $e")
    }

    /** How often putting one right was given up at its end. */
    private val mendTries = ConcurrentHashMap<String, Int>()

    /** The same for one that has been finished. If its checksums aren't with it, somebody who shares it has to tell them first. */
    private suspend fun mendingOf(item: DownloadItem, file: File, right: java.util.BitSet): Mending? {
        mendTries.remove(item.id)
        val kept = File(OfflineDownloads.itemDir(item.id), CHECKSUMS)
        if (Checksums.read(kept) == null) { kept.delete(); join(item) }
        return mending(item.id, file, file.length(), right) { it < checksumsMs }
    }

    /** Gets the torrent of a finished download going (again). */
    private suspend fun join(item: DownloadItem) {
        Core.server.ensureRunning()
        boostServerSpeed(ServerUrls.base)
        startTorrent(item, item.infoHash ?: return)
    }

    /**
     * Start the torrent with a wide peer search (more peers than for streaming) before reading it,
     * so the download begins with as many sources as the swarm offers. Best effort.
     */
    private suspend fun startTorrent(item: DownloadItem, hash: String) {
        runCatching {
            val window = Core.server.windowFor(hash, item.bytesTotal.takeIf { it > 0 } ?: DownloadStatusText.size(item), download = true)
            val req = Request.Builder().url(ServerUrls.createUrl(hash))
                .post(ServerUrls.createBody(hash, item.trackers, minPeers = 80, maxPeers = 400, window = window).toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build().newCall(req).execute().close()
        }.onFailure { System.err.println("DownloadEngine: couldn't start torrent $hash early: $it") }
    }

    /**
     * Crawling with few peers: drop the torrent on the server and queue the download again. It
     * starts over with a wide peer search (see [resolveUrl]) and resumes from the bytes it has.
     */
    private fun refreshPeers(id: String, base: String, hash: String) {
        System.err.println("DownloadEngine: $id crawling with few peers, looking for fresh ones")
        refreshing.add(id)
        runCatching { http.newCall(Request.Builder().url("$base/$hash/remove").build()).execute().close() }
        calls[id]?.cancel()
        rangeCalls[id]?.forEach { it.cancel() }
    }

    /** How far each was when the streaming server last had to be started afresh. */
    private val doneWhenGone = ConcurrentHashMap<String, Long>()

    /** The streaming server doesn't answer any more, and is started afresh: its torrents go on from what's there of them. */
    fun serverGone() = jobs.keys.forEach { id ->
        val item = store.get(id)?.takeIf { it.infoHash != null && it.status.isActive } ?: return@forEach
        // (Nothing at all came in since the last time: then it counts as one more try, and not every try's at once.)
        if (doneWhenGone.put(id, item.bytesDone) != item.bytesDone) refreshing.add(id)
        calls[id]?.cancel()
        rangeCalls[id]?.forEach { it.cancel() }
    }

    /** Poll the streaming server's torrent stats so the UI can show peers/speed while data trickles in. */
    private suspend fun pollTorrentStats(id: String, streamUrl: String, hash: String) {
        val base = streamUrl.substringBefore("?").substringBefore("/$hash")
        val started = System.currentTimeMillis()
        val startBytes = store.get(id)?.bytesDone ?: 0L
        val refresh = PeerRefresh()
        try { while (true) {
            runCatching {
                http.newCall(Request.Builder().url("$base/$hash/stats.json").build()).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val o = org.json.JSONObject(r.body?.string() ?: return@use)
                    val peers = o.optInt("peers", -1)
                    val speed = o.optDouble("downloadSpeed", 0.0).toLong()
                    val stalled = store.get(id)?.bytesDone == 0L && System.currentTimeMillis() - started > 180_000
                    val got = (store.get(id)?.bytesDone ?: 0L) - startBytes
                    FasterCopy.mark(id, FasterCopy.isStuck(System.currentTimeMillis() - started, got, peers))
                    store.get(id)?.let { cur ->
                        // (Somebody who watches it gets another copy from the player.)
                        if (!isWatched(id) && FasterCopy.isDead(System.currentTimeMillis() - started, cur.bytesDone, peers)) FasterCopy.autoSwitch(cur)
                    }
                    if (refresh.sample(speed, peers, store.get(id)?.bytesDone ?: 0L)) refreshPeers(id, base, hash)
                    store.update(id, persist = false) {
                        it.copy(
                            peers = peers, torrentSpeed = speed,
                            error = if (stalled && peers <= 0) "No peers found for this torrent yet. Try a stream with more seeders." else it.error,
                        )
                    }
                }
            }
            delay(3_000)
        } } finally { FasterCopy.mark(id, false) }
    }

    /**
     * Downloads [total] bytes from start to end, for a memory card (see [Place.card]); over [several] connections, each of them
     * fetching the next piece. How much of it is on the card for certain is noted now and then: it may be pulled out at any time.
     */
    private suspend fun downloadInOrder(id: String, url: String, part: File, total: Long, several: Boolean) {
        val sure = File(part.parentFile, "download.sure")
        var done = minOf(part.length(), runCatching { sure.readText().trim().toLong() }.getOrDefault(Long.MAX_VALUE), total)
        store.update(id) { it.copy(bytesTotal = total, bytesDone = done) }
        if (!fits(id)) return
        val mine = java.util.Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
        rangeCalls[id] = mine
        val got = java.util.concurrent.atomic.AtomicLong()
        val size = java.util.concurrent.atomic.AtomicInteger(BLOCK_LEAST * 4)
        val contentType = java.util.concurrent.atomic.AtomicReference<String?>()
        var check: Mending? = null

        /** What's at [from] and after it, up to [to] (null: all of it), as it comes in. */
        fun fetch(from: Long, to: Long?, each: (ByteArray, Int) -> Unit) {
            val call = http.newCall(Request.Builder().url(url).header("Range", "bytes=$from-${to ?: ""}").build())
            mine += call
            try {
                call.execute().use { r ->
                    if (r.code == 200) throw SplitRefused("The host sent the whole file for a part of it")
                    if (r.code != 206) throw PartRefused(r.code)
                    contentType.compareAndSet(null, r.header("Content-Type"))
                    val input = r.body?.byteStream() ?: throw IOException("Empty response")
                    val b = ByteArray(64 * 1024); var left = (to ?: (total - 1)) - from + 1
                    while (left > 0) {
                        val n = input.read(b, 0, minOf(b.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("Connection ended early")
                        SpeedLimit.take(n); got.addAndGet(n.toLong()); left -= n
                        each(b, n)
                    }
                }
            } finally { mine -= call }
        }

        /** [n] bytes from [from] on; a dropped connection goes on where it was, a few times. */
        suspend fun block(from: Long, n: Int): ByteArray {
            val all = ByteArray(n); var have = 0; var attempt = 0; val began = System.currentTimeMillis()
            while (have < n) {
                try { fetch(from + have, from + n - 1) { b, more -> System.arraycopy(b, 0, all, have, more); have += more } }
                catch (e: IOException) {
                    if (e is SplitRefused || !kotlin.coroutines.coroutineContext.isActive || store.get(id)?.status?.isActive != true) throw e
                    if (++attempt > PART_RETRIES) {
                        // (Twice in a row: this host won't serve parts at all, so one connection it is.)
                        if (e is PartRefused && partRefusals.merge(id, 1, Int::plus)!! >= 2) throw SplitRefused("The host keeps refusing parts of the file")
                        throw e
                    }
                    delay(1_000L * attempt)
                }
            }
            // About a second each: what's under way is lost when it's paused.
            val ms = System.currentTimeMillis() - began
            if (ms < 600) size.updateAndGet { (it * 2).coerceAtMost(BLOCK_MOST) } else if (ms > 2_500) size.updateAndGet { (it / 2).coerceAtLeast(BLOCK_LEAST) }
            return all
        }

        try {
            java.io.RandomAccessFile(part, "rw").use { out ->
                out.setLength(done); out.seek(done)
                var noted = done
                fun note() { out.fd.sync(); sure.writeText(done.toString()); noted = done }
                fun write(b: ByteArray, n: Int) { out.write(b, 0, n); done += n; if (done - noted >= SURE_EVERY) note() }
                kotlinx.coroutines.coroutineScope {
                    val compares = if (!several) launch(Dispatchers.IO) { beside(id) {
                        check = mending(id, part, total, java.util.BitSet()) { done < total }
                        check?.alongside(all = { done >= total }, may = { true }, there = { _, to -> to < done })
                    } } else null
                    val ticker = launch {
                        var last = 0L; var lastAt = System.currentTimeMillis()
                        while (true) {
                            delay(1_000)
                            val now = System.currentTimeMillis(); val g = got.get()
                            if (g > last) failures.remove(id)
                            going(id) { it.copy(bytesDone = done, speed = smoothSpeed(it.speed, (g - last) * 1000 / maxOf(1, now - lastAt)), status = DownloadStatus.DOWNLOADING, error = null, mending = check?.takeIf { done >= total }?.now()) }
                            last = g; lastAt = now
                            if (store.get(id)?.status?.isActive != true) { mine.forEach { runCatching { it.cancel() } }; return@launch }
                        }
                    }
                    try {
                        if (!several) { if (done < total) fetch(done, null, ::write) }
                        else {
                            // (One is being written, one waits to be let in: that many connections at once.)
                            val blocks = kotlinx.coroutines.channels.Channel<kotlinx.coroutines.Deferred<ByteArray>>(Segments.CONNECTIONS - 2)
                            launch {
                                var at = done
                                while (at < total) { val from = at; val n = minOf(size.get().toLong(), total - at).toInt(); blocks.send(async(Dispatchers.IO) { block(from, n) }); at += n }
                                blocks.close()
                            }
                            for (b in blocks) b.await().let { write(it, it.size) }
                        }
                        compares?.join()
                    } catch (t: Throwable) {
                        // Stop the connections too (their blocking reads ignore coroutine cancellation).
                        mine.forEach { runCatching { it.cancel() } }
                        throw t
                    } finally { ticker.cancel(); runCatching { note() } }
                }
            }
        } catch (t: SplitRefused) {
            partRefusals.remove(id)
            if (!noSplit.add(id)) plain += id // (not even over one connection from where it was)
            throw t
        }
        if (done < total) throw IOException("Connection ended early ($done/$total)")
        partRefusals.remove(id)
        finish(id, part, total, contentType.get(), check)
    }

    /** [total] is more than [place] takes in one file: it goes where new ones went before, if there's room for it. */
    private fun tooBigFor(place: Place, id: String, total: Long) {
        val item = store.get(id) ?: return
        val was = OfflineDownloads.itemDir(id)
        val other = Core.platform.downloadPlaces().firstOrNull { it.mostPerFile >= total && it.free - total >= StorageGuard.RESERVE }
        if (other == null) return store.update(id) {
            it.copy(status = DownloadStatus.FAILED, speed = 0, bytesTotal = total, error = "${formatBytes(total)} is more than ${place.name} takes in one file (4 GB). Pick a smaller copy")
        }
        store.update(id) { it.copy(status = DownloadStatus.QUEUED, speed = 0, bytesDone = 0, bytesTotal = total, folder = other.dir.path) }
        Leftovers.remove(was)
        Core.platform.toast("\"${item.title}\" is ${formatBytes(total)}. ${place.name} takes files up to 4 GB, so this one goes to: ${other.name}.", long = true)
    }

    private suspend fun finish(id: String, part: File, size: Long, contentType: String?, check: Mending? = null) {
        val item = store.get(id) ?: return
        // Not a video after all (an error page, a login page…): don't keep it, start this copy over.
        DownloadCheck.problem(part)?.let { problem ->
            part.delete(); File(part.parentFile, "download.segments").delete(); File(part.parentFile, "download.sure").delete()
            throw IOException(problem)
        }
        // What hasn't been compared yet is now, and put right (over a single connection, that's all of it).
        val mending = check ?: mending(id, part, size, java.util.BitSet()) { it < 1_000 }
        if (mending != null) try {
            kotlinx.coroutines.coroutineScope {
                val tell = launch { while (true) { going(id) { it.copy(bytesDone = size, speed = 0, error = null, mending = mending.now()) }; delay(1_000); if (mending.isAlone()) hangUp(id) } }
                // (Of what it shares with the files next to it nobody could tell: all the rest is right, and that will do.)
                try { mending.everything() } catch (e: IOException) { ensureActive(); if (mending.left > 0 || StorageGuard.isDiskFull(e)) throw e } finally { tell.cancel() }
            }
        } catch (e: Exception) {
            // It's all here but for a damaged part that nobody sends any more: better to have it like that than not at all. (It can be repaired later.)
            if (e is kotlinx.coroutines.CancellationException || e is IOException && (StorageGuard.isDiskFull(e) || mendTries.merge(id, 1, Int::plus)!! <= MEND_TRIES)) throw e
            System.err.println("DownloadEngine: $id stays as it is: $e")
        }
        mendTries.remove(id)
        val damaged = mending?.run { hopeless + left } ?: 0
        if (mending != null && mending.mended + damaged > 0) System.err.println("DownloadEngine: $id had ${mending.mended} damaged pieces that are right now, and $damaged that couldn't be repaired")
        runCatching { part.onTheDisk() }
        val ext = extensionFor(item, contentType)
        val base = (item.filename?.substringBeforeLast('.') ?: item.title)
            .replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(120).ifBlank { "video" }
        val target = File(part.parentFile, "$base.$ext")
        // On Windows a virus scanner may be looking at the new file: it lets go in a moment. If not, what's
        // downloaded stays, with the note that it's complete: the next try only has this left to do.
        var tries = 0
        while (!app.kinostash.android.platform.replaceFile(part, target)) {
            if (++tries == 5) throw IOException("Couldn't save file")
            Thread.sleep(300L * tries)
        }
        // (Whatever was noted about its progress. A card that was pulled out can leave more than one of those.)
        part.parentFile?.listFiles { f -> f.name.startsWith("download.") && f != target }?.forEach { it.delete() }
        store.update(id) {
            it.copy(status = DownloadStatus.COMPLETED, filePath = target.absolutePath, bytesDone = size, bytesTotal = size, speed = 0, error = null, damaged = damaged, repair = false, mending = null)
        }
        failures.remove(id)
        // Now that the file is here: subtitles timed for this exact copy (by its hash) replace the ones saved at the start.
        store.get(id)?.let { done -> scope.launch(Dispatchers.IO) { runCatching { OfflineSubtitles.fetch(done, replace = true) } } }
        if (!isWatched(id)) onFinished(store.get(id) ?: item) // (somebody who's watching it needn't be told that they can)
        releaseTorrent(item)
    }

    /**
     * Tell the streaming server we're done with this torrent, so its own cached copy is no longer
     * protected and its cache cleaner can free the space (we keep our own copy of the file).
     */
    private fun releaseTorrent(item: DownloadItem) {
        val hash = item.infoHash ?: return
        if (store.items.value.any { it.infoHash == hash && it.id != item.id && it.status.isActive }) return
        runCatching {
            http.newCall(Request.Builder().url("${ServerUrls.base}/$hash/remove").build()).execute().close()
        }.onFailure { System.err.println("DownloadEngine: couldn't release torrent $hash: $it") }
    }

    private fun extensionFor(item: DownloadItem, contentType: String?): String {
        item.filename?.substringAfterLast('.', "")?.takeIf { it.length in 2..4 }?.let { return it.lowercase(Locale.US) }
        return when (contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US)) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-msvideo" -> "avi"
            "video/mp2t" -> "ts"
            else -> item.sourceUrl.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "")
                .takeIf { it.length in 2..4 } ?: "mkv"
        }
    }

    companion object {
        /** The engine running on this device (set once it starts), so a delete can stop a transfer first. */
        @Volatile var current: DownloadEngine? = null
        private const val MOST_ON_MOBILE = 150L * 1024 * 1024
        /** What a connection fetches at a time: at least this, and what takes it about so long. */
        const val BLOCK = 32L * 1024 * 1024
        private const val BLOCK_SECONDS = 20
        /** The end of a file that's fetched first. (An MP4 of two hours has about 4 MB of what's where.) */
        const val TAIL = 8L * 1024 * 1024
        /** Times one connection of a split download retries its own part before the download as a whole retries. */
        const val PART_RETRIES = 3

        /** A steadier speed figure: recent seconds count most, but one slow or fast second doesn't jump the number. */
        fun smoothSpeed(previous: Long, current: Long): Long =
            if (previous <= 0 || current <= 0) current else (previous * 0.6 + current * 0.4).toLong()

        private val SPEED_KEYS = listOf("btDownloadSpeedSoftLimit", "btDownloadSpeedHardLimit", "btMaxConnections")
        private const val BOOST_SPEED = 100L * 1024 * 1024 // 100 MB/s, i.e. effectively uncapped
        /** Below this a running download counts as slow (bytes/s). */
        const val SLOW_SPEED = 150L * 1024
        /** Peer connections per torrent while downloading (the server's default is 55). */
        private const val BOOST_CONNECTIONS = 200
        const val STREAMING_NOTE = "Paused while you're streaming"
        const val REFRESH_NOTE = "Finding more people sharing this file"
        const val CHARGING_NOTE = "Waiting to be plugged in"
        const val WINDOW_NOTE = "Waiting for download hours"
        const val OFFLINE_NOTE = "Waiting for the internet to come back"
        const val REPLACING_NOTE = "Looking for another copy…"
        const val MOVING_NOTE = "Waiting to be moved"
        const val AWAY_NOTE = "Its card or drive isn't there"

        /** What a torrent's checksums are called beside its download. */
        const val CHECKSUMS = "checksums"
        /** They're there: it can be compared without anybody else. */
        fun hasChecksums(id: String) = File(OfflineDownloads.itemDir(id), CHECKSUMS).exists()
        /** A torrent that's started again for them: somebody who has it has to be found first. */
        internal var checksumsMs = 60_000L
        private const val MEND_TRIES = 2
        /** How often it's noted how far a download is. */
        private const val SAVE_MS = 10_000L
        /** What one waits for by itself, whatever its turn. */
        private val WAITS = setOf(STREAMING_NOTE, CHARGING_NOTE, WINDOW_NOTE, MOVING_NOTE, AWAY_NOTE)

        /** What each connection fetches at a time where it's written in order: they're all in memory until it's their turn. */
        private const val BLOCK_LEAST = 256 * 1024
        private const val BLOCK_MOST = 2 * 1024 * 1024
        private const val SURE_EVERY = 32L * 1024 * 1024
    }
}


/** How many downloads may run at once: extra slots while some crawl, so they don't block the queue. */
object Slots {
    /** A download this slow for this long frees a slot for the next one. */
    const val SLOW_FOR_MS = 90_000L
    const val MAX_EXTRA = 2

    fun count(base: Int, slowSince: Collection<Long>, now: Long): Int =
        base + minOf(MAX_EXTRA, slowSince.count { now - it >= SLOW_FOR_MS })
}

package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.PlayerChoice
import app.kinostash.android.player.Glances
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.server.LinkRelay
import app.kinostash.android.server.PlayerServer
import app.kinostash.android.server.PlayerServer.Companion.answer
import app.kinostash.android.server.address
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Watching a download before it's finished. The player reads it from an address on this device that has all of the film: what's there of
 * it comes from its file, and for what isn't the download goes on right there. So nothing is loaded twice, what's there can be watched
 * without internet, and when the film is over it has been downloaded.
 */
object Unfinished {
    /** An unfinished file, as it is in this moment. [turn]: has the connections that work on it go where somebody is. */
    class Incoming(val file: File, val seg: Segments, private val turn: () -> Unit = {}) {
        @Volatile private var turned = 0L
        /** Somebody waits for what's at [at]: the connections go there, unless one is about to get there. */
        fun needs(at: Long) { if (!seg.comes(at)) turnThere() }
        fun turnThere() { val now = System.nanoTime(); if (now - turned > 250_000_000L) { turned = now; turn() } }
    }

    private val files = ConcurrentHashMap<String, Incoming>()
    /** Where somebody is in those that are being watched. */
    private val fronts = ConcurrentHashMap<String, Front>()
    /** These can't be watched like this: their host only sends whole files, or they're small. */
    private val cannot = ConcurrentHashMap.newKeySet<String>()
    private val players = HashMap<Any, DownloadItem>()

    fun front(id: String): Front? = fronts[id]
    val any: Boolean get() = fronts.isNotEmpty()

    /** [id] is worked on from now on. */
    internal fun begins(id: String, now: Incoming) { files[id] = now }

    /** What's there of [id], also while nothing works on it. Null: nothing yet, or not in parts. */
    fun incoming(id: String): Incoming? = files[id]?.takeIf { it.file.exists() } ?: load(id).also { if (it != null) files[id] = it else files.remove(id) }

    private fun load(id: String): Incoming? {
        val d = OfflineDownloads.store.get(id)?.takeIf { it.status != DownloadStatus.COMPLETED && it.bytesTotal > 0 } ?: return null
        val part = part(id)
        return Segments.load(File(part.parentFile, "download.segments"), d.bytesTotal)?.takeIf { part.exists() }?.let { Incoming(part, it) }
    }
    private fun part(id: String) = File(OfflineDownloads.itemDir(id), "download.part")

    /** The download that [req] is about, if it's unfinished and can be watched from what's there of it. */
    fun of(req: PlayRequest): DownloadItem? {
        if (req.filePath != null || Core.settings.player != PlayerChoice.BUILT_IN) return null
        val d = req.downloadId?.let(OfflineDownloads.store::get) ?: req.stream?.let { OfflineDownloads.of(it, req.videoId) } ?: return null
        return d.takeIf(::canBeWatched)
    }

    fun canBeWatched(d: DownloadItem): Boolean {
        if (d.status == DownloadStatus.COMPLETED || d.status == DownloadStatus.FAILED || d.id in cannot) return false
        if (d.moveTo != null || StorageGuard.isNote(d.error) || OfflineDownloads.isAway(d)) return false
        // (On a card it's written from one end to the other, as over a single connection.)
        val part = part(d.id)
        return !Place.of(part.parentFile.parentFile).card && (File(part.parentFile, "download.segments").exists() || part.length() == 0L)
    }

    /** Is there something of it to watch without internet, from [share] of the film on? */
    fun hasSome(d: DownloadItem, share: Float): Boolean {
        val i = incoming(d.id)?.takeIf { canBeWatched(d) } ?: return false
        val at = (i.seg.total * share.toDouble()).toLong().coerceIn(0, i.seg.total - 1); val ahead = i.seg.there(at)
        return i.seg.there(0) > 0 && (ahead >= WORTH_IT || ahead > 0 && at + ahead >= i.seg.total)
    }

    /** [player] watches [d] from now on, null: nothing (more). One you had paused is worked on meanwhile, and paused again afterwards. */
    fun watch(player: Any, d: DownloadItem?) {
        val before = synchronized(players) { (if (d != null) players.put(player, d) else players.remove(player)) }
        if (d != null && before?.id == d.id) return
        if (before != null && synchronized(players) { players.values.none { it.id == before.id } }) {
            fronts.remove(before.id)
            if (before.status == DownloadStatus.PAUSED && OfflineDownloads.store.get(before.id)?.status?.isActive == true) OfflineDownloads.pause(before.id)
            DownloadEngine.current?.watched(before.id)
        }
        if (d == null) return
        fronts.getOrPut(d.id) { Front() }
        if (d.status == DownloadStatus.PAUSED) OfflineDownloads.resume(d.id) else OfflineDownloads.kick()
        DownloadEngine.current?.watched(d.id)
    }

    /** All of what [player] watches is here by now: it needs nothing more from the internet. */
    fun isHere(player: Any): Boolean = upTo(player, 0f) == 1f

    /** How far what [player] watches is here without a gap, from [share] of it on (in bytes, so about). Null: it isn't one of these. */
    fun upTo(player: Any, share: Float): Float? {
        val id = synchronized(players) { players[player] }?.id ?: return null
        if (OfflineDownloads.store.get(id)?.status == DownloadStatus.COMPLETED) return 1f
        val seg = incoming(id)?.seg ?: return null
        val at = (seg.total * share.toDouble()).toLong().coerceIn(0, seg.total - 1)
        return ((at + seg.there(at)).toDouble() / seg.total).toFloat().coerceAtMost(0.999f)
    }

    /** For a look into [d] elsewhere than where it's being watched: only what's there already, nothing is fetched for that. */
    fun look(d: DownloadItem): Glances.Source = Glances.Source("${d.id} unfinished", near = true, size = { d.bytesTotal.takeIf { it > 0 } }) { from, count ->
        val now = incoming(d.id)
        if (now == null || now.seg.there(from) < minOf(count.toLong(), now.seg.total - from)) throw java.io.IOException("Not there yet")
        java.io.RandomAccessFile(now.file, "r").use { r -> r.seek(from); ByteArray(minOf(count.toLong(), now.seg.total - from).toInt()).also(r::readFully) }
    }

    /** It turns out that [id] can't be watched like this, for now or [forGood]. */
    internal fun cannot(id: String, forGood: Boolean = false) { if (forGood) cannot += id; fronts.remove(id) }

    // --- What the player reads -----------------------------------------------------------------

    private val secret = PlayerServer.secret()
    private val server = PlayerServer("unfinished", serve = ::serve)

    fun address(d: DownloadItem): String =
        "http://127.0.0.1:${server.port}/$secret/${d.id}/film" + (d.filename ?: "").substringAfterLast('.', "").lowercase().takeIf { it in TYPES }?.let { ".$it" }.orEmpty()

    private fun serve(q: PlayerServer.Question, s: Socket) {
        val out = s.getOutputStream()
        val id = q.path.removePrefix("/$secret/").takeIf { it != q.path }?.substringBefore('/')
        val d = id?.let(OfflineDownloads.store::get)
        if (id == null || d == null || q.method != "GET" && q.method != "HEAD") return out.answer(404)
        if (!fronts.containsKey(id) && d.status != DownloadStatus.COMPLETED) return elsewhere(id, s)
        val total = size(id, s) ?: return elsewhere(id, s)
        val asked = RANGE.matchEntire(q.headers["range"].orEmpty())?.destructured?.let { (a, b) -> if (a.isEmpty()) total - b.toLong() to total - 1 else a.toLong() to (b.toLongOrNull() ?: (total - 1)) }
        val from = asked?.first ?: 0; val to = minOf(asked?.second ?: (total - 1), total - 1)
        if (from < 0 || from > to) return out.answer(416, listOf("Content-Range" to "bytes */$total", "Content-Length" to "0"))
        out.answer(if (asked != null) 206 else 200, listOfNotNull(
            "Content-Type" to (TYPES[q.path.substringAfterLast('.')] ?: "application/octet-stream"), "Content-Length" to "${to - from + 1}", "Accept-Ranges" to "bytes",
            if (asked != null) "Content-Range" to "bytes $from-$to/$total" else null,
        ))
        if (q.method == "GET") send(id, from, to, s)
    }

    /** How big it is, as soon as that's known (one that was still in line has to be begun first). Null: it can't be watched from here. */
    private fun size(id: String, s: Socket): Long? {
        while (true) {
            val d = OfflineDownloads.store.get(id) ?: return null
            if (d.status == DownloadStatus.COMPLETED) return d.filePath?.let { File(it).length() }?.takeIf { it > 0 }
            incoming(id)?.let { return it.seg.total }
            if (!goesOn(id)) return null
            if (hungUp(s, 50)) throw IOException("The player doesn't wait any longer")
        }
    }

    /** It's still being worked on for whoever waits. */
    private fun goesOn(id: String): Boolean {
        val d = OfflineDownloads.store.get(id) ?: return false
        if (d.status == DownloadStatus.PAUSED || d.status == DownloadStatus.FAILED || StorageGuard.isNote(d.error)) cannot(id)
        return fronts.containsKey(id)
    }

    /** What's in it from [from] to [to], as it comes in. */
    private fun send(id: String, from: Long, to: Long, s: Socket) {
        val out = s.getOutputStream(); val reader = fronts[id]?.reader(from)
        val b = ByteBuffer.allocate(128 * 1024); var at = from; var file: File? = null; var open: FileChannel? = null; var since = 0L
        try {
            while (at <= to) {
                val d = OfflineDownloads.store.get(id) ?: return
                val done = d.status == DownloadStatus.COMPLETED; val now = if (done) null else incoming(id)
                val there = if (done) to - at + 1 else now?.seg?.there(at) ?: 0
                if (there > 0) {
                    val f = if (done) File(d.filePath ?: return) else now!!.file
                    // (It gets its name in the end, or it's begun again: then it's another file.)
                    if (f != file || open == null) { open?.close(); open = null; open = runCatching { FileChannel.open(f.toPath(), StandardOpenOption.READ) }.getOrNull(); file = f }
                    b.clear(); b.limit(minOf(b.capacity().toLong(), there, to - at + 1).toInt())
                    val n = open?.read(b, at) ?: -1
                    if (n > 0) { out.write(b.array(), 0, n); at += n; reader?.moved(at); since = 0; continue }
                }
                val t = System.nanoTime(); if (since == 0L) since = t
                if (!done) {
                    if (!goesOn(id)) return // (it asks again, and is sent elsewhere)
                    reader?.waits()
                    now?.needs(at)
                    // A link that has gone quiet: once more, over another connection.
                    if (t - since > QUIET_MS * 1_000_000 && d.infoHash == null) { since = t; now?.turnThere() }
                } else if (t - since > 5_000_000_000L) return
                if (hungUp(s, 20)) return
            }
            out.flush()
        } finally { reader?.close(); open?.close() }
    }

    /** Waits a moment. True: the player isn't there any more. */
    private fun hungUp(s: Socket, ms: Int): Boolean = try { s.soTimeout = ms; if (s.getInputStream().read() < 0) true else { Thread.sleep(ms.toLong()); false } } catch (e: SocketTimeoutException) { false } catch (e: IOException) { true }

    /** To where it's from: the player streams it like any other copy. */
    private fun elsewhere(id: String, s: Socket) {
        val d = OfflineDownloads.store.get(id); cannot(id)
        val to = d?.source?.let { copy -> if (copy.infoHash != null) runBlocking { runCatching { copy.address() }.getOrNull() } else copy.url?.let { LinkRelay.address(it, copy.headers) } }
        if (to != null) s.getOutputStream().answer(302, listOf("Location" to to, "Content-Length" to "0")) else s.getOutputStream().answer(404)
    }

    private val RANGE = Regex("""bytes=(\d*)-(\d*)""")
    private val TYPES = mapOf("mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "mkv" to "video/x-matroska", "webm" to "video/webm", "avi" to "video/x-msvideo", "ts" to "video/mp2t", "m2ts" to "video/mp2t")
    private const val QUIET_MS = 12_000L
    /** Less than this isn't worth beginning with. */
    private const val WORTH_IT = 8L * 1024 * 1024
}

package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.StreamKind
import app.kinostash.android.downloads.DownloadCheck
import app.kinostash.android.downloads.Front
import app.kinostash.android.server.PlayerServer
import app.kinostash.android.server.PlayerServer.Companion.answer
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * A film that streams is loaded ahead, some minutes of it, and what came in stays on the disk while it's watched. The player reads it from
 * an address on this device. So skipping back and forward takes a moment, instead of beginning again with whoever has the film; and when
 * the connection is away for a while, nobody notices.
 *
 * It's three minutes at first (many a film is left again soon), and up to ten once it has been on for a while; on mobile data less.
 */
object Reserve {
    /** What the player says about the film. */
    interface Watched {
        /** How long it is, 0 as long as that isn't known. */
        val lengthMs: Long
        /** Somebody is there, or has only just paused it: then it may load on. */
        val loads: Boolean
    }

    private val films = ConcurrentHashMap<String, KeptFilm>()
    private val players = HashMap<Any, String>()
    private val secret = PlayerServer.secret()
    private val server = PlayerServer("reserve", serve = ::serve)
    private val dir by lazy { File(Core.platform.cacheDir, "watching").apply { deleteRecursively() } }
    private var number = 0

    /**
     * Where [player] reads what's at [url]. (It's [url] itself for what can't be kept: videos in pieces, live channels, whatever its host
     * only sends as a whole; or when the disk is as good as full.)
     */
    fun address(player: Any, url: String, name: String?, watched: Watched): String {
        if (!url.startsWith("http") || StreamKind.inPieces(url)) return url.also { leave(player) }
        val key = key(url); val room = room(); var before: String? = null
        val film = synchronized(players) {
            val known = films[key]?.takeIf { !it.closed }
            if (known?.canBeKept == false || known == null && room < LEAST_ROOM) null
            else (known ?: KeptFilm(url, File(dir, "${number++}"), http(key != url)).also { films[key] = it }).also { before = players.put(player, key) }
        } ?: return url.also { leave(player) }
        film.url = url; film.watched = watched; film.room = ::room
        before?.let { if (it != key) left(it) }
        film.goOn()
        val type = (name ?: url.substringBefore('?').substringAfterLast('/')).substringAfterLast('.', "").lowercase().takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) }
        return "http://127.0.0.1:${server.port}/$secret/${film.dir.name}/film" + if (type != null) ".$type" else ""
    }

    /** [player] doesn't read it any more. (You may come back in a moment: it's kept for a while.) */
    fun leave(player: Any) { synchronized(players) { players.remove(player) }?.let(::left) }

    private fun left(key: String) {
        val film = films[key] ?: return
        if (synchronized(players) { key in players.values }) return
        film.rest()
        // Only the last one is kept, and not for long.
        fun over(which: (KeptFilm) -> Boolean) = synchronized(players) { films.filter { (k, f) -> which(f) && k !in players.values }.onEach { (k, _) -> films.remove(k) } }.values.forEach { it.close() }
        thread(isDaemon = true, name = "reserve-over") { over { it !== film }; Thread.sleep(KEPT_MS); over { it === film && it.rests } }
    }

    /** How far the film [player] reads is here without a gap, from [share] of it on (in bytes, so about). Null: nothing is kept of it. */
    fun upTo(player: Any, share: Float): Float? = synchronized(players) { players[player] }?.let { films[it] }?.upTo(share)

    /** [count] bytes of the film at [url] from [from] on (or up to its end), if they're here. */
    fun look(url: String, from: Long, count: Int): ByteArray? = films[key(url)]?.look(from, count)

    /** Something in what [player] has just read is wrong: it isn't kept. (The streaming server hands things on before it has compared them, and has them again if need be.) */
    fun forget(player: Any) { synchronized(players) { players[player] }?.let { films[it] }?.forget() }

    /** How big that film is; 0: not known. */
    fun size(player: Any): Long = synchronized(players) { players[player] }?.let { films[it] }?.size ?: 0

    /** What's left over from the last time. */
    fun tidy() { thread(isDaemon = true, name = "reserve-tidy") { runCatching { dir.exists() } } }

    /** So much may be kept: some of what's free, and the device keeps plenty. */
    private fun room(): Long = Core.platform.cacheDir.usableSpace.let { free -> ((free - SPARE) / 2).coerceAtMost(MOST_ROOM) }

    /** A torrent is the same wherever the streaming server is at the moment. */
    private fun key(url: String) = TORRENT.find(url)?.let { "${it.groupValues[1].lowercase()}/${it.groupValues[2]}" } ?: url

    private fun http(torrent: Boolean): OkHttpClient = AddonClient.http.newBuilder().cache(null).callTimeout(0, TimeUnit.MILLISECONDS)
        // (The streaming server waits for others; a host that says nothing for so long isn't going to.)
        .readTimeout(if (torrent) 120 else 15, TimeUnit.SECONDS).build()

    private fun serve(q: PlayerServer.Question, s: Socket) {
        val out = s.getOutputStream()
        val name = q.path.removePrefix("/$secret/").takeIf { it != q.path }?.substringBefore('/')
        val film = films.values.firstOrNull { it.dir.name == name }
        if (film == null || q.method != "GET" && q.method != "HEAD") return out.answer(404)
        film.serve(q, s)
    }

    private val TORRENT = Regex("""^http://127\.0\.0\.1:\d+/([0-9a-fA-F]{40})/(-?\d+)""")
    private const val MB = 1024L * 1024
    /** (Two hours of the best copies there are take more: then what's furthest behind goes.) */
    private const val MOST_ROOM = 2_048 * MB
    private const val LEAST_ROOM = 150 * MB
    private const val SPARE = 1_024 * MB
    private const val KEPT_MS = 10 * 60_000L
}

/** One of them. [http]: how it's asked for. */
internal class KeptFilm(@Volatile var url: String, val dir: File, private val http: OkHttpClient) {
    @Volatile var watched: Reserve.Watched? = null
    @Volatile var room: () -> Long = { Long.MAX_VALUE }

    private val lock = ReentrantLock()
    /** More has come in, somebody waits, or it's over. */
    private val changed = lock.newCondition()
    private val here = Spans()
    private val front = Front()
    @Volatile private var total = 0L; private var type: String? = null
    val size get() = total
    /** Nothing can be kept of it; the player reads it from where it is. */
    @Volatile private var direct = false
    val canBeKept get() = !direct
    @Volatile var closed = false
        private set
    @Volatile var rests = false
        private set
    /** What went wrong the last time somebody waited, when, and how often in a row. */
    private class Trouble(val code: Int?, val at: Long, val times: Int)
    @Volatile private var trouble: Trouble? = null
    @Volatile private var call: Call? = null
    private var loader: Thread? = null
    @Volatile private var agent: String? = null

    // --- The player's side ----------------------------------------------------------------------

    fun serve(q: PlayerServer.Question, s: Socket) {
        val out = s.getOutputStream(); q.headers["user-agent"]?.let { agent = it }
        val asked = RANGE.matchEntire(q.headers["range"].orEmpty())?.destructured
        val first = asked?.component1()?.toLongOrNull() ?: 0
        front.reader(first).use { reader ->
            // What it is, and how big, is known with the first answer.
            if (total == 0L && !direct) {
                val since = System.nanoTime(); reader.waits(); wake()
                while (total == 0L && !direct) {
                    trouble?.let { t -> if (t.at > since) { if (t.code != null) return out.answer(t.code); return } }
                    if (closed || !waitFor(s)) return
                }
            }
            if (direct) return out.answer(302, listOf("Location" to url, "Content-Length" to "0"))
            val from = if (asked != null && asked.component1().isEmpty()) (total - (asked.component2().toLongOrNull() ?: 0)).coerceAtLeast(0) else first
            val to = minOf(asked?.component2()?.takeIf { asked.component1().isNotEmpty() }?.toLongOrNull() ?: (total - 1), total - 1)
            if (from > to) return out.answer(416, listOf("Content-Range" to "bytes */$total", "Content-Length" to "0"))
            // (An address that no longer works says so, instead of sending nothing.)
            if (q.method == "GET" && there(from) == 0L) {
                val since = System.nanoTime(); reader.moved(from); reader.waits(); wake()
                while (there(from) == 0L) {
                    needs(from)
                    trouble?.let { t -> if (t.at > since && t.code != null) return out.answer(t.code) else if (t.at > since && t.times >= PATIENCE) return }
                    if (closed || !waitFor(s)) return
                }
            }
            out.answer(if (asked != null) 206 else 200, listOfNotNull(
                "Content-Type" to (type ?: "application/octet-stream"), "Content-Length" to "${to - from + 1}", "Accept-Ranges" to "bytes",
                if (asked != null) "Content-Range" to "bytes $from-$to/$total" else null,
            ))
            if (q.method == "GET") send(from, to, reader, s)
        }
    }

    private fun send(from: Long, to: Long, reader: Front.Reader, s: Socket) {
        val out = s.getOutputStream(); val b = ByteArray(128 * 1024); var at = from; var since = 0L
        Pieces(dir).use { pieces ->
            while (at <= to && !closed) {
                val n = minOf(there(at), b.size.toLong(), to - at + 1).toInt()
                if (n > 0) {
                    // (Android may clear the cache when there's little room: then it's loaded again.)
                    val got = pieces.read(at, b, n)
                    if (got <= 0) { lock.withLock { here.remove(at, at + n) }; continue }
                    out.write(b, 0, got); at += got; since = 0
                    reader.moved(at); lock.withLock { changed.signalAll() }
                    continue
                }
                if (since == 0L) since = System.nanoTime()
                reader.waits(); wake(); needs(at)
                // Nothing comes any more: the player notices as it would if it read from there itself, and what's to be done is up to it.
                trouble?.let { t -> if (t.at > since && t.times >= PATIENCE) return }
                if (!waitFor(s)) return
            }
            out.flush()
        }
    }

    /** Waits a moment for more. False: the player isn't there any more. */
    private fun waitFor(s: Socket): Boolean {
        lock.withLock { changed.signalAll(); changed.await(100, TimeUnit.MILLISECONDS) }
        return try { s.soTimeout = 1; s.getInputStream().read() >= 0 } catch (_: SocketTimeoutException) { true } catch (_: IOException) { false }
    }

    private fun there(at: Long) = lock.withLock { here.from(at) }

    fun look(from: Long, count: Int): ByteArray? {
        val n = minOf(count.toLong(), total - from).toInt()
        if (n <= 0 || there(from) < n) return null
        val all = ByteArray(n); var got = 0; val b = ByteArray(64 * 1024)
        Pieces(dir).use { p -> while (got < n) { val k = p.read(from + got, b, minOf(b.size, n - got)); if (k <= 0) return null; b.copyInto(all, got, 0, k); got += k } }
        return all
    }

    fun forget() = lock.withLock { front.at.let { here.remove((it - Pieces.SIZE * 2).coerceAtLeast(0), it + NEAR) } }

    fun upTo(share: Float): Float? {
        if (total <= 0) return null
        val at = (total * share.toDouble()).toLong().coerceIn(0, total - 1)
        return ((at + there(at)).toDouble() / total).toFloat()
    }

    // --- Loading ---------------------------------------------------------------------------------

    /** Somebody reads it (again). */
    fun goOn() { rests = false; wake() }

    /** Loads on, if it doesn't already. */
    private fun wake() = lock.withLock {
        changed.signalAll()
        if (loader?.isAlive != true && !closed) loader = thread(isDaemon = true, name = "reserve-load") { load() }
    }

    /** Nobody reads it for now. */
    fun rest() { rests = true; call?.cancel(); lock.withLock { changed.signalAll() } }

    fun close() {
        closed = true; call?.cancel(); lock.withLock { changed.signalAll() }
        runCatching { loader?.join(2_000) }
        // (Windows doesn't let go of a file as long as somebody has it open, and who reads from it notices only in a moment.)
        repeat(30) { if (dir.deleteRecursively()) return; Thread.sleep(100) }
    }

    /** The player waits for what's at [at]. When that isn't what's coming in, the connection is needed there (it may be waiting for something itself). */
    private fun needs(at: Long) {
        val comes = loading
        if (comes >= 0 && at !in comes..comes + NEAR && front.at == at && there(at) == 0L) call?.cancel()
    }
    /** What comes in next; -1: nothing. */
    @Volatile private var loading = -1L

    /** So much is loaded ahead of where the player reads: ten minutes of the film; on mobile data only what's needed soon. (Looked up now and then.) */
    private fun ahead(): Long {
        val t = System.nanoTime(); val second = second()
        if (t - lookedAt > 1_000_000_000L || total == 0L) {
            lookedAt = t; space = room()
            minutes = if (MobileData.saving) 1.5 else if (MobileData.on) 3.0 else (first + (t - began) / 60e9).coerceAtMost(10.0)
        }
        return minOf((second * 60 * minutes).toLong(), space * 3 / 4).coerceAtLeast(second * 20)
    }
    private var lookedAt = 0L; private var space = 0L; private var minutes = 3.0
    private val began = System.nanoTime()
    /** What a second of it takes, about. */
    private fun second(): Long = (total * 1_000 / (watched?.lengthMs?.takeIf { it > 60_000 } ?: 5_400_000L)).coerceIn(50_000, 20_000_000)

    /** What's missing next, and whether it's time to load it; null: nothing is. */
    private fun next(): Long? = lock.withLock {
        val from = front.at
        if (total == 0L) return@withLock from
        val at = from + here.from(from)
        if (at >= total) null else at
    }
    private var enough = false
    private fun isEnough(at: Long): Boolean {
        val have = at - front.at; val most = ahead()
        enough = have >= (if (enough) most * 7 / 10 else most)
        return enough || rests || watched?.loads == false && have > second() * 60
    }

    private fun load() {
        while (!closed) {
            val at = next()
            if (at == null || rests || total > 0 && isEnough(at)) { lock.withLock { changed.await(1, TimeUnit.SECONDS) }; continue }
            try { fetch(at) }
            catch (e: IOException) {
                if (closed || rests) continue
                // (Somewhere else in the film, or it was told to stop: that's no trouble.)
                if (call?.isCanceled() != true) {
                    val n = (trouble?.takeIf { System.nanoTime() - it.at < 60_000_000_000L }?.times ?: 0) + 1
                    trouble = Trouble((e as? Refused)?.code, System.nanoTime(), n)
                    lock.withLock { changed.signalAll() }
                    pause(n)
                }
            } finally { loading = -1; call = null }
        }
    }

    /** Before it's tried again after [n] times in a row: a moment when the player waits for it, else there's no hurry. */
    private fun pause(n: Int) {
        val from = System.nanoTime(); fun ms() = (System.nanoTime() - from) / 1_000_000
        while (!closed && !rests && ms() < if (front.waited) minOf(n * 500L, 4_000L) else minOf(n * 2_000L, 30_000L)) lock.withLock { changed.await(100, TimeUnit.MILLISECONDS) }
    }

    private class Refused(val code: Int) : IOException("HTTP $code")

    /** Loads from [from] on, for as long as that's what's needed next. */
    private fun fetch(from: Long) {
        val c = http.newCall(Request.Builder().url(url).header("Range", "bytes=$from-" + if (total > 0) "${total - 1}" else "").header("Accept-Encoding", "identity").apply { agent?.let { header("User-Agent", it) } }.build())
        loading = from; call = c
        c.execute().use { r ->
            if (!r.isSuccessful) throw Refused(r.code)
            val all = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: 0
            // The whole film, from its beginning: that will do if its host can send parts as well.
            val whole = if (r.code == 200 && from == 0L && r.header("Accept-Ranges") == "bytes") r.body?.contentLength() ?: 0 else 0
            val size = if (r.code == 206) all else whole
            val input = r.body?.byteStream() ?: throw IOException("Empty response")
            if (size <= 0 || total > 0 && size != total) { if (total > 0) throw IOException("It's something else now"); return cannotBeKept() }
            val b = ByteArray(64 * 1024); var at = from
            Pieces(dir).use { pieces ->
                while (!closed && at < size) {
                    val n = input.read(b)
                    if (n < 0) throw IOException("Connection ended early")
                    if (total == 0L) {
                        // (Its address didn't say that it's a list of pieces.)
                        if (from == 0L && StreamKind.read(b.copyOf(minOf(n, 1024))).let { it == StreamKind.HLS || it == StreamKind.DASH }) return cannotBeKept()
                        type = r.header("Content-Type"); lock.withLock { total = size; changed.signalAll() }
                    }
                    try { pieces.write(at, b, n) } catch (e: IOException) { return cannotBeKept() } // (no room any more)
                    trouble = null
                    lock.withLock { here.add(at, at + n); changed.signalAll() }
                    at += n; loading = at
                    makeRoom(at)
                    // Enough for now: the connection stays, and goes on from here.
                    while (!closed && !rests && next() == at && isEnough(at)) lock.withLock { changed.await(1, TimeUnit.SECONDS) }
                    if (rests) return
                    val needed = next() ?: return
                    if (needed !in at..at + NEAR) return
                    // (With a minute in hand there's no hurry: others want to use the connection, and the device has a film to show.)
                    val have = at - front.at; val second = second()
                    if (have > second * 60) Thread.sleep((n * 1_000L / (second * quicker)).coerceAtMost(200))
                }
            }
        }
    }

    private fun cannotBeKept() { direct = true; lock.withLock { changed.signalAll() } }

    /** What's furthest behind goes when there isn't room for more. */
    private fun makeRoom(at: Long) {
        if (at / Pieces.SIZE == (at - 1) / Pieces.SIZE) return // (now and then will do)
        val most = room()
        lock.withLock {
            while (here.size > most) {
                val reads = front.at; val behind = here.first() ?: return
                val from = if (behind < reads - second() * 30) behind else here.last()!! - 1
                val piece = from / Pieces.SIZE
                if (piece == reads / Pieces.SIZE || piece == at / Pieces.SIZE) return
                here.remove(piece * Pieces.SIZE, (piece + 1) * Pieces.SIZE)
                File(dir, "$piece").delete()
            }
        }
    }

    companion object {
        private val RANGE = Regex("""bytes=(\d*)-(\d*)""")
        /** Less than this further on: it's there in a moment. */
        private const val NEAR = 512L * 1024
        /** So many tries in a row that led to nothing, and the player gets to know. */
        private const val PATIENCE = 2
        /** Loads so much faster than it's watched once there's enough for a while. (Tests are in a hurry.) */
        @Volatile var quicker = 4
        /** So many minutes ahead at first. */
        @Volatile var first = 3.0
    }
}

/** A film in files of a few megabytes each, so that some of it can go. */
internal class Pieces(private val dir: File) : AutoCloseable {
    private var which = -1L; private var file: RandomAccessFile? = null

    private fun open(piece: Long, write: Boolean): RandomAccessFile? {
        if (piece != which || file == null) {
            close()
            val f = File(dir, "$piece")
            if (write) dir.mkdirs() else if (!f.exists()) return null
            file = RandomAccessFile(f, if (write) "rw" else "r"); which = piece
        }
        return file
    }

    fun write(at: Long, b: ByteArray, n: Int) {
        var done = 0
        while (done < n) {
            val p = at + done; val some = minOf((n - done).toLong(), SIZE - p % SIZE).toInt()
            open(p / SIZE, true)!!.run { seek(p % SIZE); write(b, done, some) }
            done += some
        }
    }

    /** How much of it could be read; 0: it isn't there any more. */
    fun read(at: Long, b: ByteArray, n: Int): Int {
        val f = try { open(at / SIZE, false) } catch (_: IOException) { null } ?: return 0
        f.seek(at % SIZE)
        return f.read(b, 0, minOf(n.toLong(), SIZE - at % SIZE).toInt()).coerceAtLeast(0)
    }

    override fun close() { runCatching { file?.close() }; file = null; which = -1 }

    companion object { const val SIZE = 4L * 1024 * 1024 }
}

/** Which parts of something are there. */
internal class Spans {
    private val all = java.util.TreeMap<Long, Long>()

    /** How much of it is there in all. */
    var size = 0L
        private set
    fun first(): Long? = all.firstEntry()?.key
    fun last(): Long? = all.lastEntry()?.value

    /** How much is there from [at] on without a gap. */
    fun from(at: Long): Long = all.floorEntry(at)?.let { (_, to) -> (to - at).coerceAtLeast(0) } ?: 0

    fun add(from: Long, to: Long) {
        var a = from; var b = to
        all.floorEntry(from)?.let { (k, v) -> if (v >= from) { a = k; b = maxOf(b, v) } }
        while (true) { val (k, v) = all.ceilingEntry(a)?.takeIf { it.key <= b } ?: break; b = maxOf(b, v); size -= v - k; all.remove(k) }
        all[a] = b; size += b - a
    }

    fun remove(from: Long, to: Long) {
        all.floorEntry(from)?.let { (k, v) -> if (v > from) { all[k] = from; size -= v - from; if (k == from) all.remove(k); if (v > to) { all[to] = v; size += v - to } } }
        while (true) { val (k, v) = all.ceilingEntry(from)?.takeIf { it.key < to } ?: break; all.remove(k); size -= v - k; if (v > to) { all[to] = v; size += v - to } }
    }
}

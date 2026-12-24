package app.kinostash.android.cast

import app.kinostash.android.data.AddonClient
import app.kinostash.android.server.PlayerServer
import app.kinostash.android.server.PlayerServer.Companion.answer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Hands a TV the film it's been told to play, and the subtitles: at an address of this device in the home network that nobody can
 * guess. What it's read from is on this device, or comes in here first (a torrent, a link): the TV only ever has to know this one place.
 */
internal class CastServer(private val own: InetAddress) {
    /** [file], or else [url]; [type]: what it is, in the words this TV knows. */
    class Film(val type: String, val ending: String, val file: File? = null, val url: String? = null)

    @Volatile var film: Film? = null; private set
    /** The subtitles, as an .srt file. */
    @Volatile private var words: ByteArray? = null
    /** (Each film has its own address, or a TV might take it for the one it had before.) */
    @Volatile private var number = 0
    /** When the TV last asked for the film (0: it hasn't), and what went wrong with that. */
    @Volatile var askedAt = 0L; private set
    @Volatile var trouble: String? = null; private set
    @Volatile private var closed = false
    private val open = java.util.Collections.synchronizedSet(HashSet<Socket>())

    private val secret = PlayerServer.secret()
    private val server = PlayerServer("cast", own, ::serve)

    // (Some take the name's ending for what it is, whatever they're told.)
    val filmUrl: String get() = "http://${own.hostAddress}:${server.port}/$secret/$number/film.${film?.ending ?: "mkv"}"
    val wordsUrl: String? get() = if (words == null) null else "http://${own.hostAddress}:${server.port}/$secret/$number/film.srt"

    /** From now on it's this film, with these subtitles. */
    fun give(film: Film, words: ByteArray?) { number++; askedAt = 0; trouble = null; this.words = words; this.film = film }

    fun close() { closed = true; synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }; server.close() }

    private fun serve(q: PlayerServer.Question, s: Socket) {
        val out = s.getOutputStream(); val f = film
        if (closed || f == null || !q.path.startsWith("/$secret/$number/") || (q.method != "GET" && q.method != "HEAD")) return out.answer(404)
        open += s
        try {
            if (q.path.endsWith(".srt")) { val w = words ?: return out.answer(404); out.answer(200, listOf("Content-Type" to "text/srt; charset=utf-8", "Content-Length" to w.size.toString())); if (q.method == "GET") out.write(w); return }
            askedAt = System.currentTimeMillis()
            // What these devices want to hear with it. (The last one is Samsung's own way to be told of subtitles.)
            val more = listOfNotNull(
                "Content-Type" to f.type, "Accept-Ranges" to "bytes", "transferMode.dlna.org" to "Streaming", "contentFeatures.dlna.org" to FEATURES,
                wordsUrl?.let { "CaptionInfo.sec" to it },
            )
            if (f.file != null) file(q, f.file, more, out) else link(q, f.url!!, more, out)
        } finally { open -= s }
    }

    private fun file(q: PlayerServer.Question, f: File, more: List<Pair<String, String>>, out: OutputStream) {
        val size = f.length(); if (size <= 0) { trouble = "The file isn't there any more"; return out.answer(404) }
        val part = part(q.headers["range"], size)
        if (part == null) return out.answer(416, listOf("Content-Range" to "bytes */$size", "Content-Length" to "0"))
        val count = part.last - part.first + 1
        out.answer(if ("range" in q.headers) 206 else 200, more + ("Content-Length" to count.toString()) + (if ("range" in q.headers) listOf("Content-Range" to "bytes ${part.first}-${part.last}/$size") else emptyList()))
        if (q.method == "HEAD") return
        RandomAccessFile(f, "r").use { r ->
            r.seek(part.first); val b = ByteArray(256 * 1024); var left = count
            while (left > 0) { val n = r.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) break; out.write(b, 0, n); left -= n; askedAt = System.currentTimeMillis() }
        }
    }

    private fun link(q: PlayerServer.Question, url: String, more: List<Pair<String, String>>, out: OutputStream) {
        // (What it is and how big: asked for as its first byte, as not everybody answers a bare question.)
        val bare = q.method == "HEAD"
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply { if (bare) header("Range", "bytes=0-0") else q.headers["range"]?.let { header("Range", it) } }.build()
        val r = try { http.newCall(request).execute() } catch (e: Exception) { trouble = "The film's address doesn't answer"; return out.answer(502) }
        r.use {
            if (!r.isSuccessful) { if (r.code != 416) trouble = "The film's address says no (${r.code})"; return out.answer(if (r.code == 416) 416 else 502) }
            trouble = null
            if (bare) return out.answer(200, more + listOfNotNull((r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: r.body?.contentLength()?.takeIf { it > 0 && r.code == 200 })?.let { "Content-Length" to "$it" }))
            out.answer(r.code, more + listOfNotNull(r.header("Content-Length")?.let { "Content-Length" to it }, r.header("Content-Range")?.let { "Content-Range" to it }))
            val from = r.body?.byteStream() ?: return; val b = ByteArray(128 * 1024)
            while (true) { val n = from.read(b); if (n < 0) break; out.write(b, 0, n); askedAt = System.currentTimeMillis() }
        }
    }

    companion object {
        /** Jumping is possible, nothing's converted, and it's to be played while it comes. */
        const val FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

        private val http: OkHttpClient by lazy { AddonClient.http.newBuilder().cache(null).callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

        private fun beside(other: InetAddress): InetAddress? = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isPointToPoint }.flatMap { it.interfaceAddresses.asSequence() }
                .firstOrNull { a -> a.address is java.net.Inet4Address && together(a.address.address, other.address, a.networkPrefixLength.toInt()) }?.address
        }.getOrNull()

        /** Both begin with the same [bits]. */
        internal fun together(a: ByteArray, b: ByteArray, bits: Int): Boolean {
            if (a.size != b.size || bits !in 1..a.size * 8) return false
            return (0 until bits).all { i -> (a[i / 8].toInt() xor b[i / 8].toInt()) and (0x80 shr (i % 8)) == 0 }
        }

        /** Which part of [size] bytes [range] asks for; null: one there isn't. */
        internal fun part(range: String?, size: Long): LongRange? {
            if (range == null) return 0 until size
            val (from, to) = Regex("""bytes\s*=\s*(\d*)\s*-\s*(\d*)""").find(range)?.destructured ?: return 0 until size
            if (from.isEmpty()) { val n = to.toLongOrNull() ?: return 0 until size; return if (n <= 0) null else maxOf(0, size - n) until size }
            val a = from.toLongOrNull() ?: return null; val b = minOf(to.toLongOrNull() ?: (size - 1), size - 1)
            return if (a > b) null else a..b
        }

        /** This device's address as [other] sees it: the one in the same network (whatever a VPN says), or else the one what's meant for it leaves from. */
        fun ownAddress(other: InetAddress): InetAddress? = beside(other) ?: runCatching { DatagramSocket().use { it.connect(other, 9); it.localAddress }.takeUnless { it.isAnyLocalAddress } }.getOrNull()
    }
}

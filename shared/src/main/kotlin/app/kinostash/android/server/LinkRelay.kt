package app.kinostash.android.server

import app.kinostash.android.data.rewrite
import app.kinostash.android.data.AddonClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import app.kinostash.android.server.PlayerServer.Companion.answer
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Some links only answer to certain headers ("Referer: …"), which players can't all send. So the player
 * reads from an address on this device, and what it asks for is asked for here, with the headers added.
 * Also for videos in pieces: their playlists are handed out with addresses that lead here. Nobody else can
 * use it: an address has a secret in it, one for each set of headers.
 */
object LinkRelay {
    private val secrets = ConcurrentHashMap<Map<String, String>, String>()
    private val headersOf = ConcurrentHashMap<String, Map<String, String>>()

    private val server = PlayerServer("link-relay", serve = ::serve)
    private val http: OkHttpClient by lazy {
        AddonClient.http.newBuilder().cache(null).callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    /** Where a player can read [url]; its own server is told [headers]. */
    fun address(url: String, headers: Map<String, String>): String {
        val secret = secrets.getOrPut(headers) { PlayerServer.secret() }
        headersOf[secret] = headers
        return at(secret, url.toHttpUrlOrNull()?.toString() ?: return url)
    }

    // "https://host/a/b.ts?c" is ".../secret/https/host/a/b.ts?c": what's asked for next to it leads here by itself.
    private fun at(secret: String, url: String) = "http://127.0.0.1:${server.port}/$secret/" + url.substringBefore('#').replaceFirst("://", "/")

    private fun serve(q: PlayerServer.Question, s: Socket) {
        val out = s.getOutputStream(); val method = q.method; val path = q.path; val asked = q.headers
        fun answer(code: Int, headers: List<Pair<String, String>>) = out.answer(code, headers)
        val secret = path.removePrefix("/").substringBefore('/')
        val tell = headersOf[secret]
        val url = path.substringAfter("/$secret/", "").replaceFirst("/", "://").toHttpUrlOrNull()
        if (tell == null || url == null || (method != "GET" && method != "HEAD")) return answer(404, listOf("Content-Length" to "0"))
        val request = Request.Builder().url(url).method(method, null).header("Accept-Encoding", "identity").apply {
            for (h in listOf("Range", "If-Range", "Accept", "User-Agent")) asked[h.lowercase()]?.let { header(h, it) }
            for ((k, v) in tell) header(k, v)
        }.build()
        val r = try { http.newCall(request).execute() } catch (e: Exception) { return answer(502, listOf("Content-Length" to "0")) }
        r.use {
            val type = r.header("Content-Type").orEmpty()
            val name = r.request.url.encodedPath.lowercase()
            val list = r.isSuccessful && method == "GET" && (name.endsWith(".m3u8") || name.endsWith(".m3u") || "mpegurl" in type.lowercase())
            val map = r.isSuccessful && method == "GET" && (name.endsWith(".mpd") || "dash+xml" in type.lowercase())
            if (list || map) {
                val text = r.body?.source()?.let { it.request(MOST_TEXT); it.buffer.clone().readUtf8() }.orEmpty()
                val body = (if (list) playlist(text, r.request.url, secret) else manifest(text, secret)).toByteArray()
                answer(200, listOfNotNull(type.ifBlank { null }?.let { "Content-Type" to it }, "Content-Length" to body.size.toString()))
                out.write(body); out.flush()
                return
            }
            answer(r.code, PASSED_ON.mapNotNull { h -> r.header(h)?.let { h to it } })
            if (method == "GET") copy(r, out)
        }
    }

    private fun copy(r: Response, out: java.io.OutputStream) {
        val from = r.body?.byteStream() ?: return
        val b = ByteArray(64 * 1024)
        while (true) { val n = from.read(b); if (n < 0) break; out.write(b, 0, n) }
        out.flush()
    }

    /** An HLS playlist with every address in it leading here. */
    internal fun playlist(text: String, from: HttpUrl, secret: String): String {
        fun here(ref: String) = from.resolve(ref)?.let { at(secret, it.toString()) } ?: ref
        return text.lineSequence().joinToString("\n") { line ->
            if (line.startsWith("#")) URI.replace(line) { "URI=\"" + here(it.groupValues[1]) + "\"" } else if (line.isBlank()) line else here(line.trim())
        }
    }

    /** A DASH manifest: what it names in full leads here (the rest does already). */
    internal fun manifest(text: String, secret: String): String = FULL.rewrite(text) { it.group(1) + at(secret, it.group(2) + "://") }

    private val URI = Regex("""URI="([^"]+)"""")
    private val FULL = Regex("""(<BaseURL[^>]*>\s*|\b(?:media|initialization|sourceURL)=")(https?)://""")
    private val PASSED_ON = listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag")
    private const val MOST_TEXT = 8L * 1024 * 1024
}

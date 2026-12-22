package app.kinostash.android.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

/**
 * The plumbing under [AddonClient]: what kind of request a URL is, how long it may take, which
 * errors are worth another try, sharing identical requests, and default cache lifetimes for addons
 * that don't send their own.
 */
object AddonHttp {
    /**
     * A request's kind, from its path in the Stremio addon protocol. Each has a normal time limit
     * ([baseMs]) and the most a slow addon is given ([maxMs]); retries happen within that time.
     * [freshMs]: how long an answer is reused when the addon doesn't say (0: not cached by default).
     */
    enum class Kind(val baseMs: Long, val maxMs: Long, val freshMs: Long) {
        MANIFEST(15_000, 25_000, 0),
        CATALOG(12_000, 25_000, 30 * 60_000L),
        SEARCH(8_000, 15_000, 10 * 60_000L),
        META(12_000, 25_000, 60 * 60_000L),
        STREAM(20_000, 30_000, 10 * 60_000L),
        // Subtitles are left as they were (no default caching): their lists are tuned elsewhere.
        SUBTITLES(12_000, 20_000, 0),
        /** Not an addon call (relay, GitHub): retried, but no addon health or default caching. */
        OTHER(20_000, 20_000, 0),
    }

    private val RESOURCE = Regex("""/(catalog|meta|stream|subtitles)/[^/]+/""")

    fun kindOf(url: String): Kind {
        val path = url.substringBefore('?')
        if (path.endsWith("/manifest.json")) return Kind.MANIFEST
        val m = RESOURCE.findAll(path).lastOrNull() ?: return Kind.OTHER
        return when (m.groupValues[1]) {
            "catalog" -> if (path.contains("search=")) Kind.SEARCH else Kind.CATALOG
            "meta" -> Kind.META
            "stream" -> Kind.STREAM
            else -> Kind.SUBTITLES
        }
    }

    /** The addon a URL belongs to (its base URL, as [Addon.baseUrl]), or null when it isn't an addon call. */
    fun addonKey(url: String): String? {
        val path = url.substringBefore('?')
        if (path.endsWith("/manifest.json")) return path.removeSuffix("/manifest.json")
        return RESOURCE.findAll(path).lastOrNull()?.let { path.substring(0, it.range.first) }
    }

    // --- Retries -----------------------------------------------------------------------------

    /** A server answer that a second try may fix: overloaded, rate-limited or a gateway hiccup. */
    fun retryableStatus(code: Int) = code == 408 || code == 425 || code == 429 || code in 500..599

    /** An HTTP error that means the addon is up but said no (404 etc.): not the addon's health. */
    fun addonIsUp(code: Int) = code in 200..499 && code != 408 && code != 429

    /** "Not found" for a title or a search: many addons say so instead of sending an empty list. */
    fun nothingHere(kind: Kind, code: Int) = (code == 404 || code == 410) && kind in listOf(Kind.SEARCH, Kind.META, Kind.STREAM, Kind.SUBTITLES)

    /**
     * An HTTP error that means the addon itself is unreachable or overloaded (its gateway or host
     * answered for it): counts toward skipping it. Any other error, a plain 500 included, came from
     * the addon, which is up: often one catalog or one title it can't handle, which mustn't get the
     * whole addon (its streams too) skipped.
     */
    fun addonDown(code: Int) = code == 408 || code == 429 || code in 502..504 || code in 520..530

    const val MAX_ATTEMPTS = 3
    private const val FIRST_BACKOFF_MS = 400L

    /**
     * Wait before attempt [attempt] (1 = the first retry): exponential with jitter, or what the
     * server asked for in Retry-After ([retryAfterMs]). Null when that wouldn't fit in [remainingMs]
     * with time left for the request itself.
     */
    fun backoffMs(attempt: Int, remainingMs: Long, retryAfterMs: Long? = null, random: Random = Random.Default): Long? {
        val wait = retryAfterMs ?: (FIRST_BACKOFF_MS shl (attempt - 1)).let { it / 2 + random.nextLong(it / 2 + 1) }
        return wait.takeIf { it + MIN_ATTEMPT_MS <= remainingMs }
    }

    /** Don't start a try with less time left than this: it would only time out. */
    const val MIN_ATTEMPT_MS = 1_500L

    /** Retry-After in seconds (dates aren't used by addons), as ms. */
    fun retryAfterMs(header: String?): Long? = header?.trim()?.toLongOrNull()?.takeIf { it in 0..60 }?.times(1000)

    // --- One request shared by everyone asking for it ------------------------------------------

    /**
     * Identical requests made at the same time (Home and a prefetch asking for the same catalog,
     * two rows sharing one) become one. The request runs in [scope], not in any one caller, so a
     * caller that stops waiting doesn't cancel it for the others; it finishes (and fills the cache).
     */
    class SingleFlight<K, V>(private val scope: CoroutineScope) {
        private val running = HashMap<K, Deferred<V>>()

        suspend fun run(key: K, block: suspend () -> V): V {
            val d = synchronized(running) {
                running[key] ?: scope.async { block() }.also { job ->
                    running[key] = job
                    job.invokeOnCompletion { synchronized(running) { if (running[key] === job) running.remove(key) } }
                }
            }
            return d.await()
        }

        fun inFlight(): Int = synchronized(running) { running.size }
    }

    // --- OkHttp --------------------------------------------------------------------------------

    /** Run [call] without holding a thread, cancelling it when the coroutine is cancelled. */
    suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching { response.use(read) }
                if (cont.isActive) r.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
            }
        })
    }

    /**
     * Network interceptor: an addon answer with no caching headers (Kitsu, many self-hosted addons)
     * is kept on disk for its kind's [Kind.freshMs], so it opens instantly next time and is there
     * to fall back on when the addon is down. Addons that say how long to keep things are left alone.
     */
    private const val EMPTY_PEEK = 4096
    private val EMPTY_LIST = Regex(""""(streams|metas|subtitles)"\s*:\s*\[\s*]""")

    /** A whole reply (under [EMPTY_PEEK] bytes, so it's all there) whose list of results is empty. */
    fun isEmptyAnswer(body: String?): Boolean =
        body != null && body.length < EMPTY_PEEK && EMPTY_LIST.containsMatchIn(body)

    /**
     * The start of the reply as text. A network interceptor sees it as sent, so a gzipped reply
     * (most addons behind Express or Cloudflare) is unpacked here, or it would never look empty.
     */
    private fun peekText(response: Response): String? = runCatching {
        val bytes = response.peekBody(EMPTY_PEEK.toLong()).bytes()
        if (response.header("Content-Encoding").equals("gzip", ignoreCase = true)) {
            // Only a whole (small) reply is unpacked; a cut-off one isn't an empty answer anyway.
            java.util.zip.GZIPInputStream(bytes.inputStream()).use { String(it.readNBytesCompat(EMPTY_PEEK), Charsets.UTF_8) }
        } else String(bytes, Charsets.UTF_8)
    }.getOrNull()

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (out.size() < max) { val n = read(buf, 0, minOf(buf.size, max - out.size())); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }

    object DefaultFreshness : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            val kind = kindOf(chain.request().url.toString())
            if (kind.freshMs <= 0 || response.code != 200) return response
            if (response.header("Cache-Control") != null || response.header("Expires") != null) return response
            // "Nothing (yet)" isn't kept: addons that look up streams in the background answer empty
            // first and have them a minute later, and an empty catalog page is usually a hiccup.
            if (isEmptyAnswer(peekText(response))) return response
            return response.newBuilder()
                .header("Cache-Control", "public, max-age=${kind.freshMs / 1000}")
                .removeHeader("Pragma")
                .build()
        }
    }
}

package app.kinostash.android.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import app.kinostash.android.data.AddonHttp.await
import okhttp3.CacheControl
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** An addon answered with an HTTP error. */
class HttpStatusException(val code: Int) : IOException("HTTP $code")

/** An addon answered, but not with JSON (an error page, a cut-off reply). */
class BrokenReplyException : IOException("Not a valid addon reply")

/** An addon that keeps failing is being skipped for a short while, and nothing was cached to show instead. */
class AddonUnavailableException(key: String) : IOException("Not responding: $key")

/** HTTP client for the Stremio addon protocol (https://github.com/Stremio/stremio-addon-sdk). */
object AddonClient {
    @Volatile var http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // Calls run without holding a thread each (see getJson); allow plenty at once, since one
        // addon (Kitsu) can serve a dozen Home rows.
        .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 16 })
        .addNetworkInterceptor(AddonHttp.DefaultFreshness)
        .build()
        private set

    /**
     * Keep addon responses on disk as long as the addon allows (Cinemeta and Torrentio send
     * Cache-Control; others get a default per kind, see [AddonHttp.DefaultFreshness]), so a title or
     * search opened again loads without the network round trip, and there's something to show when
     * an addon is down.
     */
    fun installCache(dir: java.io.File) {
        http = http.newBuilder().cache(okhttp3.Cache(java.io.File(dir, "addon-http"), 20L * 1024 * 1024)).build()
    }

    /** How each addon has been answering: time limits, skipping one that's down, and Settings' status line. */
    val health = AddonHealth()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = AddonHttp.SingleFlight<String, JSONObject>(scope)

    /** Pull to refresh: answers kept before this aren't reused, so everything is fetched again once. */
    @Volatile var refreshedAt = 0L
        private set

    fun refreshAll(now: Long = System.currentTimeMillis()) { refreshedAt = now }

    /**
     * GET an addon (or other JSON) URL. Identical requests at the same time share one; each kind
     * of request has a time limit (longer for an addon known to be slow), within which a dropped
     * connection or a server hiccup (5xx, 429) is tried again. If it still fails, the last answer
     * kept on disk is used, even an old one, before giving up. An addon that keeps failing is
     * skipped for a short while (see [AddonHealth]).
     * [fresh]: ask the addon even if an answer kept on disk is still fresh, or the addon is being
     * skipped ("Try again", "Check now"); its answer, or failure, updates its record as usual.
     */
    suspend fun getJson(url: String, fresh: Boolean = false): JSONObject {
        val started = System.currentTimeMillis()
        return try {
            flights.run(if (fresh) "fresh|$url" else url) { fetch(url, fresh) }
        } catch (e: CancellationException) {
            // Our caller moved on (a search's time limit): the addon took at least this long.
            AddonHttp.addonKey(url)?.let { health.gaveUpAfter(it, System.currentTimeMillis() - started); health.ended(it) }
            throw e
        } catch (e: Throwable) {
            // Success and failure settle a test call themselves; anything else must not leave the addon skipped.
            AddonHttp.addonKey(url)?.let { health.ended(it) }
            throw e
        }
    }

    private fun offline() = runCatching { !Connectivity.online.value }.getOrDefault(false)

    private class Answer(val code: Int, val body: String?, val retryAfterMs: Long?)

    private suspend fun send(url: String, timeoutMs: Long, cache: CacheControl?): Answer {
        val req = Request.Builder().url(url).header("User-Agent", "Kinostash").apply { cache?.let { cacheControl(it) } }.build()
        val call = http.newCall(req)
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        return call.await { r -> Answer(r.code, if (r.isSuccessful) r.body?.string() else null, AddonHttp.retryAfterMs(r.header("Retry-After"))) }
    }

    /** After pull to refresh, only answers newer than the refresh count as fresh. */
    private fun refreshControl(): CacheControl? {
        val age = System.currentTimeMillis() - refreshedAt
        if (refreshedAt == 0L || age > 60 * 60_000L) return null
        return CacheControl.Builder().maxAge((age / 1000).toInt(), TimeUnit.SECONDS).build()
    }

    private suspend fun fetch(url: String, fresh: Boolean): JSONObject {
        val kind = AddonHttp.kindOf(url)
        val key = AddonHttp.addonKey(url)?.takeIf { kind != AddonHttp.Kind.OTHER }
        // An addon being skipped is still asked when someone explicitly asks again.
        if (key != null && !fresh && !health.allow(key)) return cached(url) ?: throw AddonUnavailableException(key)
        val started = System.currentTimeMillis()
        val deadline = started + (key?.let { health.budget(it, kind.baseMs, kind.maxMs) } ?: kind.baseMs)
        var attempt = 0
        var last: IOException
        while (true) {
            var retryAfter: Long? = null
            val remaining = deadline - System.currentTimeMillis()
            last = try {
                val a = send(url, remaining.coerceAtLeast(AddonHttp.MIN_ATTEMPT_MS), if (fresh) CacheControl.FORCE_NETWORK else refreshControl())
                val elapsed = System.currentTimeMillis() - started
                when {
                    a.code in 200..299 -> {
                        val json = try { JSONObject(a.body ?: "{}") } catch (e: JSONException) { null }
                        if (json != null) { key?.let { health.success(it, elapsed) }; return json }
                        BrokenReplyException()
                    }
                    AddonHttp.retryableStatus(a.code) -> { retryAfter = a.retryAfterMs; HttpStatusException(a.code) }
                    else -> {
                        // The addon is up and said no: not worth a retry.
                        if (key != null && AddonHttp.addonIsUp(a.code)) health.success(key, elapsed)
                        // For a title it doesn't have, that's an answer like any other: nothing here.
                        if (AddonHttp.nothingHere(kind, a.code)) return JSONObject()
                        throw HttpStatusException(a.code)
                    }
                }
            } catch (e: HttpStatusException) {
                throw e
            } catch (e: IOException) {
                e
            }
            attempt++
            if (attempt >= AddonHttp.MAX_ATTEMPTS || offline() || last is BrokenReplyException) break
            val wait = AddonHttp.backoffMs(attempt, deadline - System.currentTimeMillis(), retryAfter) ?: break
            delay(wait)
        }
        key?.let {
            val l = last
            // It answered, only not usefully (a 500 for one catalog, an error page): it's up.
            if ((l is HttpStatusException && !AddonHttp.addonDown(l.code)) || l is BrokenReplyException) health.success(it, System.currentTimeMillis() - started)
            else health.failure(it, describe(l, deadline - started), offline())
        }
        return cached(url) ?: throw last
    }

    /** The last answer kept on disk for [url], however old (up to a week), or null. */
    private suspend fun cached(url: String): JSONObject? = runCatching {
        val a = send(url, 3_000, CacheControl.Builder().onlyIfCached().maxStale(7, TimeUnit.DAYS).build())
        if (a.code == 200) a.body?.let { JSONObject(it) } else null
    }.getOrNull()

    private fun describe(e: IOException, limitMs: Long): String = when (e) {
        is HttpStatusException -> "Server error (HTTP ${e.code})"
        is UnknownHostException, is ConnectException -> "Can't connect"
        is InterruptedIOException -> "No answer within ${(limitMs + 999) / 1000} s"
        else -> e.message ?: "Failed"
    }

    /** Accepts manifest URLs, base URLs and stremio:// links. */
    fun normalizeManifestUrl(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("stremio://")) s = "https://" + s.removePrefix("stremio://")
        if (!s.startsWith("http")) s = "https://$s"
        s = s.trimEnd('/')
        if (!s.endsWith("/manifest.json")) s += "/manifest.json"
        return s
    }

    suspend fun fetchManifest(manifestUrl: String): Addon = parseManifest(manifestUrl, getJson(manifestUrl))

    fun parseManifest(transportUrl: String, m: JSONObject): Addon {
        val types = m.optJSONArray("types").strings()
        val idPrefixes = m.optJSONArray("idPrefixes").strings()
        val resources = mutableMapOf<String, Pair<List<String>, List<String>>>()
        m.optJSONArray("resources")?.let { arr ->
            for (i in 0 until arr.length()) {
                when (val r = arr.get(i)) {
                    is String -> resources[r] = types to idPrefixes
                    is JSONObject -> resources[r.optString("name")] = Pair(
                        r.optJSONArray("types")?.strings() ?: types,
                        r.optJSONArray("idPrefixes")?.strings() ?: idPrefixes,
                    )
                }
            }
        }
        val catalogs = mutableListOf<CatalogDef>()
        m.optJSONArray("catalogs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val extras = c.optJSONArray("extra")
                var search = false
                var required = false
                var genres = emptyList<String>()
                if (extras != null) for (j in 0 until extras.length()) {
                    // Older manifests list extras as plain names ("search").
                    val e = extras.optJSONObject(j) ?: JSONObject().put("name", extras.optString(j))
                    if (e.optString("name") == "search") search = true
                    if (e.optString("name") == "genre") genres = e.optJSONArray("options")?.strings().orEmpty().filter { it.isNotBlank() }.distinct()
                    if (e.optBoolean("isRequired")) required = true
                }
                c.optJSONArray("extraSupported")?.strings()?.let { if ("search" in it) search = true }
                c.optJSONArray("extraRequired")?.strings()?.let { if (it.isNotEmpty()) required = true }
                // Some addons leave the name out or set it to null; fall back to the addon's own name.
                val name = (c.optStr("name") ?: m.optStr("name") ?: c.optString("id")).replace(Regex("\\s+"), " ").trim()
                catalogs += CatalogDef(c.optString("type"), c.optString("id"), name, search, required, genres)
            }
        }
        return Addon(
            transportUrl = transportUrl,
            id = m.optString("id"),
            name = m.optStr("name") ?: m.optString("id"),
            version = m.optString("version"),
            description = m.optString("description"),
            logo = m.optStr("logo"),
            types = types,
            catalogs = catalogs,
            resources = resources,
        )
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun catalogUrl(addon: Addon, c: CatalogDef, search: String? = null, skip: Int = 0, genre: String? = null): String {
        val extra = buildList {
            if (search != null) add("search=${enc(search)}")
            if (genre != null) add("genre=${enc(genre)}")
            if (skip > 0) add("skip=$skip")
        }.joinToString("&")
        return "${addon.baseUrl}/catalog/${c.type}/${enc(c.id)}" + (if (extra.isNotEmpty()) "/$extra" else "") + ".json"
    }

    suspend fun catalog(addon: Addon, c: CatalogDef, search: String? = null, skip: Int = 0, genre: String? = null, fresh: Boolean = false): List<MetaPreview> =
        if (AnimeCatalogs.isOurs(addon)) AnimeCatalogs.page(c, skip, genre) { getJson(it, fresh) }.orEmpty()
        else parseCatalog(c, getJson(catalogUrl(addon, c, search, skip, genre), fresh))

    /**
     * What this catalog page held the last time it loaded, from disk and however old (up to a
     * week), without the network: shown while it loads again, so Home isn't blank on opening.
     */
    suspend fun cachedCatalog(addon: Addon, c: CatalogDef, genre: String? = null): List<MetaPreview>? =
        if (AnimeCatalogs.isOurs(addon)) runCatching { AnimeCatalogs.page(c, 0, genre) { cached(it) } }.getOrNull()
        else cached(catalogUrl(addon, c, genre = genre))?.let { runCatching { parseCatalog(c, it) }.getOrNull() }

    internal fun parseCatalog(c: CatalogDef, json: JSONObject): List<MetaPreview> {
        val arr = json.optJSONArray("metas") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val m = arr.optJSONObject(i) ?: return@mapNotNull null
            val raw = m.optStr("id") ?: return@mapNotNull null
            if (raw.endsWith(":no-content")) return@mapNotNull null // TMDB addon's "nothing here" placeholder
            // Prefer the IMDb id when an addon (e.g. TMDB) gives one: streams, watched marks and Stremio sync all use it.
            val id = m.optStr("imdb_id")?.takeIf { !raw.startsWith("tt") && it.startsWith("tt") } ?: raw
            val anime = c.type == "anime" || AnimeIds.isAnime(raw)
            MetaPreview(
                id, m.optString("type", c.type).let { if (it == "anime") "series" else it }, m.optString("name"), m.optStr("poster"), m.optStr("releaseInfo"),
                m.optStr("imdbRating")?.takeIf { (it.toDoubleOrNull() ?: 1.0) > 0.0 }, // "0.0" = not rated yet
                released = m.optStr("released"), anime = anime,
            )
        }
    }

    suspend fun meta(addon: Addon, type: String, id: String, fresh: Boolean = false): MetaDetail? {
        val m = getJson("${addon.baseUrl}/meta/$type/${enc(id)}.json", fresh = fresh).optJSONObject("meta") ?: return null
        val videos = mutableListOf<Video>()
        m.optJSONArray("videos")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val season = if (v.has("season")) v.optInt("season") else null
                val episode = if (v.has("episode")) v.optInt("episode") else if (v.has("number")) v.optInt("number") else null
                videos += Video(
                    id = v.optString("id"),
                    title = v.optStr("name") ?: v.optStr("title") ?: episode?.let { "Episode $it" } ?: "Video",
                    season = season,
                    episode = episode,
                    released = v.optStr("released"),
                    thumbnail = v.optStr("thumbnail"),
                    overview = (v.optStr("overview") ?: v.optStr("description"))?.trim()?.takeIf { it.isNotEmpty() },
                    imdbId = v.optStr("imdb_id")?.takeIf { it.startsWith("tt") && v.has("imdbSeason") && v.has("imdbEpisode") }?.let { "$it:${v.optInt("imdbSeason")}:${v.optInt("imdbEpisode")}" },
                )
            }
        }
        videos.sortWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
        // Lists are keyed by video id; some addons repeat entries.
        val unique = videos.distinctBy { it.id }
        videos.clear(); videos.addAll(unique)
        // ("France, Germany", or a list of them.)
        val countries = (m.optJSONArray("country")?.strings() ?: m.optStr("country")?.split(',').orEmpty()).map { it.trim() }.filter { it.isNotEmpty() }
        val guess = countries.isEmpty() && (type == "anime" || AnimeIds.isAnime(id))
        return MetaDetail(
            id = m.optString("id", id),
            type = m.optString("type", type),
            name = m.optString("name"),
            poster = m.optStr("poster"),
            background = m.optStr("background"),
            logo = m.optStr("logo"),
            description = m.optStr("description"),
            releaseInfo = m.optStr("releaseInfo") ?: m.optStr("year"),
            runtime = m.optStr("runtime"),
            genres = m.optJSONArray("genres").strings(),
            imdbRating = m.optStr("imdbRating"),
            videos = videos,
            status = m.optStr("status"),
            cast = m.optJSONArray("cast").strings(),
            director = m.optJSONArray("director").strings(),
            // Cinemeta: trailerStreams [{ytId}] or the older trailers [{source, type}].
            trailerYt = m.optJSONArray("trailerStreams")?.optJSONObject(0)?.optStr("ytId")
                ?: m.optJSONArray("trailers")?.let { t -> (0 until t.length()).mapNotNull { t.optJSONObject(it) }.firstOrNull { it.optString("type", "Trailer") == "Trailer" }?.optStr("source") },
            // Cinemeta: people watching now on Trakt, which compares films with series; its own figure
            // (higher for series across the board) decides where Trakt has nothing.
            popularity = (m.optJSONObject("popularities")?.optDouble("trakt", 0.0) ?: 0.0) + m.optDouble("popularity", 0.0),
            imdbId = m.optStr("imdb_id")?.takeIf { it.startsWith("tt") },
            countries = if (guess) listOf(if (ChineseNames.isOne(m.optString("name"))) "China" else "Japan") else countries,
            countriesGuessed = guess,
        )
    }

    suspend fun streams(addon: Addon, type: String, id: String, fresh: Boolean = false): List<StreamItem> {
        val arr = getJson("${addon.baseUrl}/stream/$type/${enc(id)}.json", fresh).optJSONArray("streams") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val s = arr.optJSONObject(i) ?: return@mapNotNull null
            val hints = s.optJSONObject("behaviorHints")
            val address = s.optStr("url")
            // Where else it can be watched, for a stream that's nothing but that.
            val page = if (address != null || s.optStr("infoHash") != null) null else (s.optStr("externalUrl") ?: s.optStr("ytId")?.let { "https://www.youtube.com/watch?v=$it" })?.takeIf { p -> PAGES.any { p.startsWith(it, ignoreCase = true) } }
            // Some addons have a magnet where a video's address goes.
            val magnet = address?.takeIf { it.startsWith("magnet:", ignoreCase = true) }?.let { TitleLinks.read(it)?.copy }
            StreamItem(
                addonName = addon.name,
                name = s.optString("name").replace('\n', ' ').trim(),
                description = s.optStr("description") ?: s.optString("title"),
                infoHash = s.optStr("infoHash")?.lowercase() ?: magnet?.infoHash,
                fileIdx = if (s.has("fileIdx") && !s.isNull("fileIdx")) s.optInt("fileIdx") else null,
                url = address.takeIf { magnet == null },
                trackers = s.optJSONArray("sources").strings()
                    .filter { it.startsWith("tracker:") || it.startsWith("udp://") || it.startsWith("http") } + magnet?.trackers.orEmpty().map { "tracker:$it" },
                filename = hints?.optStr("filename"),
                groups = listOfNotNull(hints?.optStr("bingeGroup")?.takeIf { it.isNotBlank() }),
                videoSize = hints?.optLong("videoSize")?.takeIf { it > 0 },
                headers = headers(hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")),
                subtitles = subtitles(s.optJSONArray("subtitles")),
                page = page, tvPage = if (page != null) s.optStr("androidTvUrl")?.takeIf { it != page } else null,
            )
        }
    }

    private val PAGES = listOf("https://", "http://", "stremio://")

    /** (What can't be sent as a header is left out.) */
    private fun headers(o: JSONObject?): Map<String, String> = o?.keys()?.asSequence().orEmpty().mapNotNull { name ->
        val value = o!!.optStr(name) ?: return@mapNotNull null
        if (name.isNotEmpty() && name.all { it.isLetterOrDigit() && it.code < 128 || it in "-_" } && value.all { it.code in 32..126 }) name to value else null
    }.toMap()

    private fun subtitles(a: org.json.JSONArray?): List<SubtitleItem> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.mapNotNull { s ->
        val url = s.optStr("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
        SubtitleItem(s.optStr("id") ?: url, url, app.kinostash.android.player.languageCode(s.optStr("lang") ?: "und"))
    }

    /** [extra]: "videoHash=…&videoSize=…&filename=…" (see VideoHash), so subtitles timed for this exact file come first. */
    suspend fun subtitles(addon: Addon, type: String, id: String, extra: String = ""): List<SubtitleItem> {
        val path = if (extra.isBlank()) "${enc(id)}.json" else "${enc(id)}/$extra.json"
        val arr = getJson("${addon.baseUrl}/subtitles/$type/$path").optJSONArray("subtitles") ?: return emptyList()
        // OpenSubtitles marks how each one matched ("m": "h" = by the file's hash, i.e. timed for this copy): those first.
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.sortedBy { if (it.optString("m") == "h") 0 else 1 }.mapNotNull { s ->
            val url = s.optStr("url") ?: return@mapNotNull null
            SubtitleItem(
                s.optString("id", url), url, app.kinostash.android.player.languageCode(s.optString("lang", "und")),
                release = s.optStr("movieReleaseName")?.let { r -> s.optStr("releaseGroup")?.takeIf { it.isNotBlank() && !r.endsWith("-$it", ignoreCase = true) }?.let { "$r-$it" } ?: r }
                    ?: listOf("releaseName", "release", "title").firstNotNullOfOrNull { s.optStr(it) }
                    ?: s.optStr("id")?.takeIf { app.kinostash.android.player.SubtitleFit.read(it).source != null },
                file = listOf("subtitleFileName", "SubFileName", "fileName", "filename").firstNotNullOfOrNull { s.optStr(it) },
                byFingerprint = s.optString("m") == "h",
            )
        }
    }
}

internal fun JSONObject.optStr(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }

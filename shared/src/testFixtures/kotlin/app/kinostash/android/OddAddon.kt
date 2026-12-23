package app.kinostash.android

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * An addon as addons can be: names missing, numbers as text and text as numbers, the same title twice, episodes
 * without a season, answers that aren't JSON or don't come. What it says to a question depends on [seed] only.
 */
class OddAddon(private val seed: Int) : AutoCloseable {
    private val server = MockWebServer()
    val url: String get() = server.url("/manifest.json").toString()
    @Volatile var calm = false

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = reply(URLDecoder.decode(request.path.orEmpty(), "UTF-8"))
        }
        server.start()
    }
    override fun close() { runCatching { server.shutdown() } }

    private fun <T> Random.of(vararg any: T): T = any[nextInt(any.size)]
    private fun Random.name(): Any? = of("The Film", "A Show", "", null, " ", "X".repeat(300), "عنوان الفيلم الطويل", "映画\nタイトル", "🎬🍿", 1917, "The Film", "Ünïcödé & <b>tags</b>", "null")
    private fun Random.id(type: String): Any? = when (nextInt(12)) {
        0 -> ""; 1 -> null; 2 -> "tt0000001"; 3 -> "kitsu:${nextInt(5)}"; 4 -> "tmdb:${nextInt(5)}"; 5 -> "odd id/with ?&#%"; 6 -> 12345; else -> "tt${1000000 + nextInt(40)}${if (type == "x") "x" else ""}"
    }
    private fun Random.date(): Any? = of("2020-01-01T00:00:00.000Z", "2031-05-05T00:00:00.000Z", "2020-01-01", "", null, "soon", 0, "0000-00-00", "2026-12-24T10:00:00.000Z", "2026-12-23T01:00:00Z", 1700000000000L)
    private fun Random.year(): Any? = of("2020", "2019-", "2019–2023", 2020, "", null, "N/A", "2020-2019")
    private fun Random.picture(): Any? = of(null, "", "https://127.0.0.1:1/none.jpg", 5, "data:image/png;base64,AAAA", "not a link", server.url("/pic.png").toString())
    private fun arr(l: List<Any?>) = JSONArray().apply { l.forEach { put(it ?: JSONObject.NULL) } }
    private fun obj(vararg p: Pair<String, Any?>) = JSONObject().apply { p.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

    private fun Random.preview(type: String): Any? = when (nextInt(30)) {
        0 -> null; 1 -> 5; 2 -> obj(); 3 -> "text"
        else -> obj(
            "id" to id(type), "type" to of(type, type, type, "movie", "series", "", null, "anime", "tv"), "name" to name(), "poster" to picture(), "releaseInfo" to year(), "imdbRating" to of("8.1", 8.1, "N/A", "", null, "11", -1),
            "genres" to of(null, arr(listOf("Drama", "Drama", null, 5)), "Drama"), "description" to of(null, "", "Long. ".repeat(200)), "background" to picture(), "logo" to picture(), "released" to date(), "runtime" to of("120 min", 120, null, "", "N/A"),
        )
    }

    private fun Random.video(show: String, n: Int): Any? = when (nextInt(25)) {
        0 -> null; 1 -> obj(); 2 -> 7
        else -> obj(
            "id" to of("$show:1:$n", "$show:1:$n", "$show:1:$n", "$show:1:1", "", null, "$show:$n"), "season" to of(1, 1, 1, 2, 0, "1", null, -1, 99), "episode" to of(n, n, n, "$n", null, 0, 1.5, 1), "number" to of(n, null),
            "name" to name(), "title" to name(), "released" to date(), "thumbnail" to picture(), "overview" to of(null, "", "Story. ".repeat(80)), "imdb_id" to of(null, show, ""),
        )
    }

    private fun Random.details(type: String, id: String): JSONObject = obj(
        "id" to of(id, id, id, "", null, "other"), "type" to of(type, type, type, null, "movie"), "name" to name(), "poster" to picture(), "background" to picture(), "logo" to picture(), "releaseInfo" to year(), "released" to date(),
        "description" to of(null, "", "Long. ".repeat(300)), "runtime" to of("120 min", 120, null, "", "N/A", "2h"), "imdbRating" to of("8.1", 9, "", null, "N/A"), "genres" to of(null, arr(listOf("Drama", "Drama", "", null)), "Drama", arr(emptyList())),
        "genre" to of(null, arr(listOf("Action"))), "cast" to of(null, arr(listOf("Somebody", "Somebody", "", null)), "Somebody"), "director" to of(null, "One", arr(listOf("One"))), "country" to of(null, "", "USA"), "status" to of(null, "Ended", "Continuing", 3),
        "trailers" to of(null, arr(listOf(obj("source" to "abc", "type" to "Trailer"), obj(), null)), arr(emptyList())), "trailerStreams" to of(null, arr(listOf(obj("ytId" to "abc", "title" to null), null))),
        "links" to of(null, arr(listOf(obj("name" to "Drama", "category" to "Genres", "url" to ""), obj(), null))), "behaviorHints" to of(null, obj("defaultVideoId" to id), obj("defaultVideoId" to null), "x"), "popularity" to of(null, "1.5", 2),
        "videos" to when (nextInt(8)) {
            0 -> null; 1 -> arr(emptyList()); 2 -> obj(); 3 -> arr((1..1200).map { obj("id" to "$id:1:$it", "season" to 1, "episode" to it, "name" to "Episode $it", "released" to "2020-01-01T00:00:00.000Z") }); 4 -> arr(listOf(null, null))
            else -> arr((1..nextInt(1, 40)).map { video(id, it) })
        },
    )

    private fun Random.stream(): Any? = when (nextInt(22)) {
        0 -> null; 1 -> obj(); 2 -> 3; 3 -> obj("externalUrl" to "https://example.org/watch", "name" to "Elsewhere"); 4 -> obj("ytId" to "abc"); 5 -> obj("name" to "No link", "title" to "x"); 6 -> obj("infoHash" to "", "name" to "x"); 7 -> obj("infoHash" to "nothex", "name" to "1080p"); 8 -> obj("url" to "", "name" to "1080p")
        else -> obj(
            *(if (nextBoolean()) arrayOf("infoHash" to "%040x".format(nextInt(1, 30)), "fileIdx" to of(0, 1, null, "2", -1)) else arrayOf("url" to of(server.url("/film.mkv").toString(), "https://127.0.0.1:1/x.mp4", "magnet:?xt=urn:btih:abc", "http://"))),
            "name" to of("Odd 1080p", "Odd\n4k HDR DV", "", null, 5, "Odd 480p", "X".repeat(400)),
            "title" to of("Film.2020.1080p.BluRay.x264-GRP\n👤 12 💾 1.6 GB ⚙️ X", "👤 99999999999999 💾 ,,, GB", "", null, "👤 0 💾 0 GB", "💾 4.2 GiB", "Line\n".repeat(60)), "description" to of(null, "👤 5"),
            "behaviorHints" to of(null, obj("filename" to of("a.mkv", null, "", 5), "videoSize" to of(0, -1, "123", 5_000_000_000L, null), "bingeGroup" to of(null, "g")), "x", obj("notWebReady" to true, "proxyHeaders" to of(null, obj("request" to null), obj("request" to obj("Referer" to null, "X" to 5))))),
            "sources" to of(null, arr(listOf("tracker:udp://x", null, 5)), "x"), "subtitles" to of(null, arr(listOf(null, obj(), obj("url" to "x", "lang" to null)))),
        )
    }

    private fun reply(path: String): MockResponse {
        val r = Random(seed * 31 + path.hashCode())
        fun json(o: Any) = MockResponse().setBody(o.toString()).addHeader("Content-Type", "application/json")
        if (path == "/manifest.json") return json(manifest(r))
        if (path.startsWith("/film")) return MockResponse().setResponseCode(404)
        if (!calm) when (r.nextInt(22)) {
            0 -> return MockResponse().setResponseCode(404); 1 -> return MockResponse().setResponseCode(500); 2 -> return MockResponse().setBody("<html>Just a moment…</html>"); 3 -> return MockResponse().setBody("")
            4 -> return json(JSONArray()); 5 -> return json(JSONObject()); 6 -> return MockResponse().setBody("{\"metas\":[").setHeadersDelay(300, TimeUnit.MILLISECONDS); 7 -> return json(obj("metas" to null, "meta" to null, "streams" to null))
        }
        val part = path.removePrefix("/").split('/'); val type = part.getOrElse(1) { "movie" }; val id = part.getOrElse(2) { "" }.removeSuffix(".json")
        val body = when (part[0]) {
            "catalog" -> obj("metas" to if ("skip=" in path && r.nextInt(3) > 0) JSONArray() else arr((0 until r.of(0, 1, 3, 20, 60)).map { r.preview(type) }))
            "meta" -> obj("meta" to r.details(type, id))
            "stream" -> obj("streams" to arr((0 until r.of(0, 1, 5, 40)).map { r.stream() }))
            "subtitles" -> obj("subtitles" to arr((0 until r.of(0, 5, 30)).map { r.of(null, obj(), obj("id" to 5, "url" to server.url("/srt/$it").toString(), "lang" to r.of("eng", null, "", "x", "English")), obj("url" to null)) }))
            else -> return MockResponse().setResponseCode(404)
        }
        return json(body).setHeadersDelay(r.of(0L, 0L, 20L, 400L), TimeUnit.MILLISECONDS)
    }

    private fun manifest(r: Random) = obj(
        "id" to "test.odd", "version" to "1", "name" to "Odd", "description" to null, "types" to arr(listOf("movie", "series", "anime", "tv")), "resources" to arr(listOf("catalog", "meta", "stream", "subtitles")), "idPrefixes" to null,
        "catalogs" to arr(
            listOf("movie", "series", "movie", "anime", "series", "tv", "movie").mapIndexed { i, t ->
                obj(
                    "type" to t, "id" to if (i == 2) "odd0" else "odd$i", "name" to r.of("Top", "", null, "Popular", "Top"),
                    "extra" to r.of(null, arr(listOf(obj("name" to "search"), obj("name" to "genre", "options" to arr(listOf("Action", "Action", "", null, "Drama"))), obj("name" to "skip"))), arr(listOf(obj("name" to "search", "isRequired" to true), null, obj()))),
                    "genres" to r.of(null, arr(listOf("Action", "Action"))),
                )
            } + listOf(obj(), null, obj("type" to "movie", "id" to "s", "name" to "Search", "extra" to arr(listOf(obj("name" to "search", "isRequired" to true))))),
        ),
    )
}

package app.kinostash.android

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Addons for tests (phone, TV and desktop): they answer what they're told to, in their own time, or not at all. */
class FakeAddons : AutoCloseable {
    private val server = MockWebServer()
    private val addons = LinkedHashMap<String, FakeAddon>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = URLDecoder.decode(request.path.orEmpty(), "UTF-8")
                val addon = addons[path.removePrefix("/").substringBefore('/')] ?: return MockResponse().setResponseCode(404)
                return addon.reply(path.removePrefix("/${addon.name}"))
            }
        }
        server.start()
        app.kinostash.android.data.TitleFinder.animeAddon = null // the real one isn't asked
    }

    operator fun get(name: String) = addons.getValue(name)

    /** An addon with this [manifest] (its name, id and types are filled in). */
    fun addon(name: String, manifest: String) = FakeAddon(
        name, server.url("/$name/manifest.json").toString(),
        JSONObject(manifest).put("id", "test.$name").put("name", name).put("version", "1").put("types", JSONArray(listOf("movie", "series"))),
    ).also { addons[name] = it }

    /** A catalog addon with one searchable catalog per entry in [catalogs] ("movie/top"), and details. */
    fun catalogs(name: String, vararg catalogs: String) = addon(
        name,
        JSONObject().put("resources", JSONArray(listOf("catalog", "meta"))).put("catalogs", JSONArray(catalogs.map { c ->
            JSONObject().put("type", c.substringBefore('/')).put("id", c.substringAfter('/')).put("name", c.substringAfter('/'))
                .put("extra", JSONArray().put(JSONObject().put("name", "search").put("isRequired", true)))
        })).toString(),
    )

    fun streams(name: String) = addon(name, """{"resources":["stream"],"catalogs":[]}""")

    /** These addons and no others are installed. */
    fun install() {
        // (Someone who has addons but not TorrentsDB gets that once, when the app opens: a real one, over the network.)
        Core.device.prefs("addon_repo").edit().putBoolean("bundled_torrentsdb", true).commit()
        Core.addons.replaceAll(addons.values.map { it.url to it.manifest })
    }

    /** As on a first launch: no addon is installed yet, and [these] are the ones to begin with. */
    fun firstLaunch(vararg these: FakeAddon) {
        Core.addons.addons.value.forEach(Core.addons::remove)
        app.kinostash.android.data.AddonRepository.firstAddons = these.map { it.url }
        Core.device.prefs("addon_repo").edit().clear().commit()
    }

    override fun close() {
        app.kinostash.android.data.AddonRepository.firstAddons = app.kinostash.android.data.AddonRepository.DEFAULT_ADDONS
        runCatching { server.shutdown() } // an answer still being held back is no problem
    }

    class FakeAddon(val name: String, val url: String, val manifest: JSONObject) {
        /** Path (after the addon's address) to how long the answer takes, and the answer. */
        private val answers = Collections.synchronizedMap(HashMap<String, Pair<Long, String>>())
        /** What it was asked, in order. */
        val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
        @Volatile var down = false
        /** Its server stumbles over the next so many streams it's asked for (each try counts). */
        val stumbles = java.util.concurrent.atomic.AtomicInteger()
        /** How long it takes to introduce itself. */
        @Volatile var manifestAfterMs = 0L
        /** It introduces itself once this is open. */
        @Volatile var manifestGate: java.util.concurrent.CountDownLatch? = null

        fun answer(path: String, body: String, afterMs: Long = 0) { answers[path] = afterMs to body }

        /** Results for a search in one of its catalogs ("movie/top"): id, name and year each. */
        fun finds(catalog: String, query: String, vararg titles: Triple<String, String, String>, afterMs: Long = 0) = answer(
            "/catalog/$catalog/search=$query.json",
            JSONObject().put("metas", JSONArray(titles.map { (id, name, year) ->
                JSONObject().put("id", id).put("type", catalog.substringBefore('/')).put("name", name).put("releaseInfo", year)
            })).toString(), afterMs,
        )

        fun details(type: String, id: String, name: String, watchers: Int = 0, afterMs: Long = 0, videos: List<JSONObject> = emptyList()) = answer(
            "/meta/$type/$id.json",
            JSONObject().put("meta", JSONObject().put("id", id).put("type", type).put("name", name).put("videos", JSONArray(videos))
                .put("popularity", 1.5).put("popularities", JSONObject().put("trakt", watchers))).toString(), afterMs,
        )

        /** A film's details as Cinemeta has them: with a poster, a cast and genres (an episode's id gets an answer too, without those). */
        fun film(id: String, name: String, year: String, afterMs: Long = 0) = answer(
            "/meta/movie/$id.json",
            JSONObject().put("meta", JSONObject().put("id", id).put("type", "movie").put("name", name).put("releaseInfo", year)
                .put("poster", "https://example.org/$id.jpg").put("cast", JSONArray(listOf("Somebody"))).put("genres", JSONArray(listOf("Drama")))).toString(), afterMs,
        )

        /** Streams for a film or an episode: names with a quality in them ("Quick 480p"), and how many people share each. */
        fun has(type: String, id: String, vararg streams: Pair<String, Int>, afterMs: Long = 0) =
            hasSized(type, id, *streams.map { (n, seeders) -> Triple(n, seeders, "2 GB") }.toTypedArray(), afterMs = afterMs)

        /** The same, and how big each is: "850 MB". */
        fun hasSized(type: String, id: String, vararg streams: Triple<String, Int, String>, afterMs: Long = 0) = answer(
            "/stream/$type/$id.json",
            JSONObject().put("streams", JSONArray(streams.map { (n, seeders, size) ->
                JSONObject().put("name", n).put("title", "$n.mkv\n👤 $seeders 💾 $size")
                    .put("infoHash", java.security.MessageDigest.getInstance("SHA-1").digest(n.toByteArray()).joinToString("") { "%02x".format(it) })
            })).toString(), afterMs,
        )

        internal fun reply(path: String): MockResponse {
            asked += path
            if (down || (path.startsWith("/stream/") && stumbles.getAndUpdate { maxOf(0, it - 1) } > 0)) return MockResponse().setResponseCode(504)
            if (path == "/manifest.json") manifestGate?.await(30, TimeUnit.SECONDS)
            val (wait, body) = if (path == "/manifest.json") manifestAfterMs to manifest.toString() else answers[path] ?: return MockResponse().setResponseCode(404)
            return MockResponse().setBody(body).addHeader("Content-Type", "application/json").addHeader("Cache-Control", "no-store")
                .setBodyDelay(wait, TimeUnit.MILLISECONDS)
        }
    }

    companion object {
        /** An episode as Cinemeta lists it. */
        fun episode(show: String, season: Int, number: Int, title: String = "Episode $number", released: String = "2020-01-0${number.coerceIn(1, 9)}T00:00:00.000Z"): JSONObject =
            JSONObject().put("id", "$show:$season:$number").put("season", season).put("episode", number).put("name", title).put("released", released)
    }
}

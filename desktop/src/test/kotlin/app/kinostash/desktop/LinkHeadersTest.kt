package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.FakeServer
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.groups.streamFrom
import app.kinostash.android.groups.streamJson
import app.kinostash.android.player.iso3
import app.kinostash.android.player.languageCode
import app.kinostash.android.player.languageDisplayName
import app.kinostash.android.player.with
import app.kinostash.android.server.LinkRelay
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.server.address
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI

/** Links whose server wants certain headers, subtitles that come with a copy, and the languages they're in. */
class LinkHeadersTest {
    private val addons = FakeAddons()
    @Before fun setUp() { Core.init(TestPlatform("headers")); OfflineDownloads.init(); Core.server = FakeServer() }
    @After fun tearDown() = addons.close()

    /** A site that hands out nothing without the right headers, and writes down what it's asked. */
    private inner class Site : AutoCloseable {
        val asked: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val film = ByteArray(300_000) { (it * 7).toByte() }
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base get() = "http://127.0.0.1:${server.address.port}"
        init {
            server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            server.createContext("/") { x ->
                val h = x.requestHeaders; val path = x.requestURI.toString()
                asked += path
                val body = when {
                    h.getFirst("Referer") != "https://site.example/watch?v=1&t=2" || h.getFirst("X-Key") != "100% s3cret" -> null
                    path.startsWith("/moved") -> { x.responseHeaders.add("Location", "$base/new/place/list.m3u8"); x.sendResponseHeaders(302, -1); x.close(); return@createContext }
                    x.requestURI.path.endsWith(".m3u8") -> "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin?a=1\"\n#EXTINF:4,\nseg%20one.ts?b=2\r\n#EXTINF:4,\n/abs/two.ts\n#EXTINF:4,\n$base/other/three.ts?x=%2F\n".toByteArray()
                    path.endsWith(".mpd") -> "<MPD xmlns=\"http://www.w3.org/2001/XMLSchema\"><BaseURL>$base/dash/</BaseURL><S media=\"$base/v/1.m4s\" initialization=\"init.mp4\"/></MPD>".toByteArray()
                    path.endsWith(".vtt") -> "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nSOUS-TITRE\n".toByteArray()
                    else -> film
                }
                val r = Regex("bytes=(\\d+)-(\\d*)").find(h.getFirst("Range").orEmpty())
                if (body == null) { x.sendResponseHeaders(403, -1); x.close(); return@createContext }
                val from = r?.groupValues?.get(1)?.toInt() ?: 0; val to = r?.groupValues?.get(2)?.toIntOrNull() ?: (body.size - 1)
                x.responseHeaders.add("Content-Type", if (x.requestURI.path.endsWith("m3u8")) "application/vnd.apple.mpegurl" else "video/mp4")
                if (r != null) x.responseHeaders.add("Content-Range", "bytes $from-$to/${body.size}")
                x.sendResponseHeaders(if (r != null) 206 else 200, if (x.requestMethod == "HEAD") -1 else to - from + 1L)
                if (x.requestMethod != "HEAD") runCatching { x.responseBody.write(body, from, to - from + 1) }
                x.close()
            }
            server.start()
        }
        override fun close() = server.stop(0)
    }

    private val headers = mapOf("Referer" to "https://site.example/watch?v=1&t=2", "X-Key" to "100% s3cret")
    private fun get(url: String, range: String? = null, method: String = "GET") = (URI(url).toURL().openConnection() as HttpURLConnection).run {
        requestMethod = method; if (range != null) setRequestProperty("Range", range)
        val code = responseCode
        Triple(code, if (code < 400) inputStream.use { it.readBytes() } else ByteArray(0), headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.first() })
    }

    @Test fun aLinkThatWantsHeaders() = Site().use { site ->
        val link = StreamItem("A", "x", "", null, null, "${site.base}/a%20dir/film%2B1.mkv?token=a%2Fb&x=100%25", emptyList(), null)
        assertEquals("without them", 403, get(link.url!!).first)
        runBlocking {
            assertEquals("one that doesn't want any is asked itself", link.url, link.address())
            assertTrue(link.copy(infoHash = "abc", url = null).address()!!.startsWith("${ServerUrls.base}/abc/-1"))
        }
        val here = runBlocking { link.copy(headers = headers).address()!! }
        site.asked.clear()
        assertTrue(here.startsWith("http://127.0.0.1:") && "film%2B1.mkv?token=" in here)
        get(here).let { (code, body, h) -> assertEquals(200, code); assertTrue(body.contentEquals(site.film)); assertEquals("300000", h["content-length"]) }
        assertEquals("asked for exactly as it was", listOf("/a%20dir/film%2B1.mkv?token=a%2Fb&x=100%25"), site.asked)
        get(here, "bytes=1000-1999").let { (code, body, h) -> assertEquals(206, code); assertTrue(body.contentEquals(site.film.copyOfRange(1000, 2000))); assertEquals("bytes 1000-1999/300000", h["content-range"]) }
        assertEquals(200, get(here, method = "HEAD").first)
        // Only for who has the address, and only for that.
        assertEquals(404, get(here.replace(Regex("/[0-9a-f]{32}/"), "/" + "0".repeat(32) + "/")).first)
        assertEquals("the wrong headers are the site's business", 403, get(LinkRelay.address(link.url!!, mapOf("Referer" to "x"))).first)
        assertEquals(502, get(LinkRelay.address("http://127.0.0.1:9/x.mkv", headers)).first)
        // Several at once.
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        (0 until 40).map { n -> pool.submit<Boolean> { get(here, "bytes=${n * 5000}-${n * 5000 + 4999}").second.contentEquals(site.film.copyOfRange(n * 5000, n * 5000 + 5000)) } }.forEach { assertTrue(it.get()) }
        pool.shutdown()
    }

    @Test fun soDoThePiecesOfAVideo() = Site().use { site ->
        for (path in listOf("/hls/list.m3u8?t=1", "/moved")) {
            val lines = String(get(LinkRelay.address(site.base + path, headers)).second).lines().filter { it.isNotBlank() }
            assertEquals(8, lines.size)
            val pieces = lines.filter { !it.startsWith("#") } + Regex("URI=\"(.*)\"").find(lines[1])!!.groupValues[1]
            site.asked.clear()
            for (p in pieces) { assertTrue(p, p.startsWith("http://127.0.0.1:")); assertEquals(p, 200, get(p).first) }
            val dir = if (path == "/moved") "/new/place" else "/hls"
            assertEquals(listOf("$dir/seg%20one.ts?b=2", "/abs/two.ts", "/other/three.ts?x=%2F", "$dir/key.bin?a=1"), site.asked)
        }
        val map = String(get(LinkRelay.address("${site.base}/dash/film.mpd", headers)).second)
        assertTrue(map, "xmlns=\"http://www.w3.org/2001/XMLSchema\"" in map && "initialization=\"init.mp4\"" in map)
        assertEquals(200, get(Regex("<BaseURL>(.*)</BaseURL>").find(map)!!.groupValues[1] + "init.mp4").first)
        assertEquals(200, get(Regex("media=\"(.*?)\"").find(map)!!.groupValues[1]).first)
    }

    @Test fun downloadedWithItsSubtitles() = Site().use { site ->
        Core.settings.subtitleLanguage = "fr"
        val link = StreamItem("A", "A 1080p", "", null, null, "${site.base}/a/film.mkv?t=1", emptyList(), "film.mkv", headers = headers, subtitles = listOf(SubtitleItem("1", "${site.base}/a/fr.vtt", "fre")))
        val engine = object : DownloadEngine() {
            override fun networkAllowed() = true
            override fun onIdle() = false
            override fun onActive(active: List<DownloadItem>) {}
            override fun onFinished(title: String) {}
        }
        val item = OfflineDownloads.enqueue(link, DownloadMeta("Film", null, "movie", "tt8202", "tt8202", "Film", null, null, null))!!
        fun now() = OfflineDownloads.store.get(item.id)!!
        try {
            engine.ensureRunning()
            val end = System.currentTimeMillis() + 30_000
            while (now().status !in setOf(DownloadStatus.COMPLETED, DownloadStatus.FAILED) || OfflineSubtitles.saved(item.id).isEmpty()) { assertTrue("${now()}", System.currentTimeMillis() < end); Thread.sleep(50) }
            assertEquals(null, now().error)
            assertTrue(java.io.File(now().filePath!!).readBytes().contentEquals(site.film))
            assertTrue(OfflineSubtitles.hasSaved(item.id, "fr"))
        } finally { runBlocking { engine.standDown() }; OfflineDownloads.store.remove(item.id) }
    }

    @Test fun whatAnAddonSends() {
        val a = addons.streams("A")
        a.answer("/stream/movie/tt8201.json", """{"streams":[{"name":"A 1080p","url":"https://cdn.example/film.m3u8","subtitles":[{"id":"1","url":"https://cdn.example/en.vtt","lang":"English (CC)"},{"url":"https://cdn.example/fr.vtt","lang":"fre"},{"id":"3","lang":"eng"}],
            "behaviorHints":{"notWebReady":true,"proxyHeaders":{"request":{"Referer":"https://site.example/","User-Agent":"Mozilla/5.0","Bad Name":"x","X-Bad":"a\\nb"}}}}]}""".replace("\\\\n", "\\n"))
        addons.install()
        val s = runBlocking { Core.addons.streams("movie", "tt8201") }.single()
        assertEquals(mapOf("Referer" to "https://site.example/", "User-Agent" to "Mozilla/5.0"), s.headers)
        assertEquals(listOf("eng" to "https://cdn.example/en.vtt", "fre" to "https://cdn.example/fr.vtt"), s.subtitles.map { it.lang to it.url })
        assertEquals("written down and read again", s, streamFrom(JSONObject(streamJson(s).toString())))
        // The same link from another addon, which doesn't say all that.
        val both = StreamAggregator.aggregate(listOf(s.copy(addonName = "B", headers = emptyMap(), subtitles = emptyList(), filename = "film.m3u8"), s)).single()
        assertEquals(s.headers, both.headers); assertEquals(s.subtitles, both.subtitles)
        val d = DownloadItem("x", "Film", "", null, "movie", "tt8201", "tt8201", s.url!!, null, null, null, headers = s.headers, subs = s.subtitles)
        assertEquals(d, DownloadItem.fromJson(JSONObject(d.toJson().toString())))
    }

    @Test fun subtitlesOfTheCopyThatsOn() {
        fun sub(n: String) = SubtitleItem(n, "https://x/$n", "eng")
        fun copy(vararg subs: String) = StreamItem("A", "x", "", null, null, "https://x/${subs.toList()}", emptyList(), null, subtitles = subs.map(::sub))
        val first = listOf(sub("addon")).with(copy("a1", "a2"))
        assertEquals(listOf("a1", "a2", "addon"), first.map { it.id })
        assertEquals(listOf("b1", "addon"), first.with(copy("b1"), before = copy("a1", "a2")).map { it.id })
        assertEquals(listOf("addon"), first.with(copy(), before = copy("a1", "a2")).map { it.id })
    }

    /** The languages in Settings, and what OpenSubtitles and the tracks of an MKV call them. */
    @Test fun aLanguageByAnyOfItsCodes() {
        for ((mine, theirs) in mapOf("en" to "eng", "es" to "spa", "fr" to "fre", "de" to "ger", "it" to "ita", "pt" to "pob", "ru" to "rus", "ar" to "ara", "hi" to "hin", "ur" to "urd", "tr" to "tur",
            "nl" to "dut", "pl" to "pol", "sv" to "swe", "ja" to "jpn", "ko" to "kor", "zh" to "chi", "id" to "ind", "fa" to "per", "bn" to "ben", "el" to "gre", "cs" to "cze", "ro" to "rum", "sr" to "scc"))
            assertTrue("$theirs is $mine", OfflineSubtitles.sameLanguage(theirs, mine))
        assertTrue(OfflineSubtitles.sameLanguage("fr-CA", "fre") && OfflineSubtitles.sameLanguage("FRA", "fre"))
        assertTrue(!OfflineSubtitles.sameLanguage("fre", "ger") && !OfflineSubtitles.sameLanguage("und", "en"))
        assertEquals("fas", iso3("per"))
        assertEquals(listOf("French", "German", "Serbian", "Portuguese (Brazil)"), listOf("fre", "ger", "scc", "pob").map(::languageDisplayName))
        assertEquals(listOf("eng", "eng", "fra", "pob", "spa", "en-US", "eng", "Klingon", "und"),
            listOf("English", "English (SDH) 2", "Français", "Portuguese (Brazil)", "Español (Latinoamérica)", "en-US", "eng", "Klingon", "und").map(::languageCode))
    }
}

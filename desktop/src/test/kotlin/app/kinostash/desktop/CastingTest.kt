package app.kinostash.desktop

import app.kinostash.android.PretendTv
import app.kinostash.android.cast.CastServer
import app.kinostash.android.cast.Casting
import app.kinostash.android.cast.Renderer
import app.kinostash.android.cast.Renderers
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.Cue
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.util.Collections

/** Films on a TV in the home network, against one that isn't real but behaves like those that are ([PretendTv]). */
class CastingTest {
    private val home = InetAddress.getByName("127.0.0.1")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tvs = ArrayList<PretendTv>()
    private val film = File.createTempFile("cast", ".mkv").apply { deleteOnExit(); writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(700_000) { (it * 7).toByte() }) }
    @After fun tearDown() { scope.cancel(); tvs.forEach { it.close() } }

    private fun tv(name: String = "Living Room", maker: String = "LG Electronics", habits: PretendTv.() -> Unit = {}) = PretendTv(name, maker).apply(habits).also { tvs += it }
    private fun look(vararg at: PretendTv, ms: Long = 700): List<Renderer> { val l = Collections.synchronizedList(ArrayList<Renderer>()); runBlocking { at.forEach { t -> Renderers.look(ms, listOf(home), t.port, listOf(null to home)) { l += it } } }; return l }
    private fun until(what: String, ms: Long = 8_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); Thread.sleep(5) } }

    private fun copy(name: String) = StreamItem("Test", name, "", null, null, "http://x/$name", emptyList(), name)
    private fun request(name: String = "Film", id: String = "tt1", copy: String = "one") = PlayRequest(copy(copy), name, "movie", id, id, name, null, null)

    /** The rest of the app: what's kept, and what comes next. */
    private inner class World : Casting.World {
        var next: PlayRequest? = null; var others = ArrayDeque<PlayRequest>(); var words: List<Cue>? = null; var found: (PlayRequest) -> Casting.Found? = { Casting.Found(film, null, film.length(), "film.mkv", film.inputStream().use { it.readNBytes(512) }) }
        val kept = Collections.synchronizedList(ArrayList<Triple<String, Long, Boolean>>()); val left = Collections.synchronizedList(ArrayList<String?>()); var resume = 0L
        override suspend fun find(r: PlayRequest, say: (String) -> Unit) = found(r)
        override suspend fun words(r: PlayRequest) = words
        override fun progress(r: PlayRequest, at: Long, length: Long, done: Boolean) { kept += Triple(r.videoId, at, done) }
        override suspend fun other(r: PlayRequest, tried: List<PlayRequest>) = others.removeFirstOrNull()
        override suspend fun next(r: PlayRequest) = next.also { next = null }
        override suspend fun hasNext(r: PlayRequest) = next != null
        override fun resume(r: PlayRequest) = resume
        override fun left(r: PlayRequest?) { left += r?.videoId }
    }
    private fun cast(t: PretendTv, w: World, r: PlayRequest = request(), at: Long = 0) = Casting(look(t).single(), r, at, home, scope, w, pace = 40)

    @Test fun findsThem() {
        val a = tv("Tom & Jerry's TV"); val b = tv("Bedroom")
        val found = look(a, b)
        assertEquals(listOf("Tom & Jerry's TV", "Bedroom"), found.map { it.name }); assertEquals("LG Electronics", found[0].maker)
        a.answers = false; assertEquals(listOf("Bedroom"), look(a, b).map { it.name })
    }

    @Test fun whatTheyWriteAboutThemselves() = runBlocking {
        suspend fun of(text: (PretendTv) -> String): Renderer? { val t = PretendTv("X", description = text).also { tvs += it }; return Renderer.at("${t.web}/desc.xml", home) }
        // Its control address in full, relative without a slash, against a base, and inside another device.
        val svc = PretendTv::class.java.let { PretendTv }
        assertNotNull(of { t -> PretendTv.usual(t).replace("/AVTransport/control", "${t.web}/AVTransport/control") })
        assertNotNull(of { t -> PretendTv.usual(t).replace("<controlURL>/AVTransport/control", "<controlURL>\n AVTransport/control ") })
        assertNotNull(of { t -> PretendTv.usual(t).replace("<device>", "<URLBase>${t.web}/</URLBase><device>") })
        assertEquals("Inner", of { t -> "<root><device><friendlyName>Outer</friendlyName><deviceList><device><friendlyName>Inner</friendlyName><UDN>u</UDN><serviceList>${svc.service("AVTransport", "/c")}</serviceList></device></deviceList></device></root>" }?.name)
        assertEquals("127.0.0.1", of { t -> "<root><device><serviceList>${svc.service("AVTransport", "/c")}</serviceList></device></root>" }?.name)
        // A router, somebody else's address, nonsense, and what tries to get at files here.
        assertNull(of { "<root><device><friendlyName>Router</friendlyName><serviceList>${svc.service("WANIPConnection", "/c")}</serviceList></device></root>" })
        assertNull(of { t -> PretendTv.usual(t).replace("<controlURL>/AVTransport", "<controlURL>http://192.0.2.7/AVTransport") })
        assertNull(of { "nonsense" }); assertNull(of { "" })
        assertNull(of { "<!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><root><device><friendlyName>&x;</friendlyName><serviceList>${svc.service("AVTransport", "/c")}</serviceList></device></root>" })
        assertNull(Renderer.at("http://192.0.2.7/desc.xml", home)); assertNull(Renderer.at("file:///etc/passwd", home))
    }

    @Test fun aFilmFromBeginningToEnd() {
        val t = tv { length = 60_000 }; val w = World(); val c = cast(t, w, request("Tom & <Jerry>"))
        until("it plays") { c.now.value?.playing == true && (c.now.value?.durationMs ?: 0) > 0 }
        assertNull(c.note.value); assertNull(c.trouble.value); assertEquals("Tom & <Jerry>", c.now.value!!.title); assertEquals(20, c.volume.value)
        assertEquals(listOf("Stop", "Load", "Play"), t.told.take(3))
        assertEquals("video/x-matroska", t.answered["Content-Type"]); assertEquals("206", t.answered["code"]); assertEquals("bytes 1000-1999/${film.length()}", t.answered["Content-Range"])
        assertTrue(t.url!!.endsWith("/film.mkv")); assertTrue(t.about, "<dc:title>Tom and (Jerry)</dc:title>" in t.about && "video/x-matroska" in t.about && "size=\"${film.length()}\"" in t.about)
        c.toggle(); until("paused") { t.state == "PAUSED_PLAYBACK" && c.now.value?.playing == false }
        c.toggle(); until("on again") { t.state == "PLAYING" && c.now.value?.playing == true }
        // Several presses in a row are one jump.
        t.told.clear(); val at = c.now.value!!.positionMs; repeat(3) { c.seekBy(10_000) }; until("there") { t.told.any { it.startsWith("Seek") } }; Thread.sleep(200)
        assertTrue("${t.told}", t.told.count { it.startsWith("Seek") } in 1..2); until("30 s on") { (c.now.value?.positionMs ?: 0) in at + 29_000..at + 36_000 }
        c.louder(5); until("louder") { t.volume == 25 && c.volume.value == 25 }
        assertTrue(w.kept.isNotEmpty())
        t.speed = 60.0; until("it's over") { c.over.value }
        assertEquals(Triple("tt1", 60_000L, true), w.kept.last()); assertEquals(null, w.left.last())
    }

    @Test fun fromWhereYouWere() {
        // One that only listens from the third time on, and has to be told twice to play.
        val t = tv { deafSeeks = 2; earlyPlays = 2 }; val w = World(); val c = cast(t, w, at = 300_000)
        until("there") { t.position >= 299_000 }; until("it's said") { (c.now.value?.positionMs ?: 0) >= 299_000 }
        assertEquals(listOf("Seek 0:05:00", "Seek 0:05:00", "Seek 0:05:00"), t.told.filter { it.startsWith("Seek") }); assertTrue("nothing kept from before that: ${w.kept}", w.kept.none { it.second < 200_000 })
        c.stop(); runBlocking { c.ended() }; assertEquals("STOPPED", t.state); assertTrue(w.kept.last().third && w.kept.last().second >= 299_000)
    }

    /** The film's over and the next one is being looked for: who presses Stop then, or picks something else, gets that. */
    @Test fun whatYouWantBetweenTwoFilms() {
        fun between(then: (Casting, PretendTv, World) -> Unit) {
            val t = tv { length = 60_000 }; val w = World(); val looking = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
            val slow = object : Casting.World by w { override suspend fun hasNext(r: PlayRequest) = r.videoId == "tt1"; override suspend fun next(r: PlayRequest): PlayRequest? { looking.countDown(); go.await(); return request("Next", "tt2") } }
            val c = Casting(look(t).single(), request(), 0, home, scope, slow, pace = 40); until("it plays") { c.now.value?.playing == true && c.now.value?.hasNext == true }
            t.speed = 60.0; assertTrue(looking.await(8, java.util.concurrent.TimeUnit.SECONDS)); t.speed = 1.0; t.told.clear()
            then(c, t, w); go.countDown(); until("one or the other") { c.over.value || c.now.value?.let { it.playing && it.title != "Film" } == true }
            if (!c.over.value) { assertEquals("Another", c.now.value?.title); assertEquals(1, t.told.count { it == "Load" }); c.stop(); until("over") { c.over.value } } else assertEquals(emptyList<String>(), t.told.filter { it != "Stop" })
        }
        between { c, _, _ -> c.stop() }
        between { c, _, _ -> c.play(request("Another", "tt3"), 0) }
    }

    @Test fun theNextEpisode() {
        val t = tv { length = 400_000; speed = 1.0 }; val w = World().apply { next = request("Show", "tt2:1:2") }; val c = cast(t, w, request("Show", "tt2:1:1"))
        until("it plays") { c.now.value?.playing == true && c.now.value?.hasNext == true }
        val first = t.url; c.seekTo(395_000); t.speed = 30.0; until("the next one") { c.request.value.videoId == "tt2:1:2" && t.state == "PLAYING" }
        t.speed = 1.0; assertNotEquals("its own address", first, t.url); assertTrue(w.kept.any { it == Triple("tt2:1:1", 400_000L, true) })
        // The last one: then it's over.
        until("it's on") { c.now.value?.playing == true }; assertFalse(c.now.value!!.hasNext); c.seekTo(396_000); t.speed = 30.0; until("over") { c.over.value }
    }

    @Test fun aCopyItCantPlay() {
        val t = tv(); t.cant = { t.told.count { it == "Load" } == 1 } // (the first one, however often it's asked to)
        val w = World().apply { others += request(copy = "two") }; val c = cast(t, w)
        until("another one plays") { c.request.value.stream!!.name == "two" && c.now.value?.playing == true }; assertNull(c.trouble.value)
        c.stop(); until("over") { c.over.value }
        // None of them: it says so, and waits for what you want.
        val t2 = tv("Kitchen").apply { cant = { true } }; val w2 = World().apply { others += request(copy = "two") }; val c2 = cast(t2, w2)
        until("trouble") { c2.trouble.value != null }; assertTrue(c2.trouble.value!!, "Kitchen can't play this copy" in c2.trouble.value!!); assertFalse(c2.over.value)
        t2.cant = { false }; c2.play(request(copy = "mine"), 0); until("that one plays") { c2.now.value?.playing == true && c2.trouble.value == null }
        c2.stop(); until("over") { c2.over.value }
    }

    @Test fun introsAndTheSleepTimer() {
        val t = tv(); var alone = false; var asleep = false
        val w = object : Casting.World by World() { override fun skip(r: PlayRequest, at: Long, length: Long) = if (at in 60_000..118_000) Casting.Skip("Skip intro", 120_000, alone) else null; override fun asleep() = asleep }
        val c = Casting(look(t).single(), request(), 0, home, scope, w, pace = 40); until("it plays") { c.now.value?.playing == true }; assertNull(c.skip.value)
        // Offered while it's there.
        c.seekTo(70_000); until("it's offered") { c.skip.value?.label == "Skip intro" }; c.seekTo(c.skip.value!!.to); until("skipped") { t.position >= 120_000 && c.skip.value == null }
        // By itself, and only once: whoever goes back wants to see it.
        alone = true; c.seekTo(65_000); until("by itself") { t.position >= 120_000 }; assertNull(c.skip.value); Thread.sleep(200)
        c.seekTo(65_000); until("back") { t.position in 65_000..70_000 }; Thread.sleep(400); assertTrue("${t.position}", t.position in 65_000..70_000)
        asleep = true; until("asleep") { c.over.value }; assertEquals("STOPPED", t.state)
    }

    /** One that says neither where it is nor how long the film is. */
    @Test fun aSilentOne() {
        val t = tv { tellsLength = false; tellsPlace = false; length = 90_000 }; val w = World(); val f = w.found(request())!!; w.found = { Casting.Found(f.file, null, f.size, f.name, f.head) { 90_000 } }
        val c = cast(t, w, at = 40_000); until("it's known") { c.now.value?.durationMs == 90_000L && c.now.value?.playing == true }
        until("where you were") { t.position in 40_000..45_000 }; Thread.sleep(600); assertTrue("${c.now.value?.positionMs} for ${t.position}", kotlin.math.abs(c.now.value!!.positionMs - t.position) < 1_500)
        c.seekTo(80_000); until("there") { t.position >= 80_000 }; c.toggle(); until("paused") { c.now.value?.playing == false }; val at = c.now.value!!.positionMs; Thread.sleep(400); assertTrue(c.now.value!!.positionMs - at < 100)
        c.stop(); until("over") { c.over.value }; assertTrue("${w.kept.last()}", w.kept.last().second in 80_000..84_000)
    }

    /** It takes its time to look at the film, and you change your mind. */
    @Test fun neverMind() {
        val t = tv { looksFirst = 3_000 }; val w = World(); val c = cast(t, w, at = 50_000); until("it's told") { "Load" in t.told }
        until("what to do on the TV") { "say yes on the TV" in c.note.value.orEmpty() }
        val began = System.currentTimeMillis(); c.stop(); until("over") { c.over.value }; assertTrue(System.currentTimeMillis() - began < 1_000); assertTrue(w.kept.isEmpty()); until("the TV, too") { t.told.last() == "Stop" }
    }

    @Test fun itDoesntGetHere() {
        val t = tv { comes = false }; val c = cast(t, World())
        until("why") { c.trouble.value != null }; assertTrue(c.trouble.value!!, "can't get to this device" in c.trouble.value!!)
        c.stop(); until("over") { c.over.value }
    }

    @Test fun switchedOff() {
        val t = tv(); val w = World(); val c = cast(t, w); until("it plays") { c.now.value?.playing == true }
        t.close(); until("it's said") { c.trouble.value != null }; assertTrue(c.trouble.value!!, "doesn't answer" in c.trouble.value!!)
        c.stop(); until("over") { c.over.value }
        // Nobody says anything: it's been switched off, and that was all.
        val t2 = tv("Kitchen"); val w2 = World(); val c2 = cast(t2, w2, at = 70_000); until("it plays") { (c2.now.value?.positionMs ?: 0) >= 70_000 && t2.position >= 70_000 }
        t2.close(); until("it's said") { c2.trouble.value != null }; assertFalse(c2.over.value); until("over by itself") { c2.over.value }; assertTrue(w2.kept.last().second >= 70_000)
    }

    @Test fun somebodyElsesFilm() {
        val t = tv(); val w = World(); val c = cast(t, w); until("it plays") { c.now.value?.playing == true && (c.now.value?.positionMs ?: 0) >= 0 }
        t.url = "http://127.0.0.1:1/other.mp4"; until("it's theirs now") { c.over.value }; assertEquals("PLAYING", t.state); assertFalse("Stop" in t.told.drop(1))
    }

    @Test fun withSubtitles() {
        val t = tv(maker = "Samsung Electronics"); val w = World().apply { words = listOf(Cue(1_000, 2_500, "Hello <there>"), Cue(3_000, 4_000, "Two\nlines")) }; val c = cast(t, w)
        until("it plays") { c.now.value?.playing == true }
        assertEquals("1\n00:00:01,000 --> 00:00:02,500\nHello <there>\n\n2\n00:00:03,000 --> 00:00:04,000\nTwo\nlines\n\n", t.words); assertTrue(t.answered.entries.any { it.key.equals("CaptionInfo.sec", true) && it.value.endsWith("/film.srt") })
        c.stop(); until("over") { c.over.value }
    }

    @Test fun whatKindOfFile() {
        fun b(vararg v: Int) = ByteArray(300) { v.getOrElse(it) { 0 }.toByte() }
        fun at(i: Int, s: String) = ByteArray(300) { k -> s.getOrNull(k - i)?.code?.toByte() ?: 0 }
        assertEquals(Casting.Kind.MKV, Casting.Kind.of(b(0x1A, 0x45, 0xDF, 0xA3), "x")); assertEquals(Casting.Kind.WEBM, Casting.Kind.of(b(0x1A, 0x45, 0xDF, 0xA3, 0x77, 0x65, 0x62, 0x6D), null))
        assertEquals(Casting.Kind.MP4, Casting.Kind.of(at(4, "ftypisom"), null)); assertEquals(Casting.Kind.MOV, Casting.Kind.of(at(4, "ftypqt  "), null)); assertEquals(Casting.Kind.AVI, Casting.Kind.of("RIFFxxxxAVI LIST".toByteArray(), null))
        assertEquals(Casting.Kind.TS, Casting.Kind.of(ByteArray(300).also { it[0] = 0x47; it[188] = 0x47 }, null)); assertNull(Casting.Kind.of("#EXTM3U\n".toByteArray(), "film.mkv")); assertEquals(Casting.Kind.MKV, Casting.Kind.of(ByteArray(40), "Film.MKV")); assertNull(Casting.Kind.of(ByteArray(40), "film"))
        assertEquals("video/x-mkv", Casting.Kind.MKV.typeFor(emptySet(), "Samsung Electronics")); assertEquals("video/x-mkv", Casting.Kind.MKV.typeFor(setOf("video/x-mkv", "video/mp4"), "Sony")); assertEquals("video/x-matroska", Casting.Kind.MKV.typeFor(setOf("*"), "Sony"))
    }

    @Test fun partsOfAFile() {
        assertEquals(0L..99L, CastServer.part(null, 100)); assertEquals(10L..99L, CastServer.part("bytes=10-", 100)); assertEquals(10L..19L, CastServer.part("bytes=10-19", 100)); assertEquals(10L..99L, CastServer.part("bytes=10-500", 100))
        assertEquals(80L..99L, CastServer.part("bytes=-20", 100)); assertEquals(0L..99L, CastServer.part("bytes=-200", 100)); assertNull(CastServer.part("bytes=100-", 100)); assertNull(CastServer.part("bytes=-0", 100)); assertEquals(0L..99L, CastServer.part("npt=1-", 100))
        fun ip(s: String) = InetAddress.getByName(s).address
        assertTrue(CastServer.together(ip("192.168.1.5"), ip("192.168.1.200"), 24)); assertFalse(CastServer.together(ip("192.168.1.5"), ip("192.168.2.5"), 24)); assertTrue(CastServer.together(ip("192.168.1.5"), ip("192.168.2.5"), 22)); assertFalse(CastServer.together(ip("10.8.0.2"), ip("192.168.1.5"), 24)); assertFalse(CastServer.together(ip("::1"), ip("192.168.1.5"), 24))
        assertEquals("1:02:03", Renderer.clock(3_723_900)); assertEquals(3_723_900L, Renderer.ms("1:02:03.900")); assertEquals(2_530_000L, Renderer.ms("00:42:10")); assertNull(Renderer.ms("NOT_IMPLEMENTED")); assertNull(Renderer.ms(null)); assertNull(Renderer.ms(""))
    }

    /** What's fetched from elsewhere goes through here, part by part, and only for whoever knows the address. */
    @Test fun fromALink() {
        val asked = Collections.synchronizedList(ArrayList<String?>()); val bytes = film.readBytes()
        val site = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(home, 0), 0).apply {
            createContext("/f.mkv") { x -> val r = x.requestHeaders.getFirst("Range"); asked += r; val p = CastServer.part(r, bytes.size.toLong())!!; if (r != null) x.responseHeaders.add("Content-Range", "bytes ${p.first}-${p.last}/${bytes.size}")
                val n = p.last - p.first + 1; x.sendResponseHeaders(if (r != null) 206 else 200, if (x.requestMethod == "HEAD") -1 else n); if (x.requestMethod != "HEAD") x.responseBody.use { o -> runCatching { o.write(bytes, p.first.toInt(), n.toInt()) } } else x.close() }
            executor = java.util.concurrent.Executors.newCachedThreadPool(); start()
        }
        try {
            val url = "http://127.0.0.1:${site.address.port}/f.mkv"; val t = tv(); val w = World().apply { found = { Casting.Found(null, url, bytes.size.toLong(), "f.mkv", bytes.copyOf(512)) } }; val c = cast(t, w)
            until("it plays") { c.now.value?.playing == true }; assertEquals("bytes 1000-1999/${bytes.size}", t.answered["Content-Range"]); assertTrue("$asked", "bytes=1000-1999" in asked)
            fun code(u: String) = (java.net.URI(u).toURL().openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection).responseCode
            assertEquals(200, code(t.url!!)); assertEquals(404, code(t.url!!.replace(Regex("/[0-9a-f]{32}/"), "/${"0".repeat(32)}/"))); assertEquals(404, code(t.url!!.replace("/1/film", "/0/film")))
            assertTrue("asked for bare: $asked", "bytes=0-0" in asked)
            val at = t.url!!; c.stop(); until("over") { c.over.value }; assertTrue("nothing's handed out any more", runCatching { code(at) }.getOrDefault(0) != 200)
        } finally { site.stop(0) }
    }
}

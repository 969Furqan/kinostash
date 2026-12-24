package app.kinostash.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.PretendTv
import app.kinostash.android.cast.AppWorld
import app.kinostash.android.cast.HomeTvs
import app.kinostash.android.cast.Renderers
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.HereOrOnTv
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.OnTvBar
import app.kinostash.android.ui.TvRemote
import app.kinostash.android.ui.TvRemoteHost
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress

/** Playing on a TV at home, on the screen: which one, its remote, the bar, and what happens when you play something else. */
class HomeTvUiTest {
    @get:Rule val rule = createComposeRule()
    private val home = InetAddress.getByName("127.0.0.1")
    private val tvs = ArrayList<PretendTv>()
    private val here = ArrayList<String>()
    private val addons = FakeAddons()
    private val film = File.createTempFile("home", ".mkv").apply { deleteOnExit(); writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(300_000)) }
    private val site = HttpServer.create(InetSocketAddress(home, 0), 0).apply {
        createContext("/") { x -> val b = film.readBytes(); val p = app.kinostash.android.cast.CastServer.part(x.requestHeaders.getFirst("Range"), b.size.toLong())!!; x.responseHeaders.add("Content-Range", "bytes ${p.first}-${p.last}/${b.size}")
            val n = p.last - p.first + 1; x.sendResponseHeaders(206, if (x.requestMethod == "HEAD") -1 else n); runCatching { if (x.requestMethod != "HEAD") x.responseBody.use { it.write(b, p.first.toInt(), n.toInt()) } }; x.close() }
        executor = java.util.concurrent.Executors.newCachedThreadPool(); start()
    }

    @Before fun setUp() {
        Core.init(TestPlatform("hometv")); OfflineDownloads.init()
        Core.settings.subtitleLanguage = ""
        Core.player = HereOrOnTv(object : PlayerLauncher { override fun play(req: PlayRequest) { here += req.title }; override fun playDownload(d: DownloadItem) { here += d.title } })
        runBlocking { HomeTvs.forget() }; HomeTvs.pace = 60
        HomeTvs.finder = { also, found -> tvs.toList().forEach { t -> Renderers.look(400, also + home, t.port, listOf(null to home), found) } }
        TvRemote.choosing = null; TvRemote.home = false; TvRemote.where = null
        rule.mainClock.autoAdvance = false
        rule.setContent { KinostashTheme { Column(Modifier.fillMaxSize().background(Bg)) { OnTvBar() }; TvRemoteHost() } }
    }
    @After fun tearDown() { File(Core.platform.filesDir, "problems.log").takeIf { it.exists() }?.let { println("RESULT problems: " + it.readText().take(1500).replace('\n', '|')) }; runBlocking { HomeTvs.forget() }; tvs.forEach { it.close() }; site.stop(0); addons.close(); HomeTvs.finder = { _, _ -> } }

    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    /** (The clock goes on by hand: a ring that turns in a dialog would never come to rest for the test library.) */
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000L
        while (true) { rule.mainClock.advanceTimeBy(64); if (runCatching(ok).getOrDefault(false)) return; if (System.nanoTime() > end) throw AssertionError("Never: $what"); Thread.sleep(10) }
    }
    private fun press(text: String) = rule.onAllNodesWithText(text).onFirst().performClick()
    private fun button(name: String) = rule.onAllNodesWithContentDescription(name).onFirst().performClick()
    private fun shot(name: String) { val dir = System.getenv("KS_TV_SHOTS") ?: return; rule.mainClock.advanceTimeBy(800); File(dir).mkdirs(); File(dir, "$name.png").writeBytes(Image.makeFromBitmap(rule.onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes) }
    private fun link(name: String) = StreamItem("Test", name, "", null, null, "http://127.0.0.1:${site.address.port}/$name.mkv", emptyList(), "$name.mkv")
    private fun request(name: String, id: String = "tt1", series: Boolean = false) = PlayRequest(link(name.filter { it.isLetterOrDigit() }), name, if (series) "series" else "movie", id.substringBefore(':'), id, name, null, null)

    @Test fun aFilmOnTheTv() {
        tvs += PretendTv("Living Room"); tvs += PretendTv("Bedroom", "Samsung Electronics")
        TvRemote.send(request("Big Buck Bunny"), 90_000)
        until("both") { there("Living Room") && there("Bedroom") && !there("Looking for TVs") }; shot("1-which"); assertTrue(there("Samsung Electronics"))
        press("Living Room"); until("its remote, playing") { there("Living Room") && there("1:3") && there("10:00") }; shot("2-remote")
        assertEquals("PLAYING", tvs[0].state); assertTrue("Seek 0:01:30" in tvs[0].told)
        button("Forward 10 seconds"); until("further") { tvs[0].position > 98_000 }; button("Louder"); until("louder") { tvs[0].volume == 22 }
        press("Close"); until("the bar") { there("On Living Room") && !there("Close") }; shot("3-bar")
        button("Pause on the TV"); until("paused") { tvs[0].state == "PAUSED_PLAYBACK" && rule.onAllNodesWithContentDescription("Play on the TV").fetchSemanticsNodes().isNotEmpty() }; button("Play on the TV"); until("on again") { tvs[0].state == "PLAYING" }

        // Something else is played now: here, or there?
        Core.player.play(request("Sintel", "tt2")); until("where") { there("Play it where?") }; shot("4-where"); press("This device"); until("here") { here == listOf("Sintel") }
        assertEquals("PLAYING", tvs[0].state); assertTrue(there("Big Buck Bunny"))
        Core.player.play(request("Tears of Steel", "tt3")); until("where") { there("Play it where?") }; press("Living Room"); until("there") { tvs[0].url != null && "Tears of Steel" in tvs[0].about && tvs[0].state == "PLAYING" }
        assertEquals(1, here.size); until("the remote, for that") { there("Tears of Steel") && there("0:0") }
        assertTrue("where the first was left", Core.history.positionFor("tt1") in 95_000..130_000)
        button("Stop"); until("over") { HomeTvs.on.value == null && !there("On Living Room") }; until("the TV, too") { tvs[0].state == "STOPPED" }
        // Nothing on: it just plays here.
        Core.player.play(request("Sintel", "tt2")); assertEquals(2, here.size)
    }

    @Test fun withoutAny() {
        TvRemote.send(request("Film"), null); until("what it takes") { there("No other TV found") || there("Connect to your Wi-Fi") }; shot("5-none")
        tvs += PretendTv("Late one"); press("Look again"); until("now it's there") { there("Late one") }; press("Cancel"); until("away") { !there("Late one") }
    }

    @Test fun oneThatCantPlayIt() {
        tvs += PretendTv("Old TV").apply { cant = { true } }
        TvRemote.send(request("Film"), null); until("it") { there("Old TV") }; press("Old TV"); until("why") { there("can't play this copy") }; shot("6-trouble")
        tvs[0].cant = { false }; press("Try again"); until("it plays") { tvs[0].state == "PLAYING" && there("10:00") }; press("Close"); button("Stop on the TV"); until("over") { HomeTvs.on.value == null }
    }

    /** The app's own choice is one that's heard on every TV. Yours stays yours, with a word about it. */
    @Test fun aCopyWithItsSound() {
        fun s(name: String) = StreamItem("T", name, "", null, null, "http://x/x", emptyList(), null)
        for (n in listOf("Film.2001.1080p.BluRay.x264.DTS-GRP", "Film 2160p DTS-HD MA 7.1", "Film.TrueHD.7.1.Atmos", "Film DTS-X")) assertTrue(n, AppWorld.silentOnMany(s(n)))
        for (n in listOf("Film.1080p.DTS.AC3", "Film 1080p AAC2.0", "Film.DDP5.1.Atmos", "Film DTS-HD + DD5.1", "Film.1080p.WEB-DL", "The Dtsun 1080p", "Film TrueHD AC-3")) assertTrue(n, !AppWorld.silentOnMany(s(n)))
        tvs += PretendTv("Living Room")
        val at = "http://127.0.0.1:${site.address.port}"
        addons.addon("Copies", """{"resources":["stream"],"catalogs":[]}""").answer("/stream/movie/tt12.json", """{"streams":[{"name":"C 1080p","title":"Film 1080p BluRay DTS","url":"$at/dts.mkv"},{"name":"C 720p","title":"Film 720p AAC","url":"$at/small.mkv"},{"name":"C 1080p","title":"Film 1080p WEB AAC","url":"$at/aac.mkv"}]}""")
        addons.install(); val copies = runBlocking { Core.addons.streams("movie", "tt12") }; val dts = copies.first { "DTS" in it.description }
        val r = PlayRequest(dts, "Film", "movie", "tt12", "tt12", "Film", null, null)
        TvRemote.send(r, null); until("it") { there("Living Room") }; press("Living Room"); until("the other copy") { tvs[0].state == "PLAYING" && HomeTvs.on.value?.request?.value?.stream?.url == "$at/aac.mkv" }; assertTrue(!there("No sound?"))
        runBlocking { HomeTvs.end() }; until("over") { HomeTvs.on.value == null }
        TvRemote.send(r.copy(byHand = true), null); until("it") { there("Living Room") }; press("Living Room"); until("yours") { tvs[0].state == "PLAYING" && there("No sound?") && HomeTvs.on.value?.request?.value?.stream?.url == "$at/dts.mkv" }
    }

    /** The next episode comes by itself, in the best copy there is, and what's been watched is kept. */
    @Test fun aSeries() {
        tvs += PretendTv("Living Room").apply { length = 400_000 }
        val a = addons.catalogs("Shows", "series/top"); a.details("series", "tt9", "The Show", videos = (1..2).map { FakeAddons.episode("tt9", 1, it) })
        addons.addon("Copies", """{"resources":["stream"],"catalogs":[]}""").answer("/stream/series/tt9:1:2.json", """{"streams":[{"name":"Copies 1080p","title":"The Show S01E02","url":"http://127.0.0.1:${site.address.port}/second.mkv"}]}""")
        addons.install()
        TvRemote.send(request("The Show", "tt9:1:1", series = true), null); until("it") { there("Living Room") }; press("Living Room"); until("it plays") { tvs[0].state == "PLAYING" && rule.onAllNodesWithContentDescription("Next episode").fetchSemanticsNodes().isNotEmpty() }
        val first = tvs[0].told.count { it == "Load" }; tvs[0].jump(398_000); until("the second") { HomeTvs.on.value?.request?.value?.videoId == "tt9:1:2" && tvs[0].state == "PLAYING" }
        assertEquals(first + 1, tvs[0].told.count { it == "Load" }); assertTrue(Core.history.isWatched("tt9:1:1")); assertTrue(there("S1E2"))
    }
}

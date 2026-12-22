package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.FakeServer
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.OwnLinks
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleFinder.None
import app.kinostash.android.data.TitleFinder.Title
import app.kinostash.android.data.TitleFinder.Why
import app.kinostash.android.data.TitleLinks
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest

/** From a magnet or a video's address to the title it's a copy of, with that copy on its page. */
class CopyFinderTest {
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "movie/top", "series/top")
    private val copies = addons.streams("Copies")
    private val server = FakeServer()
    private val web = MockWebServer()

    @Before fun setUp() {
        Core.init(TestPlatform("copies"))
        addons.install()
        for (a in listOf(cine, copies)) AddonClient.health.reset(a.url.removeSuffix("/manifest.json"))
        Core.server = server
    }
    @After fun tearDown() { addons.close(); runCatching { web.shutdown() } }

    private fun find(text: String) = runBlocking { TitleFinder.find(TitleLinks.read(text)!!) }
    private fun streams(type: String, id: String) = runBlocking { Core.addons.streams(type, id) }
    /** The number FakeAddons gives a torrent it lists by this name. */
    private fun hash(name: String) = MessageDigest.getInstance("SHA-1").digest(name.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun magnet(hash: String, name: String?) = "magnet:?xt=urn:btih:$hash" + (name?.let { "&dn=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "") + "&tr=udp%3A%2F%2Ft.example%3A80"
    private fun show(id: String, name: String, vararg episodes: Pair<Int, Int>) =
        cine.details("series", id, name, videos = episodes.map { (s, e) -> FakeAddons.episode(id, s, e) })

    @Test fun aFilmByItsNameAndYear() {
        cine.finds("movie/top", "Dune Part Two", Triple("tt7710001", "Dune: Part Two", "2024"), Triple("tt7710002", "Dune", "2021"))
        copies.has("movie", "tt7710001", "Big 2160p" to 900)
        Core.lastStreams.record("tt7710001", StreamItem("Copies", "Old", "old.mkv", hash("old"), 0, null, emptyList(), "old.mkv"))
        val m = hash("a1")
        val f = find(magnet(m, "Dune.Part.Two.2024.720p.WEB-DL.mkv")) as Title
        assertEquals(listOf("tt7710001", "Dune: Part Two", null, true), listOf(f.item.id, f.item.name, f.videoId, (f.link != null)))
        assertEquals(listOf(m, hash("Big 2160p")), streams("movie", "tt7710001").map { it.infoHash })
        assertEquals("nobody needed to be asked what's in it", emptyList<String>(), server.asked)
        assertNull("Play takes this one now, not the one from last time", Core.lastStreams.byVideo.value["tt7710001"])
        // Forgotten: the same link brings it back.
        Core.links.forget(streams("movie", "tt7710001").first())
        assertEquals(listOf(hash("Big 2160p")), streams("movie", "tt7710001").map { it.infoHash })
        find(magnet(m, "Dune.Part.Two.2024.720p.WEB-DL.mkv"))
        assertEquals(m, streams("movie", "tt7710001").first().infoHash)
    }

    @Test fun anEpisodeOpensThere() {
        cine.finds("series/top", "Severance", Triple("tt7710010", "Severance", "2022-"))
        show("tt7710010", "Severance", 1 to 1, 2 to 1, 2 to 2, 2 to 3)
        val m = hash("b1")
        val f = find(magnet(m, "Severance.S02E03.1080p.WEB.h264")) as Title
        assertEquals("tt7710010" to "tt7710010:2:3", f.item.id to f.videoId)
        assertEquals(m, streams("series", "tt7710010:2:3").single().infoHash); assertTrue(streams("series", "tt7710010:2:2").isEmpty())
        assertNull("whichever file is the biggest", streams("series", "tt7710010:2:3").single().fileIdx)
    }

    @Test fun aSeasonGoesToEachOfItsEpisodes() {
        cine.finds("series/top", "Severance B", Triple("tt7710011", "Severance B", "2022-"))
        show("tt7710011", "Severance B", 1 to 1, 2 to 1, 2 to 2, 2 to 3)
        val m = hash("b2")
        server.has(m, "Severance.B.S02.1080p", "Severance.B.S02/Severance.B.S02E02.mkv", "Severance.B.S02/Severance.B.S02E01.mkv", "Severance.B.S02/Severance.B.S02E03.mkv", "Severance.B.S02/info.txt")
        val f = find(magnet(m, "Severance.B.S02.1080p")) as Title
        assertEquals("tt7710011" to "tt7710011:2:1", f.item.id to f.videoId)
        assertEquals(listOf(1, 0, 2), (1..3).map { streams("series", "tt7710011:2:$it").single().fileIdx })
    }

    @Test fun animeCountsFromTheFirstEpisode() {
        cine.finds("series/top", "Sousou no Frieren", Triple("tt7710012", "Sousou no Frieren", "2023-"))
        show("tt7710012", "Sousou no Frieren", 0 to 1, 1 to 1, 1 to 2, 2 to 1, 2 to 2)
        assertEquals("tt7710012:2:1", (find(magnet(hash("b3"), "[SubsPlease] Sousou no Frieren - 03 (1080p) [ABCD1234].mkv")) as Title).videoId)
        // All of it in one.
        val m = hash("b4")
        server.has(m, "[Group] Sousou no Frieren [1080p]", "x/[Group] Sousou no Frieren - 01.mkv", "x/[Group] Sousou no Frieren - 02.mkv", "x/[Group] Sousou no Frieren - 03.mkv", "x/[Group] Sousou no Frieren - 04.mkv", "x/NCOP.mkv")
        assertEquals("tt7710012:1:1", (find(magnet(m, null)) as Title).videoId)
        assertEquals(3, streams("series", "tt7710012:2:2").first { it.infoHash == m }.fileIdx)
    }

    @Test fun withoutANameWhatsInItTells() {
        cine.finds("movie/top", "Sintel", Triple("tt7710020", "Sintel", "2010"))
        val m = hash("c1")
        assertEquals("nobody answers", None(Why.NO_PEERS), find(m))
        server.has(m, "Sintel.2010.1080p", "Sintel/Sintel.2010.1080p.mkv", "Sintel/poster.jpg")
        assertEquals("tt7710020", (find(m) as Title).item.id)
        assertEquals(0, streams("movie", "tt7710020").single().fileIdx)
    }

    @Test fun ofTwoWithTheSameNameTheOneWhoseCopiesHaveIt() {
        cine.finds("movie/top", "The Stranger", Triple("tt7710030", "The Stranger", "1946"), Triple("tt7710031", "The Stranger", "2022"))
        copies.has("movie", "tt7710030", "Old 1080p" to 5); copies.has("movie", "tt7710031", "New 1080p" to 500)
        assertEquals("tt7710031", (find(magnet(hash("New 1080p"), "The.Stranger.1080p.WEB.mkv")) as Title).item.id)
        assertEquals("tt7710030", (find(magnet(hash("Old 1080p"), "The.Stranger.1080p.WEB.mkv")) as Title).item.id)
        assertEquals("not in any list: the best known one", "tt7710030", (find(magnet(hash("c9"), "The.Stranger.1080p.WEB.mkv")) as Title).item.id)
        // Under its Japanese name, which the catalogs don't have.
        cine.finds("movie/top", "Kimi no Na wa", Triple("tt7710032", "Your Name.", "2016"))
        copies.has("movie", "tt7710032", "Kimi 1080p" to 50)
        assertEquals("tt7710032", (find(magnet(hash("Kimi 1080p"), "Kimi no Na wa 1080p.mkv")) as Title).item.id)
    }

    @Test fun theSeriesThatHasThatEpisode() {
        cine.finds("series/top", "The Office", Triple("tt7710040", "The Office", "2001-2003"), Triple("tt7710041", "The Office", "2005-2013"))
        show("tt7710040", "The Office", 1 to 1, 1 to 2); show("tt7710041", "The Office", 1 to 1, 3 to 5)
        assertEquals("tt7710041:3:5", (find(magnet(hash("d1"), "The.Office.US.S03E05.720p.mkv")) as Title).videoId)
    }

    @Test fun theMessageAroundItKnowsTheTitle() {
        cine.film("tt7710050", "Dune: Part Two", "2024")
        val m = hash("e1")
        val f = find("https://www.imdb.com/title/tt7710050/ ${magnet(m, "dn2.final.cut.mkv")}") as Title
        assertEquals("tt7710050" to true, f.item.id to (f.link != null)); assertEquals(m, streams("movie", "tt7710050").single().infoHash)
        cine.finds("movie/top", "Arrival", Triple("tt7710051", "Arrival", "2016"))
        assertEquals("tt7710051", (find("“Arrival” (2016)\n${magnet(hash("e2"), "arv.mkv")}") as Title).item.id)
    }

    @Test fun nothingKnownByThatNameGetsAPage() {
        val m = hash("f1")
        server.has(m, "Calculus.Course", "Calculus/Lecture 1 Limits.mp4", "Calculus/Lecture 10 Series.mp4", "Calculus/Lecture 2 Continuity.mp4")
        val f = find(magnet(m, "Calculus.Course")) as Title
        assertEquals(OwnLinks.pageOf(OwnLinks.Copy(m, null)), f.item.id); assertTrue((f.link != null)); assertNull(f.videoId)
        val page = runBlocking { Core.addons.meta("series", f.item.id) }!!
        assertEquals("Calculus Course", page.name)
        assertEquals(listOf("Lecture 1 Limits", "Lecture 2 Continuity", "Lecture 10 Series"), page.videos.map { it.title })
        assertEquals(1, streams("series", page.videos[2].id).single().fileIdx)
        assertTrue("addons aren't asked about something only this device knows", (cine.asked + copies.asked).none { "link:" in it })
        // Several films in one: a page that lists them.
        val pack = hash("f2")
        server.has(pack, "The Matrix Collection (1999-2003) 1080p", "M/The.Matrix.1999.1080p.mkv", "M/The.Matrix.Reloaded.2003.1080p.mkv", "M/The.Matrix.Revolutions.2003.1080p.mkv")
        val p = find(magnet(pack, "The Matrix Collection (1999-2003) 1080p")) as Title
        assertEquals("The Matrix" to "series", p.item.name to p.item.type)
        assertEquals(listOf("The Matrix 1999", "The Matrix Reloaded 2003", "The Matrix Revolutions 2003"), runBlocking { Core.addons.meta("series", p.item.id) }!!.videos.map { it.title })
    }

    @Test fun nobodyWhoHasItAnswersButTheNameIsThere() {
        val m = hash("f3")
        val f = find(magnet(m, "Holiday in Rome")) as Title
        assertEquals("Holiday in Rome" to "movie", f.item.name to f.item.type)
        assertEquals(m, streams("movie", f.item.id).single().infoHash)
        assertNull("they may answer later", TitleFinder.known(TitleLinks.read(magnet(m, "Holiday in Rome"))!!))
    }

    @Test fun videosFromTheirAddress() {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when {
                request.path!!.startsWith("/wiki/") -> MockResponse().setBody("""<title>Sintel</title><a href="https://www.imdb.com/title/tt7710061/">IMDb</a>""").setHeader("Content-Type", "text/html")
                request.path == "/get/77" -> MockResponse().setBody("x").setHeader("Content-Type", "application/octet-stream").setHeader("Content-Disposition", "attachment; filename=\"Heat.1995.1080p.mkv\"")
                else -> MockResponse().setBody("x").setHeader("Content-Type", "video/mp4")
            }
        }
        web.start()
        cine.finds("movie/top", "Heat", Triple("tt7710060", "Heat", "1995")); cine.film("tt7710061", "Sintel", "2010"); cine.answer("/meta/series/tt7710061.json", "{}")
        val url = web.url("/films/Heat.1995.720p.mp4").toString()
        assertEquals("tt7710060", (find(url) as Title).item.id)
        assertEquals(url to null, streams("movie", "tt7710060").single().let { it.url to it.infoHash })
        // One that only shows what it is once it's asked for.
        assertEquals("tt7710060", (find(web.url("/get/77").toString()) as Title).item.id)
        assertEquals(2, streams("movie", "tt7710060").size)
        // A page about a video, whatever its address looks like.
        val about = find(web.url("/wiki/File:Sintel.webm").toString()) as Title
        assertEquals("tt7710061", about.item.id); assertFalse((about.link != null))
        // Nothing known: just that video, by its file's name.
        val own = find(web.url("/cam/Garden party.mp4").toString()) as Title
        assertEquals("Garden party", own.item.name); assertTrue(OwnLinks.isOwn(own.item.id))
        assertTrue(streams("movie", own.item.id).single().url!!.endsWith("/cam/Garden%20party.mp4"))
    }

    @Test fun anAddonsMagnetIsATorrent() {
        val m = hash("an addon's magnet")
        copies.answer("/stream/movie/tt7710190.json", """{"streams":[
            {"name":"A","title":"One 1080p","url":"magnet:?xt=urn:btih:${m.uppercase()}&dn=One.1080p&tr=udp%3A%2F%2Ft.example%3A80"},
            {"name":"B","title":"Two 720p","url":"https://example.org/two.mp4"}]}""")
        val (one, two) = streams("movie", "tt7710190")
        assertEquals(m to null, one.infoHash to one.url)
        assertEquals(listOf("tracker:udp://t.example:80"), one.trackers)
        assertEquals(null to "https://example.org/two.mp4", two.infoHash to two.url)
    }
}

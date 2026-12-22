package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleFinder.None
import app.kinostash.android.data.TitleFinder.Title
import app.kinostash.android.data.TitleFinder.Why
import app.kinostash.android.data.TitleFinder.Words
import app.kinostash.android.data.TitleLinks
import app.kinostash.android.data.TitleLinks.Clue
import app.kinostash.android.data.TitleLinks.Named
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** From a link or message to its title, against addons and pages that answer like the real ones. */
class TitleFinderTest {
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "movie/top", "series/top")
    private val pages = HashMap<String, MockResponse>()
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private val web = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { asked += request.path!!; return pages[request.path!!] ?: MockResponse().setResponseCode(404) }
        }
        start()
    }

    @Before fun setUp() {
        Core.init(TestPlatform("finder"))
        addons.install()
        AddonClient.health.reset(cine.url.removeSuffix("/manifest.json"))
    }
    @After fun tearDown() { addons.close(); runCatching { web.shutdown() } }

    private fun find(text: String, subject: String? = null) = runBlocking { TitleFinder.find(TitleLinks.read(text, subject)!!) }
    private fun find(clue: Clue) = runBlocking { TitleFinder.find(clue) }
    private fun page(path: String, body: String, type: String = "text/html; charset=utf-8"): String {
        pages[path] = MockResponse().setBody(body).setHeader("Content-Type", type)
        return web.url(path).toString()
    }

    private fun film(id: String, name: String, year: String) = cine.film(id, name, year)
    /** What Cinemeta says to an id it's asked as the wrong kind, or an episode's: next to nothing. */
    private fun bare(id: String, name: String, year: String) =
        cine.answer("/meta/movie/$id.json", """{"meta":{"id":"$id","type":"movie","name":"$name","releaseInfo":"$year","runtime":"47 min"}}""")
    private fun nothing(type: String, id: String) = cine.answer("/meta/$type/$id.json", "{}")
    private fun series(id: String, name: String) = cine.details("series", id, name, videos = listOf(FakeAddons.episode(id, 1, 1), FakeAddons.episode(id, 1, 2)))

    @Test fun aSeriesNeverOpensAsSomeOtherFilm() {
        series("tt0903747", "Breaking Bad")
        film("tt0903747", "Mirror", "1975") // what Cinemeta really answers for this id as a film
        val t = find("https://www.imdb.com/title/tt0903747/") as Title
        assertEquals("Breaking Bad" to "series", t.item.name to t.item.type)
        nothing("series", "tt1375666"); film("tt1375666", "Inception", "2010")
        val f = find("Check this out https://www.imdb.com/title/tt1375666/?ref_=ext_shr") as Title
        assertEquals(listOf("Inception", "movie", "2010", "tt1375666"), listOf(f.item.name, f.item.type, f.item.releaseInfo, f.item.id))
        // Its page opens with what's known already.
        assertEquals("Inception", app.kinostash.android.ui.MetaCache.get("movie", "tt1375666")?.name)
    }

    @Test fun whenTheSeriesCantBeAskedForItIsntAFilmEither() {
        // The film's answer is there, but the question whether it's a series went unanswered.
        film("tt0903748", "Mirror", "1975")
        cine.answer("/meta/series/tt0903748.json", "not json")
        assertEquals(None(Why.NO_ANSWER), find("https://www.imdb.com/title/tt0903748/"))
        series("tt0903748", "Breaking Bad")
        assertEquals("nothing is remembered of a lookup that failed", "Breaking Bad", (find("https://www.imdb.com/title/tt0903748/") as Title).item.name)
    }

    @Test fun oneEpisodesLinkLeadsToItsSeriesByName() {
        nothing("series", "tt2301451"); bare("tt2301451", "Ozymandias", "2013")
        assertEquals(None(Why.ONE_EPISODE, "Ozymandias"), find("https://www.imdb.com/title/tt2301451/"))
        assertEquals(Words("Breaking Bad"), find("https://www.imdb.com/title/tt2301451/", "\"Breaking Bad\" Ozymandias (TV Episode 2013) - IMDb"))
    }

    @Test fun stremioLinksOpenAtTheirEpisode() {
        series("tt0903747", "Breaking Bad")
        val t = find("stremio:///detail/series/tt0903747/tt0903747%3A1%3A2") as Title
        assertEquals("tt0903747" to "tt0903747:1:2", t.item.id to t.videoId)
        assertEquals("a link that says it's a series isn't asked as a film", 0, cine.asked.count { it.startsWith("/meta/movie/") })
        assertEquals(Words("the bear"), find("stremio:///search?search=the%20bear"))
        assertEquals(None(Why.ADDON), find("https://torrentio.strem.fun/manifest.json"))
    }

    @Test fun animeGoesByItsImdbTitleLikeInTheCatalogs() {
        cine.answer("/meta/series/mal:25777.json", """{"meta":{"id":"kitsu:8671","type":"series","name":"Attack on Titan Season 2","imdb_id":"tt2560140","videos":[{"id":"kitsu:8671:1","episode":1}]}}""")
        series("tt2560140", "Attack on Titan")
        (find("https://myanimelist.net/anime/25777/Shingeki_no_Kyojin_Season_2") as Title).run { assertEquals("tt2560140" to "Attack on Titan", item.id to item.name) }
        // A film among them.
        cine.answer("/meta/series/kitsu:11614.json", """{"meta":{"id":"kitsu:11614","type":"movie","name":"Kimi no Na wa.","imdb_id":"tt5311514","videos":[]}}""")
        film("tt5311514", "Your Name.", "2016")
        (find("https://kitsu.app/anime/11614") as Title).run { assertEquals(listOf("tt5311514", "movie", "Your Name."), listOf(item.id, item.type, item.name)) }
        // One without: as the anime addon has it.
        cine.answer("/meta/series/kitsu:99.json", """{"meta":{"id":"kitsu:99","type":"series","name":"Rare","videos":[{"id":"kitsu:99:1","episode":1}]}}""")
        assertEquals("kitsu:99", (find("https://kitsu.app/anime/99") as Title).item.id)
        // No addon knows the number: the name in the link does.
        assertEquals(Words("Shingeki no Kyojin"), find("https://myanimelist.net/anime/16498/Shingeki_no_Kyojin"))
    }

    @Test fun aPageThatLinksToOneTitleIsAboutThatOne() {
        nothing("series", "tt1160419"); film("tt1160419", "Dune", "2021")
        val url = page("/film/dune-2021/", """<html><head><meta property="og:title" content="Dune (2021)" /><title>&lrm;Dune (2021) directed by Denis Villeneuve &bull; Letterboxd</title></head><body>${"x".repeat(400_000)}
            <a href="http://www.imdb.com/title/tt1160419/maindetails">IMDb</a> <a href="https://www.imdb.com/title/tt1160419/">again</a></body></html>""")
        assertEquals("tt1160419", (find(url) as Title).item.id)
        // Found once, it isn't fetched again.
        find(url)
        assertEquals(1, asked.size)
        // One about several says nothing; its name does.
        val list = page("/best", """<title>Heat (1995) and others</title><a href="https://www.imdb.com/title/tt0113277/">1</a><a href="https://www.imdb.com/title/tt0122690/">2</a>""")
        assertEquals(Words("Heat"), find(list))
        assertEquals(0, cine.asked.count { "tt0113277" in it })
    }

    @Test fun aNameAndItsYearAreEnoughWhenOnlyOneTitleFits() {
        cine.finds("movie/top", "dune", Triple("tt0087182", "Dune", "1984"), Triple("tt1160419", "Dune", "2021"), Triple("tt9", "Planet Dune", "2021"))
        cine.finds("series/top", "dune", Triple("tt0142032", "Dune", "2000"))
        assertEquals("tt1160419", (find("https://trakt.tv/movies/dune-2021") as Title).item.id)
        assertEquals("tt0087182", (find("Dune (1984)") as Title).item.id)
        assertEquals("tt0142032", (find("Dune (TV Mini Series 2000) - IMDb") as Title).item.id)
        // Another site's year is one off.
        assertEquals("tt1160419", (find("https://trakt.tv/movies/dune-2020") as Title).item.id)
        // None from then: a search for all of it, which may be the name.
        assertEquals(Words("dune 1950"), find("https://trakt.tv/movies/dune-1950"))
        assertEquals(Words("Dune"), find("Dune (1950)"))
        // Two of that name in one year: not for us to choose.
        cine.finds("movie/top", "Twins", Triple("tt11", "Twins", "1988")); cine.finds("series/top", "Twins", Triple("tt12", "Twins", "1988–1989"))
        assertEquals(Words("Twins"), find("Twins (1988)"))
        assertEquals("tt11", (find("Twins (1988 film)") as Title).item.id)
    }

    @Test fun thePagesNameIsUsedWhenTheLinkHasNone() {
        val netflix = page("/title/81231974", """<html lang="en"><head><title>Watch Wednesday | Netflix Official Site</title><meta content="Watch Wednesday | Netflix Official Site" property="og:title"/></head></html>""")
        assertEquals(Words("Wednesday"), find(Clue(page = netflix)))
        val video = page("/oembed", """{"title":"The Odyssey | Official Trailer","author_name":"Universal"}""", "application/json")
        assertEquals(Words("The Odyssey"), find(Clue(page = video)))
        val entities = page("/schindler", """<title>Schindler&#39;s List &amp; more &#8212; Wikipedia</title>""")
        assertEquals(Words("Schindler's List & more"), find(Clue(page = entities)))
        // The site's own name and the kind of page are left out, whatever the site.
        val allocine = page("/film/1", """<title>Inception - Film 2010 - AlloCin&eacute;</title><meta property="og:title" content="Inception"><meta property="og:type" content="video.movie"><meta property="og:site_name" content="AlloCin&eacute;">""")
        cine.finds("movie/top", "Inception", Triple("tt1375666", "Inception", "2010"), Triple("tt7", "Inception", "2014"))
        assertEquals("tt1375666", (find(Clue(page = allocine)) as Title).item.id)
        // A headline isn't a title's name, and an episode's page is called after the episode.
        assertEquals(None(Why.NO_TITLE), find(page("/news", "<title>BBC News - Breaking news, video and the latest top stories from the U.S. and around the world</title>")))
        assertEquals(None(Why.NO_TITLE), find(page("/e1", """<title>Good News About Hell</title><meta property="og:type" content="video.episode"><meta property="og:title" content="Good News About Hell">""")))
        // TVmaze and others put the id among their data.
        series("tt11280740", "Severance")
        assertEquals("tt11280740", (find(page("/shows/44933", """{"id":44933,"name":"Severance","externals":{"thetvdb":371980,"imdb":"tt11280740"}}""", "application/json")) as Title).item.id)
        // What was only a guess gives way to it, and is used when there's nothing better.
        assertEquals(Words("Wednesday"), find(Clue(page = netflix, guess = Named("look at this"))))
        assertEquals(Words("look at this"), find(Clue(page = web.url("/gone").toString(), guess = Named("look at this"))))
        // Slow Horses is in the message already: no need for the page.
        asked.clear()
        assertEquals(Words("Slow Horses"), find(Clue(named = Named("Slow Horses"), page = netflix)))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun aShortLinkIsWhereItLeads() {
        fun leads(from: String, to: String): String {
            pages[from] = MockResponse().setResponseCode(302).setHeader("Location", to)
            return web.url(from).toString()
        }
        // To a page that won't talk to apps, but has the id in its address.
        film("tt0116290", "Fargo", "1996"); nothing("series", "tt0116290")
        pages["/title/tt0116290/"] = MockResponse().setResponseCode(403)
        assertEquals("tt0116290", (find(leads("/s1", "/title/tt0116290/")) as Title).item.id)
        // Only a name there: that's searched for, unless the page has better.
        pages["/us/movie/the-spartan"] = MockResponse().setResponseCode(403)
        assertEquals(Words("the spartan"), find(leads("/s2", "/us/movie/the-spartan")))
        film("tt0116291", "Ronin", "1998"); nothing("series", "tt0116291")
        page("/film/ronin/", """<title>Ronin</title><a href="https://www.imdb.com/title/tt0116291/maindetails">IMDb</a>""")
        assertEquals("tt0116291", (find(leads("/s3", "/film/ronin/")) as Title).item.id)
        assertEquals(None(Why.NO_TITLE), find(leads("/s4", "/gone")))
    }

    @Test fun nothingToFind() {
        assertEquals(None(Why.NO_TITLE), find("https://www.imdb.com/name/nm0000138/"))
        assertEquals(None(Why.NO_TITLE), find(web.url("/gone").toString()))
        assertEquals(None(Why.NO_TITLE), find(page("/wall", "<title>Just a moment...</title>")))
        assertEquals(None(Why.NO_TITLE), find(page("/film.mp4", "x".repeat(1000), "video/mp4")))
        nothing("series", "tt9999999"); nothing("movie", "tt9999999")
        assertEquals(None(Why.UNKNOWN), find("tt9999999"))
        // Nobody home.
        val gone = web.url("/late").toString(); web.shutdown()
        assertEquals(None(Why.NO_ANSWER), find(gone))
        assertEquals("the name in the message still helps", Words("Heat"), find("“Heat” $gone"))
        cine.down = true
        assertEquals(None(Why.NO_ANSWER), find("tt9999998"))
        assertEquals(Words("Heat"), find("Heat, tt9999998"))
    }

    @Test fun rightAfterInstallingItWaitsForTheFirstAddon() {
        series("tt0903747", "Breaking Bad")
        val addon = Core.addons.addons.value.first()
        Core.addons.remove(addon)
        assertTrue(Core.addons.addons.value.isEmpty())
        val late = Thread { Thread.sleep(400); addons.install() }.apply { start() }
        assertEquals("Breaking Bad", (find("stremio:///detail/series/tt0903747/tt0903747:1:1") as Title).item.name)
        late.join()
        assertNull(app.kinostash.android.data.TitleFinder.known(Clue(id = "tt5")))
    }
}

package app.kinostash.desktop

import app.kinostash.android.data.TitleLinks
import app.kinostash.android.data.TitleLinks.Named
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What links and shared messages say about a title, before anything is looked up. */
class TitleLinksTest {
    private fun read(text: String, subject: String? = null) = TitleLinks.read(text, subject)!!
    private fun said(text: String, subject: String? = null) = read(text, subject).let { it.named ?: it.guess }

    @Test fun idsAreFoundWhereverTheyAre() {
        for (text in listOf(
            "tt0903747", " tt0903747 ", "https://www.imdb.com/title/tt0903747/", "https://m.imdb.com/title/tt0903747/?ref_=ext_shr_lnk", "imdb.com/title/tt0903747",
            "https://www.imdb.com/de/title/tt0903747/episodes/?season=2", "Breaking Bad (2008)\nhttps://www.imdb.com/title/tt0903747/", "seen this? (https://www.imdb.com/title/tt0903747/).",
            "https://www.strem.io/s/series/breaking-bad-0903747", "https://www.strem.io/s/series/breaking-bad-903747", "stremio:///detail/series/tt0903747", "https://web.stremio.com/#/detail/series/tt0903747",
            "https://example.org/watch?imdb=tt0903747&x=1",
        )) assertEquals(text, "tt0903747", read(text).id)
        assertEquals("tt10872600", read("https://www.imdb.com/title/tt10872600/").id)
        assertEquals("tt1375666", read("https://www.strem.io/s/movie/inception-1375666").let { assertEquals("movie", it.type); it.id })
        // Pages about people and lists aren't a title.
        for (text in listOf("https://www.imdb.com/name/nm0000138/", "https://www.imdb.com/chart/top/")) read(text).run { assertNull(text, id); assertNull(text, page); assertNull(text, named) }
    }

    @Test fun stremioLinksTellTheKindAndTheEpisode() {
        val c = read("stremio:///detail/series/tt0903747/tt0903747%3A1%3A3?autoPlay=true")
        assertEquals(listOf("tt0903747", "series", "tt0903747:1:3"), listOf(c.id, c.type, c.videoId))
        assertNull(read("stremio:///detail/movie/tt1375666/tt1375666").videoId)
        assertEquals("kitsu:7442", read("stremio://detail/anime/kitsu%3A7442").id)
        assertEquals("the bear", read("stremio:///search?search=the%20bear").named?.name)
        assertEquals("https://torrentio.strem.fun/providers=yts/manifest.json", read("https://torrentio.strem.fun/providers=yts/manifest.json").addon)
        assertEquals("stremio://torrentio.strem.fun/manifest.json", read("stremio://torrentio.strem.fun/manifest.json").addon)
    }

    @Test fun animeSitesNumbersAreIds() {
        assertEquals("kitsu:7442", read("https://kitsu.app/anime/7442").id)
        assertEquals("attack on titan", read("https://kitsu.app/anime/attack-on-titan").named?.name)
        read("https://myanimelist.net/anime/16498/Shingeki_no_Kyojin?q=attack").run { assertEquals("mal:16498", id); assertEquals("Shingeki no Kyojin", named?.name) }
        assertEquals("anilist:16498", read("https://anilist.co/anime/16498/Shingeki-no-Kyojin/").id)
        assertEquals("anidb:69", read("https://anidb.net/anime/69").id)
    }

    @Test fun theNameIsInTheLink() {
        for ((link, name) in listOf(
            "https://www.themoviedb.org/movie/27205-inception?language=de" to Named("inception", type = "movie"),
            "https://www.themoviedb.org/tv/95396-severance/season/1/episode/2" to Named("severance", type = "series"),
            "https://www.themoviedb.org/movie/530915-1917" to Named("1917", type = "movie"),
            "https://trakt.tv/movies/inception-2010" to Named("inception", 2010, "movie", "inception 2010"),
            "https://trakt.tv/movies/blade-runner-2049-2017" to Named("blade runner 2049", 2017, "movie", "blade runner 2049 2017"),
            "https://trakt.tv/movies/1917-2019" to Named("1917", 2019, "movie", "1917 2019"),
            "https://trakt.tv/shows/severance/seasons/1/episodes/2" to Named("severance", type = "series"),
            "https://letterboxd.com/film/dune-2021/" to Named("dune", 2021, text = "dune 2021"),
            "https://letterboxd.com/someone/film/wargames/1/" to Named("wargames"),
            "https://letterboxd.com/film/1917/" to Named("1917"),
            "https://www.justwatch.com/us/movie/inception" to Named("inception", type = "movie"),
            "https://www.justwatch.com/uk/tv-show/severance/season-2" to Named("severance", type = "series"),
            "https://www.rottentomatoes.com/m/spider_man_no_way_home" to Named("spider man no way home", type = "movie"),
            "https://www.rottentomatoes.com/tv/the_bear/s02/e06" to Named("the bear", type = "series"),
            "https://www.metacritic.com/movie/blade-runner-2049/" to Named("blade runner 2049", type = "movie"),
            "https://tv.apple.com/us/show/severance/umc.cmc.1srk2goyh2q2zdxcx605w8vtx" to Named("severance", type = "series"),
            "https://www.crunchyroll.com/de/series/GR751KNZY/attack-on-titan" to Named("attack on titan", type = "series"),
            "https://www.disneyplus.com/de-de/series/the-bear/4xBJl2v3xLPN" to Named("the bear", type = "series"),
            "https://www.hulu.com/series/shogun-3e05fcb7-6c2c-4a4d-8a4e-0a3b0f0a1b2c" to Named("shogun", type = "series"),
            "https://www.tvmaze.com/shows/44933/severance" to Named("severance", type = "series"),
            "https://thetvdb.com/series/severance" to Named("severance", type = "series"),
            "https://mubi.com/en/us/films/in-the-mood-for-love" to Named("in the mood for love", type = "movie"),
            "https://watch.plex.tv/movie/inception-2010" to Named("inception", 2010, "movie", "inception 2010"),
            "https://en.wikipedia.org/wiki/Dune_(2021_film)" to Named("Dune", 2021, "movie"),
            "(https://en.wikipedia.org/wiki/Severance_(TV_series))" to Named("Severance", type = "series"),
            "https://en.m.wikipedia.org/wiki/Schindler%27s_List" to Named("Schindler's List"),
            "https://www.google.com/search?q=the+bear&oq=the" to Named("the bear"),
        )) assertEquals(link, name, read(link).named)
        // No name in these: their page has it.
        for ((link, page) in listOf(
            "https://boxd.it/29qU" to "https://boxd.it/29qU",
            "https://www.netflix.com/de/title/81231974?s=a&trkid=13747225" to "https://www.netflix.com/title/81231974",
            "https://www.netflix.com/watch/81231974" to "https://www.netflix.com/title/81231974",
            "https://youtu.be/YoHD9XEInc0?si=abc" to "https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3DYoHD9XEInc0",
            "https://www.youtube.com/watch?v=YoHD9XEInc0&t=3" to "https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3DYoHD9XEInc0",
            "https://www.themoviedb.org/movie/27205" to "https://www.themoviedb.org/movie/27205",
            "https://www.allocine.fr/film/fichefilm_gen_cfilm=143692.html" to "https://www.allocine.fr/film/fichefilm_gen_cfilm=143692.html",
            "https://play.hbomax.com/show/14f9834d-bc23-41a8-ab61-5c8abdbea505" to "https://play.hbomax.com/show/14f9834d-bc23-41a8-ab61-5c8abdbea505",
        )) read(link).run { assertNull(link, named); assertEquals(link, page, this.page) }
        // These know the title exactly, so their page goes before the words in the link.
        for (link in listOf("https://www.themoviedb.org/movie/27205-inception", "https://letterboxd.com/film/dune-2021/", "https://en.wikipedia.org/wiki/Dune_(2021_film)", "https://thetvdb.com/series/severance", "https://some.blog/2026/best-films"))
            assertTrue(link, read(link).pageFirst)
        assertEquals("https://letterboxd.com/film/wargames/", read("https://letterboxd.com/someone/film/wargames/1/").page)
        assertEquals("https://api.tvmaze.com/shows/44933", read("https://www.tvmaze.com/shows/44933/severance").page)
        assertEquals(Named("inception"), read("https://www.google.com/sorry/index?continue=https://www.google.com/search%3Fq%3Dinception%26hl%3Den&q=EgSgT2p1GOuDqdkG").named)
        assertEquals(Named("the bear"), read("https://consent.google.co.uk/ml?continue=https://www.google.co.uk/search?q%3Dthe%2Bbear&gl=GB").named)
        // Articles: the page is asked, and its address is only a guess.
        for ((link, guess) in listOf(
            "https://www.indiewire.com/criticism/movies/past-lives-review-celine-song-1234802353/" to "past lives",
            "https://www.vulture.com/article/movie-review-past-lives-celine-song.html" to null,
            "https://variety.com/2025/film/news/wicked-for-good-box-office-1236587654/" to "wicked for good box office",
            "https://www.bbc.com/news" to null,
        )) read(link).let { assertEquals(link, listOf(null, guess, link), listOf(it.named, it.guess?.name, it.page)) }
        // These turn apps away, so they aren't asked.
        for (link in listOf("https://trakt.tv/movies/inception-2010", "https://www.crunchyroll.com/series/GR751KNZY/attack-on-titan")) assertNull(link, read(link).page)
    }

    @Test fun whatAppsSendWhenSharing() {
        for ((text, name) in listOf(
            "Seen “Wednesday” on Netflix yet?\n\nhttps://www.netflix.com/title/81231974?s=a&trkid=13747225&t=wha" to Named("Wednesday"),
            "Seen \"Wednesday\" on Netflix yet? https://www.netflix.com/title/81231974" to Named("Wednesday"),
            "Schon „Wednesday“ auf Netflix gesehen? https://www.netflix.com/title/81231974" to Named("Wednesday"),
            "Hey I'm watching The Boys. Check it out now on Prime Video! https://watch.amazon.com/detail?gti=amzn1.dv.gti.x" to Named("The Boys"),
            "Hey I’m watching Mr. Robot. Check it out now on Prime Video!\nhttps://app.primevideo.com/detail?gti=amzn1.dv.gti.x" to Named("Mr. Robot"),
            "Check out The Bear on Disney+! https://disneyplus.com/browse/entity-05eb6a8e" to Named("The Bear"),
            "Check out Inception (2010) on IMDb" to Named("Inception", 2010),
            "Dune: Part Two (2024)\nhttps://boxd.it/abc" to Named("Dune: Part Two", 2024),
            "🎬 “Past Lives” (2023) ❤️ https://example.org/x" to Named("Past Lives", 2023),
            "Severance is streaming on Apple TV+" to Named("Severance"),
            "Watch Slow Horses on Apple TV https://tv.apple.com/x" to Named("Slow Horses"),
        )) assertEquals(text, name, read(text).named)
        // A browser sends the page's name along.
        for ((subject, name) in listOf(
            "Watch Wednesday | Netflix Official Site" to Named("Wednesday"),
            "Breaking Bad (TV Series 2008–2013) - IMDb" to Named("Breaking Bad", 2008, "series"),
            "\"Breaking Bad\" Ozymandias (TV Episode 2013) - IMDb" to Named("Breaking Bad", type = "series"),
            "Severance (TV Series 2022– ) ⭐ 8.7 | Drama, Mystery, Sci-Fi" to Named("Severance", 2022, "series"),
            "Watch \"Inception (2010) Official Trailer #1 - Christopher Nolan Movie HD\" on YouTube" to Named("Inception", 2010),
        )) assertEquals(subject, name, read("https://example.org/a", subject).named)
        // The link's own name, spelled as the message has it.
        assertEquals(Named("Spider-Man: No Way Home", type = "movie", text = "spider man no way home"), read("https://www.rottentomatoes.com/m/spider_man_no_way_home", "Spider-Man: No Way Home | Rotten Tomatoes").named)
        // Talk around a link is only a guess, and what's in the link goes first.
        read("omg you have to see this https://www.rottentomatoes.com/m/inception").run { assertEquals("inception", named?.name) }
        read("omg you have to see this https://youtu.be/YoHD9XEInc0").run { assertNull(named); assertEquals("omg you have to see this", guess?.name) }
    }

    @Test fun namesOfPages() {
        for ((title, name) in listOf(
            "Inception (2010) - IMDb" to Named("Inception", 2010),
            "Inception (2010) — The Movie Database (TMDB)" to Named("Inception", 2010),
            "Severance (TV Series 2022) — The Movie Database (TMDB)" to Named("Severance", 2022, "series"),
            "\u200EDune (2021) directed by Denis Villeneuve • Reviews, film + cast • Letterboxd" to Named("Dune", 2021),
            "Dune (2021 film) - Wikipedia" to Named("Dune", 2021, "movie"),
            "Severance (TV series) - Wikipedia" to Named("Severance", type = "series"),
            "Schindler's List - Wikipedia" to Named("Schindler's List"),
            "Severance - TheTVDB.com" to Named("Severance"),
            "Severance | TVmaze" to Named("Severance"),
            "\u200EWatch Severance - Show - Apple TV" to Named("Severance"),
            "Inception | Rotten Tomatoes" to Named("Inception"),
            "Inception Reviews - Metacritic" to Named("Inception"),
            "Inception streaming: where to watch movie online?" to Named("Inception streaming: where to watch movie online?"),
            "Inception streaming: where to watch movie online? - JustWatch" to Named("Inception"),
            "Prime Video: The Boys - Season 1" to Named("The Boys"),
            "Watch The Bear | Disney+" to Named("The Bear"),
            "Mission: Impossible - Dead Reckoning Part One (2023) - IMDb" to Named("Mission: Impossible - Dead Reckoning Part One", 2023),
            "Mission: Impossible - Fallout | Netflix" to Named("Mission: Impossible - Fallout"),
            "WEDNESDAY Season 2 | Official Trailer | Netflix" to Named("WEDNESDAY"),
            "The Odyssey | Official Trailer" to Named("The Odyssey"),
            "The Odyssey - Official Teaser Trailer (2026)" to Named("The Odyssey", 2026),
            "Dune: Part Two | Official Trailer 3" to Named("Dune: Part Two"),
            "Trailer Park Boys | Netflix" to Named("Trailer Park Boys"),
            "Watch Dogs (2016)" to Named("Watch Dogs", 2016),
            "2012 (2009) - IMDb" to Named("2012", 2009),
            "(500) Days of Summer (2009)" to Named("(500) Days of Summer", 2009),
            "Blade Runner 2049 (2017) - IMDb" to Named("Blade Runner 2049", 2017),
            "What If...? (TV Series 2021–2024) - IMDb" to Named("What If...?", 2021, "series"),
            "Max | Netflix" to Named("Max"),
            "'Severance' Season 2 Review: Apple TV+'s Twisty Sci-Fi Thriller Finally Delivers Answers, But Not in the Way You Think" to Named("Severance"),
            "‘Dune: Part Two’ Review: Villeneuve’s Spectacular Sequel Goes Heavy On Mythos" to Named("Dune: Part Two"),
            "Why everyone is talking about ‘Schindler’s List’ again" to Named("Schindler’s List"),
            "Barbie review – a riotous, candy-coloured feminist fable | Movies | The Guardian" to Named("Barbie"),
            "Dune: Part Two Movie Review: Bigger and better" to Named("Dune: Part Two"),
            "Oppenheimer – Review | Empire Online" to Named("Oppenheimer"),
            "The Bear | Watch Full Episodes | Disney+" to Named("The Bear"),
            "Watch The Bear Streaming Online | Hulu" to Named("The Bear"),
            "Watch The Last of Us | HBO Max" to Named("The Last of Us"),
            "Rent Inception (2010) Full Movie on Plex" to Named("Inception", 2010),
            "In the Mood for Love (2000) | MUBI" to Named("In the Mood for Love", 2000),
            "Incepcja | Film 2010 | Filmweb" to Named("Incepcja", 2010, "movie"),
            "Origen - Película 2010 - SensaCine.com" to Named("Origen - Película 2010 - SensaCine.com"),
            "Home (2015) - IMDb" to Named("Home", 2015),
        )) assertEquals(title, name, TitleLinks.pageTitle(title)?.first)
        assertEquals(Named("Origen", 2010, "movie"), TitleLinks.pageTitle("Origen - Película 2010 - SensaCine.com", "SensaCine.com")?.first)
        assertEquals(Named("Dark", 2017, "series"), TitleLinks.pageTitle("Dark - Série 2017 - AlloCiné", "AlloCiné")?.first)
        for (title in listOf("Making sure you're not a bot!", "Error 403 Forbidden", "Netflix", "IMDb", "Just a moment...", "Google Search", "Access Denied", "404 Not Found", "Sign in - Google Accounts", "")) assertNull(title, TitleLinks.pageTitle(title))
    }

    @Test fun selectedWordsAreTheName() {
        assertEquals("Inception", said("Inception")?.name)
        assertEquals("Watch Dogs", said(" Watch Dogs ")?.name)
        assertEquals("Dune: Part Two", said("“Dune: Part Two”,")?.name)
        assertEquals("tt1375666", read("Inception, tt1375666").id)
        assertNull(TitleLinks.read("…"))
        assertNull(TitleLinks.read("   "))
        // A paragraph isn't a name.
        assertNull(TitleLinks.read("It was a long evening and nobody could agree on anything, so in the end we watched two episodes of something else entirely."))
    }

    @Test fun ordinarySearchesAreLeftAlone() {
        for (q in listOf("dune", "S01/E02", "spider-man.no.way.home", "tt", "tt123", "the office us", "24/7", "www", "http", "fast & furious 7", "mal: the movie", "1917", "imdb.com")) assertNull(q, TitleLinks.inSearch(q))
        for (q in listOf("https://", "tt0903747", "kitsu:7442", "https://x", "letterboxd.com/film/heat/")) if (q != "https://") assertNotNull(q, TitleLinks.inSearch(q))
        // Pasting something enormous is no problem.
        val t = System.nanoTime()
        TitleLinks.inSearch("(“a ".repeat(200_000)); TitleLinks.read("a(b(“c\n".repeat(100_000), "Watch ".repeat(50_000))
        assertTrue("took ${(System.nanoTime() - t) / 1_000_000} ms", System.nanoTime() - t < 2_000_000_000L)
    }

    @Test fun aNameWithItsYearGoesBeforeTalkInQuotes() {
        assertEquals(Named("Dune", 2021), said("Dune (2021) is “amazing”"))
        assertEquals(Named("Heat", 1995), said("Heat (1995): \"the best of them all\" https://example.org/x"))
        assertEquals(Named("Past Lives", 2023), said("🎬 “Past Lives” (2023), better than Dune (2021)"))
        assertEquals(Named("Breaking Bad", type = "series"), said("\"Breaking Bad\" Ozymandias (TV Episode 2013) - IMDb"))
    }

    @Test fun anAddonsLinkIsReadToItsEnd() {
        // All its settings are in its address, which gets long.
        val link = "https://aio.example.org/" + "eyJzZXR0aW5ncyI6".repeat(1_000) + "/manifest.json"
        assertEquals(link, read(link).addon)
        assertEquals(link, read("Try this one: $link and tell me").addon)
        assertEquals(link, TitleLinks.inSearch(link)?.addon)
        assertTrue(TitleLinks.isLink(link))
    }

    @Test fun whatIsNothingButALink() {
        for (t in listOf("https://www.imdb.com/title/tt0903747/", " tt0903747\n", "kitsu:7442", "imdb.com/title/tt0903747", "stremio:///detail/movie/tt1375666", "https://boxd.it/29qU")) assertTrue(t, TitleLinks.isLink(t))
        for (t in listOf(
            "", "  ", "heat", "Breaking Bad (2008)\nhttps://www.imdb.com/title/tt0903747/", "https://boxd.it/29qU and this", "see https://boxd.it/29qU", "tt0903747 tt1375666",
            "https://boxd.it/29qU\nhttps://boxd.it/abc", "fun main() { println(\"https://example.org\") }", "word ".repeat(2_000) + "https://boxd.it/29qU",
        )) assertTrue(t.take(80), !TitleLinks.isLink(t))
    }

    @Test fun theKindIsKnownFromTheLink() {
        for ((link, type) in listOf(
            "https://www.themoviedb.org/movie/27205" to "movie", "https://www.themoviedb.org/tv/95396" to "series", "https://www.tvmaze.com/shows/44933/severance" to "series",
            "https://letterboxd.com/film/dune-2021/" to null, "https://boxd.it/29qU" to null, "https://www.imdb.com/title/tt0903747/" to null, "https://some.blog/film/2024/heat-review" to null,
        )) assertEquals(link, type, read(link).type)
    }

    @Test fun nothingCanBringItDown() {
        // Front pages, and addresses that stop halfway.
        for (host in listOf(
            "en.wikipedia.org", "www.wikipedia.org", "www.themoviedb.org", "letterboxd.com", "boxd.it", "trakt.tv", "www.justwatch.com", "www.rottentomatoes.com", "www.metacritic.com", "tv.apple.com", "www.crunchyroll.com",
            "www.disneyplus.com", "www.hulu.com", "www.tvmaze.com", "thetvdb.com", "mubi.com", "watch.plex.tv", "www.google.com", "consent.google.co.uk", "youtu.be", "www.youtube.com", "www.netflix.com", "www.imdb.com", "m.imdb.com",
            "kitsu.app", "myanimelist.net", "anilist.co", "anidb.net", "www.strem.io", "web.stremio.com", "www.csfd.cz", "example.org", "1.2.3.4", "localhost",
        )) for (end in listOf(
            "", "/", "//", "///", "/?", "?", "?q", "?q=", "?q=%", "#", "#/", "#/detail", "#/detail/", "#/detail/series", "/wiki", "/wiki/", "/wiki/_", "/wiki/|", "/film", "/film/", "/film/-", "/movie/", "/movie/-", "/movie/27205-", "/tv/", "/tv/-/",
            "/shows/", "/anime", "/anime/", "/anime/x", "/anime/99999999999", "/title/", "/title/tt", "/s/", "/s/movie/", "/s/movie/-", "/s/series/x-", "/search", "/search?q=", "/search?q=%zz", "/sorry?continue=", "/sorry?continue=https://", "/watch", "/watch?v=", "/%", "/%%%", "/..", "/.", "/|",
        )) for (scheme in listOf("https://", "stremio://", "")) TitleLinks.parse("$scheme$host$end", null)
        // Anything at all, from pieces that mean something to it.
        val pieces = listOf(
            "https://", "http://", "stremio://", "stremio:///", "www.", "imdb.com/title/", "en.wikipedia.org", "/wiki/", "letterboxd.com/film/", "themoviedb.org/movie/", "google.com/search?", "strem.io/s/movie/", "youtu.be/", "kitsu.app/anime/",
            "/detail/series/", "/manifest.json", "tt0903747", "tt", "kitsu:1", " ", "  ", "\n", "\t", "\u00A0", "|", " | ", "•", "·", " - ", " — ", "–", ":", ": ", "“", "”", "„", "\"", "'", "’", "‘", "«", "»", "(", ")", "(2010)", "(TV Series 2008–2013)", "(film)", "2010", "[", "]", "{", "}",
            "%", "%2", "%zz", "%20", "%E2%80", "&", "?", "=", "q=", "continue=", "#", "/", "//", "\\", "$", "$1", "*", "+", "^", "<", ">", "Watch ", "Season 2", " Netflix", "Official Trailer", " review", "IMDb", " on ", "Seen ", "S01E02",
            "\u200E", "\uD83D", "\uDE00", "🎬", "İ", "ß", "\u0000", "\uFFFF", "a", "The ", "1917", "-", "_", ".", "..", "…", "@", "u:p@", ":80", ":99999", "[::1]", ",", ";", "!",
        )
        val html = listOf("<title>", "</title>", "<title", "<meta property=\"og:title\" content=\"", "<meta name='og:type' content='video.movie'>", "\">", "'>", "<", ">", "&amp;", "&#", "&#39;", "&#x110000;", "&#9999999;", "&eacute;", "&zacute;", "&x;", "{", "{\"title\":\"", "\"}", "imdb.com/title/tt0903747", "og:site_name") + pieces
        val random = java.util.Random(20261222)
        fun some(of: List<String>) = buildString { repeat(random.nextInt(14)) { append(of[random.nextInt(of.size)]) } }
        val until = System.nanoTime() + 6_000_000_000L
        var tried = 0
        while (tried < 150_000 && System.nanoTime() < until) {
            val text = some(pieces); val subject = if (random.nextInt(3) == 0) null else some(pieces); val page = some(html)
            try {
                TitleLinks.parse(text, subject); TitleLinks.pageTitle(text, subject); TitleLinks.isLink(text)
                app.kinostash.android.data.TitleFinder.parsePage(page)
            } catch (e: Throwable) { throw AssertionError("After $tried: " + listOf(text, subject, page).joinToString(" ¦ ") { t -> t.orEmpty().map { if (it in ' '..'~') "$it" else "\\u%04X".format(it.code) }.joinToString("") }, e) }
            tried++
        }
        assertTrue("only $tried tried", tried > 5_000)
    }

    @Test fun longOnesAreNoProblemEither() {
        val t = System.nanoTime()
        for (s in listOf("a", "a-", "-", "/", "%2", "%20", "(", "“a", "a.", "tt", "|", " | ", "a (2010) ", "https://", "https://a/", "=&", "q=", "\u0301", "🎬")) for (n in listOf(5_000, 60_000)) {
            val long = s.repeat(n / s.length)
            TitleLinks.parse("https://example.org/$long", long); TitleLinks.parse(long, "https://$long"); TitleLinks.isLink("https://x.org/$long")
        }
        assertTrue("took ${(System.nanoTime() - t) / 1_000_000} ms", System.nanoTime() - t < 10_000_000_000L)
    }

    private val hash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"

    @Test fun magnetsSayWhichTorrentAndWhatItsCalled() {
        val c = read("magnet:?xt=urn:btih:DD8255ECDC7CA55FB0BBF81323D87062DB1F6D1C&dn=Big.Buck.Bunny.2008.1080p.mkv&tr=udp%3A%2F%2Ftracker.example.org%3A1337&tr=https%3A%2F%2Ft.example.com%2Fannounce&ws=https%3A%2F%2Fx.example%2F").copy!!
        assertEquals(hash, c.infoHash); assertEquals("Big.Buck.Bunny.2008.1080p.mkv", c.name)
        assertEquals(listOf("udp://tracker.example.org:1337", "https://t.example.com/announce"), c.trackers)
        for (text in listOf(
            "magnet:?xt=urn:btih:$hash", " magnet:?dn=A+B&xt=urn:btih:$hash \n", "MAGNET:?XT=URN:BTIH:$hash", "magnet:?xt.1=urn:btih:$hash&xt.2=urn:btih:0000000000000000000000000000000000000000",
            "Here you go: magnet:?xt=urn:btih:$hash&dn=x.", "<a href=\"magnet:?dn=x&amp;xt=urn:btih:$hash&amp;tr=udp://t\">", hash, hash.uppercase(), "magnet:?xt=urn:btih:3WBFL3G4PSSV7MF37AJSHWDQMLNR63I4",
        )) assertEquals(text, hash, read(text).copy?.infoHash)
        // Copied with the spaces in its name left as they are.
        assertEquals("Dune Part Two (2024) 1080p", read("magnet:?xt=urn:btih:$hash&dn=Dune Part Two (2024) 1080p&tr=udp://t.example:80").copy!!.name)
        assertEquals("A B & C", read("magnet:?xt=urn:btih:$hash&dn=A+B+%26+C").copy!!.name)
        // Not a torrent the streaming server can open: its name can still be searched for.
        read("magnet:?xt=urn:btmh:1220caf1e1c30e81cb361b9ee167c4aa64228a7fa4fa9f6105232b28ad099f3a302e&dn=Dune.2021.1080p.mkv").run { assertNull(copy); assertEquals("Dune" to 2021, guess?.name to guess?.year) }
        assertNull(read("magnet:?dn=nothing.else").copy); assertNull(read("magnet:?xt=urn:btih:nothex").copy)
    }

    @Test fun aMessageAroundAMagnetHelps() {
        read("Dune: Part Two (2024)\nhttps://www.imdb.com/title/tt15239678/\nmagnet:?xt=urn:btih:$hash").run { assertEquals("tt15239678", id); assertEquals(hash, copy?.infoHash) }
        read("Dune: Part Two (2024)\nmagnet:?xt=urn:btih:$hash").run { assertEquals("Dune: Part Two" to 2024, named?.name to named?.year); assertEquals(hash, copy?.infoHash) }
        // A number like that in the middle of something is no torrent.
        assertNull(read("fixed in 5596041a0b1c2d3e4f5061728394a5b6c7d8e9f0, see https://github.com/a/b").copy)
    }

    @Test fun videosAreKnownByTheirAddress() {
        for ((link, name) in listOf(
            "https://media.example.org/films/Sintel.2010.1080p.mkv" to "films/Sintel.2010.1080p.mkv",
            "http://192.168.1.20:8080/Series/Severance/Season%202/S02E03.mkv?token=a.b" to "Severance/Season 2/S02E03.mkv",
            "https://example.org/live/news/master.m3u8" to "news",
            "https://example.org/a.MP4" to "a.MP4",
        )) read(link).copy!!.run { assertEquals(link, url); assertNull(infoHash); assertEquals(link, name, this.name) }
        for (link in listOf("https://example.org/a.html", "https://example.org/watch?file=a.mp4", "https://www.imdb.com/title/tt0903747/", "https://example.org/")) assertNull(link, read(link).copy)
    }

    @Test fun aMagnetInTheSearchBoxOrClipboardIsALink() {
        val magnet = "magnet:?xt=urn:btih:$hash&dn=Dune.2021.mkv"
        for (t in listOf(magnet, "  $magnet\n", hash, "magnet:?xt=urn:btih:$hash&dn=Dune Part Two 2024")) { assertTrue(t, TitleLinks.isLink(t)); assertEquals(t, hash, TitleLinks.inSearch(t)?.copy?.infoHash) }
        assertNull(TitleLinks.inSearch("magnet")); assertNull(TitleLinks.inSearch("deadbeef")); assertNull(TitleLinks.inSearch("the $hash"))
        org.junit.Assert.assertFalse(TitleLinks.isLink("see $magnet"))
    }
}

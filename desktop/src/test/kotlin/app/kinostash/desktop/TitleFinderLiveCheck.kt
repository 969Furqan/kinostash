package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleLinks
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in (KS_LIVE=1, real network): what real links lead to with the real addons, and how long that takes. */
class TitleFinderLiveCheck {
    @Test fun links() {
        assumeTrue(System.getenv("KS_LIVE") != null)
        Core.init(TestPlatform("linkslive"))
        val links = listOf(
            "https://www.imdb.com/title/tt1375666/", "https://www.imdb.com/title/tt0903747/", "https://www.imdb.com/title/tt2301451/", "https://www.imdb.com/title/tt11280740/",
            "https://boxd.it/29qU", "https://letterboxd.com/film/dune-2021/", "https://letterboxd.com/film/chernobyl/", "https://www.themoviedb.org/movie/27205-inception", "https://www.themoviedb.org/tv/95396-severance",
            "https://trakt.tv/movies/inception-2010", "https://trakt.tv/movies/wonder-woman-1984-2020", "https://trakt.tv/shows/severance", "https://www.justwatch.com/us/movie/inception",
            "https://www.rottentomatoes.com/m/inception", "https://www.rottentomatoes.com/m/wonder_woman_1984", "https://www.rottentomatoes.com/m/dune_2021", "https://www.netflix.com/title/81231974",
            "https://tv.apple.com/us/show/severance/umc.cmc.1srk2goyh2q2zdxcx605w8vtx", "https://en.wikipedia.org/wiki/Dune_(2021_film)", "https://de.wikipedia.org/wiki/Der_Untergang", "https://en.wikipedia.org/wiki/Schindler%27s_List",
            "https://youtu.be/YoHD9XEInc0", "https://www.metacritic.com/movie/inception/", "https://myanimelist.net/anime/16498/Shingeki_no_Kyojin", "https://anilist.co/anime/21519/Kimi-no-Na-wa/", "https://kitsu.app/anime/11614",
            "https://www.crunchyroll.com/series/GR751KNZY/attack-on-titan", "https://www.strem.io/s/movie/inception-1375666", "https://thetvdb.com/series/severance", "https://www.tvmaze.com/shows/44933/severance",
            "Past Lives (2023)", "Seen “Wednesday” on Netflix yet? https://www.netflix.com/title/81231974", "https://simkl.com/movies/472214/inception", "https://mubi.com/en/films/in-the-mood-for-love",
            "https://www.filmweb.pl/film/Incepcja-2010-500891", "https://www.allocine.fr/film/fichefilm_gen_cfilm=143692.html", "https://www.bbc.com/news",
        )
        runBlocking {
            for (a in listOf("https://v3-cinemeta.strem.io/manifest.json", "https://anime-kitsu.strem.fun/manifest.json")) Core.addons.install(a)
            links.chunked(8).forEach { some ->
                some.map { l -> async { val t = System.currentTimeMillis(); val f = TitleFinder.find(TitleLinks.read(l)!!); Triple(l, f, System.currentTimeMillis() - t) } }.awaitAll()
                    .forEach { (l, f, ms) -> println("LINK $l\n       ${ms} ms  " + if (f is TitleFinder.Title) "= ${f.item.name} (${f.item.releaseInfo}) ${f.item.type} ${f.item.id}" else "$f") }
            }
        }
    }
}

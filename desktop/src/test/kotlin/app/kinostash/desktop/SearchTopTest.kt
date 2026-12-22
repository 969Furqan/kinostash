package app.kinostash.desktop

import app.kinostash.android.data.AddonRepository.SearchSection
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.SearchTop
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.settle
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class SearchTopTest {
    private fun m(id: String, name: String, rating: String? = null) = MetaPreview(id, "movie", name, null, null, rating)
    private fun pick(query: String, sections: List<SearchSection>) = SearchTop.candidates(query, sections).firstOrNull()

    @Test fun exactNameWinsOverPrefixAndIgnoresPunctuation() {
        val out = pick("spider man", listOf(SearchSection("a", "A", listOf(
            m("tt2", "Spider-Man: Homecoming", "7.4"), m("tt1", "Spider-Man", "7.3"),
        ))))
        assertEquals("tt1", out?.id)
    }

    @Test fun tiesGoToTheTitleMoreCatalogsReturned() {
        val x = m("tt1", "Dune", "6.5"); val y = m("tt2", "Dune", "8.0")
        val out = pick("dune", listOf(SearchSection("a", "A", listOf(y, x)), SearchSection("b", "B", listOf(x))))
        assertEquals("tt1", out?.id)
    }

    @Test fun aFilmAndASeriesOfThatNameAreBothInTheRunning() {
        fun title(id: String, type: String, name: String) = MetaPreview(id, type, name, null, null)
        val film = title("tt1", "movie", "Fargo"); val series = title("tt2", "series", "Fargo")
        val both = SearchTop.candidates("fargo", listOf(SearchSection("a", "Movies", listOf(film)), SearchSection("b", "Series", listOf(series))))
        assertEquals(setOf("tt1", "tt2"), both.map { it.id }.toSet())
        // The one more people watch goes first; without numbers, the likelier one.
        assertEquals("tt2", SearchTop.settle(both) { if (it.id == "tt2") 175.0 else 15.0 }?.id)
        assertEquals("tt1", SearchTop.settle(both) { if (it.id == "tt1") 52.0 else 0.0 }?.id)
        assertEquals(both.first().id, SearchTop.settle(both) { 0.0 }?.id)
        // Clearly closer, by name or by place in its catalog: no need to ask.
        assertEquals(listOf("tt1"), SearchTop.candidates("fargo", listOf(SearchSection("a", "Movies", listOf(film)), SearchSection("b", "Series", listOf(title("tt3", "series", "Fargo Stories"))))).map { it.id })
        assertEquals(listOf("tt1"), SearchTop.candidates("fargo", listOf(
            SearchSection("a", "Movies", listOf(film)), SearchSection("b", "Series", listOf(title("tt8", "series", "X"), title("tt9", "series", "Y"), series)),
        )).map { it.id })
    }

    /** "Past Lives": the catalog has the film's details at hand, but looks up the forgotten series of that name slowly. */
    @Test fun anUnknownTitleDoesntWinBecauseItsDetailsAreLate() {
        val film = MetaPreview("tt7700001", "movie", "Past Lives Again", null, "2023"); val series = MetaPreview("tt7700002", "series", "Past Lives Again", null, "2003")
        val both = listOf(series, film)
        assertNull(settle(both, wait = false))
        assertEquals("tt7700002", settle(both, wait = true)?.id) // nothing is known of either
        MetaCache.put(MetaDetail(film.id, "movie", film.name, null, null, null, null, "2023", null, emptyList(), null, emptyList(), popularity = 0.4))
        assertNull(settle(both, wait = false))
        assertEquals("tt7700001", settle(both, wait = true)?.id)
    }

    @Test fun apostrophesAndAndMayBeLeftOut() {
        fun found(typed: String, name: String) = pick(typed, listOf(SearchSection("a", "A", listOf(m("tt9", "Something else"), m("tt1", name)))))?.id
        for ((typed, name) in listOf(
            "oceans eleven" to "Ocean's Eleven", "ocean’s eleven" to "Ocean's Eleven", "schindlers list" to "Schindler's List", "dont look up" to "Don't Look Up",
            "deadpool and wolverine" to "Deadpool & Wolverine", "deadpool wolverine" to "Deadpool & Wolverine", "sense & sensibility" to "Sense and Sensibility",
            "l'avventura" to "L'Avventura", "avventura" to "L’Avventura", "and" to "And",
        )) assertEquals(typed, if (typed == "avventura") null else "tt1", found(typed, name))
        val mine = listOf(LibraryItem("a", "movie", "Ocean's Eleven", null, 1), LibraryItem("b", "movie", "Deadpool & Wolverine", null, 2), LibraryItem("c", "movie", "L'Avventura", null, 3))
        fun inLibrary(typed: String) = SearchTop.libraryMatches(typed, mine).map { it.id }
        assertEquals(listOf("a"), inLibrary("oceans"))
        assertEquals(listOf("a"), inLibrary("ocean's el"))
        for (typed in listOf("deadpool a", "deadpool and", "deadpool and wolv", "deadpool & w")) assertEquals(typed, listOf("b"), inLibrary(typed))
        assertEquals(listOf("c"), inLibrary("avventura"))
    }

    @Test fun aYearTypedAfterTheNamePicksThatOne() {
        fun title(id: String, name: String, years: String?, type: String = "movie") = MetaPreview(id, type, name, null, years)
        val dunes = listOf(SearchSection("a", "Films", listOf(title("tt84", "Dune", "1984"), title("tt21", "Dune", "2021"), title("ttw", "Dune World", "2021"))),
            SearchSection("b", "Series", listOf(title("tts", "Dune", "2000", "series"))))
        assertEquals(listOf("tt21"), SearchTop.candidates("dune 2021", dunes).map { it.id })
        assertEquals("tt84", pick("Dune (1984)", dunes)?.id)
        assertEquals("tts", pick("dune 2000", dunes)?.id)
        assertNull("no Dune came out in 1950", pick("dune 1950", dunes))
        // A year that belongs to the name stays with it.
        val runner = listOf(SearchSection("a", "Films", listOf(title("tt1", "Blade Runner", "1982"), title("tt2", "Blade Runner 2049", "2017"))))
        assertEquals("tt2", pick("blade runner 2049", runner)?.id)
        assertEquals("tt2", pick("blade runner 2049 2017", runner)?.id)
        // A series counts for every year it ran.
        val shows = listOf(SearchSection("a", "Series", listOf(title("tt3", "Fargo", "2014–", "series"), title("tt4", "Lost", "2004–2010", "series"))))
        assertEquals("tt3", pick("fargo 2020", shows)?.id)
        assertEquals("tt4", pick("lost 2010", shows)?.id)
        assertNull(pick("lost 2011", shows))
        // Your library knows no years: the name finds it.
        val mine = listOf(LibraryItem("a", "movie", "Dune", null, 1), LibraryItem("b", "movie", "Blade Runner 2049", null, 2), LibraryItem("c", "movie", "Blade Runner", null, 3))
        assertEquals(listOf("a"), SearchTop.libraryMatches("dune 2021", mine).map { it.id })
        assertEquals(listOf("b"), SearchTop.libraryMatches("blade runner 2049", mine).map { it.id })
    }

    @Test fun noCloseMatchMeansNoTopResult() {
        assertNull(pick("matrix", listOf(SearchSection("a", "A", listOf(m("tt1", "The Animatrix"))))))
        assertNull(pick("x", listOf(SearchSection("a", "A", listOf(m("tt1", "X"))))))
    }

    @Test fun libraryMatchesEveryWordAsWordStart() {
        val items = listOf(
            LibraryItem("a", "series", "Breaking Bad", null, 1),
            LibraryItem("b", "movie", "Pokémon: Detective Pikachu", null, 3),
            LibraryItem("c", "series", "Bad Sisters", null, 2),
        )
        assertEquals(listOf("b"), SearchTop.libraryMatches("pokemon det", items).map { it.id })
        assertEquals(listOf("c", "a"), SearchTop.libraryMatches("bad", items).map { it.id })
        assertEquals(emptyList<String>(), SearchTop.libraryMatches("ad", items).map { it.id })
    }
}

class StorageSplitTest {
    @Test fun splitsWatchedOtherAndFree() {
        val (w, o) = app.kinostash.android.ui.StorageSplit.fractions(watched = 25, downloads = 50, free = 50)
        assertEquals(0.25f, w, 0.001f); assertEquals(0.25f, o, 0.001f)
    }
    @Test fun watchedNeverExceedsDownloadsAndEmptyDriveIsSafe() {
        val (w, o) = app.kinostash.android.ui.StorageSplit.fractions(watched = 90, downloads = 50, free = 0)
        assertEquals(1f, w, 0.001f); assertEquals(0f, o, 0.001f)
        assertEquals(0f to 0f, app.kinostash.android.ui.StorageSplit.fractions(0, 0, 0))
    }
}

class LastStreamsTest {
    private fun s(h: String) = app.kinostash.android.data.StreamItem("A", "1080p", "", h, 0, null, emptyList(), null)
    @Test fun lastPlayedMovesToTheFrontAndTheRestKeepTheirOrder() {
        val out = app.kinostash.android.data.LastStreams.pinFirst(listOf(s("a"), s("b"), s("c")), "c/0")
        assertEquals(listOf("c", "a", "b"), out.map { it.infoHash })
    }
    @Test fun unknownOrMissingKeyLeavesTheListAlone() {
        val list = listOf(s("a"), s("b"))
        assertEquals(list, app.kinostash.android.data.LastStreams.pinFirst(list, "zz/0"))
        assertEquals(list, app.kinostash.android.data.LastStreams.pinFirst(list, null))
    }
}

class RecentMatchesTest {
    @Test fun continuesWhatsTyped() {
        val recent = listOf("Breaking Bad", "bad sisters", "Pokémon", "break", "The Bear")
        assertEquals(listOf("Breaking Bad", "bad sisters"), SearchTop.recentMatches("bad", recent))
        assertEquals(listOf("Breaking Bad"), SearchTop.recentMatches("break", recent))
        assertEquals(listOf("Pokémon"), SearchTop.recentMatches("poke", recent))
        assertEquals(emptyList<String>(), SearchTop.recentMatches(" ", recent))
    }
}

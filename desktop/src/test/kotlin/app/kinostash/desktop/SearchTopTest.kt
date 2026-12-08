package app.kinostash.desktop

import app.kinostash.android.data.AddonRepository.SearchSection
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.SearchTop
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class SearchTopTest {
    private fun m(id: String, name: String, rating: String? = null) = MetaPreview(id, "movie", name, null, null, rating)

    @Test fun exactNameWinsOverPrefixAndIgnoresPunctuation() {
        val out = SearchTop.pick("spider man", listOf(SearchSection("a", "A", listOf(
            m("tt2", "Spider-Man: Homecoming", "7.4"), m("tt1", "Spider-Man", "7.3"),
        ))))
        assertEquals("tt1", out?.id)
    }

    @Test fun tiesGoToTheTitleMoreCatalogsReturned() {
        val x = m("tt1", "Dune", "6.5"); val y = m("tt2", "Dune", "8.0")
        val out = SearchTop.pick("dune", listOf(SearchSection("a", "A", listOf(y, x)), SearchSection("b", "B", listOf(x))))
        assertEquals("tt1", out?.id)
    }

    @Test fun noCloseMatchMeansNoTopResult() {
        assertNull(SearchTop.pick("matrix", listOf(SearchSection("a", "A", listOf(m("tt1", "The Animatrix"))))))
        assertNull(SearchTop.pick("x", listOf(SearchSection("a", "A", listOf(m("tt1", "X"))))))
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

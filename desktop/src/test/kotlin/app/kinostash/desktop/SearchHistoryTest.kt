package app.kinostash.desktop

import app.kinostash.android.data.SearchHistory
import org.junit.Assert.assertEquals
import org.junit.Test

/** Recent searches hold what was searched for, not every half word typed on the way. */
class SearchHistoryTest {
    private var now = 1_000_000L
    private val platform = TestPlatform("recent")
    private val history = SearchHistory(platform) { now }
    private fun wait(seconds: Int) { now += seconds * 1000L }

    @Test fun typingOnIsOneSearch() {
        history.add("dune")
        history.addTyped("bre"); wait(5)
        history.addTyped("breaking"); wait(20)
        history.addTyped("breaking bad")
        assertEquals(listOf("breaking bad", "dune"), history.items.value)
        // A few letters taken off again: still that one.
        wait(5); history.addTyped("breaking")
        assertEquals(listOf("breaking bad", "dune"), history.items.value)
        // Much later, "break" is a search of its own.
        wait(300); history.addTyped("break")
        assertEquals(listOf("break", "breaking bad", "dune"), history.items.value)
    }

    @Test fun aSearchYouMadeBeforeStaysWhenYouTypeMore() {
        history.add("star"); wait(600)
        history.addTyped("star"); wait(5)
        history.addTyped("star trek")
        assertEquals(listOf("star trek", "star"), history.items.value)
    }

    @Test fun anotherSearchIsKeptNextToIt() {
        history.addTyped("heat"); wait(5)
        history.addTyped("ronin")
        assertEquals(listOf("ronin", "heat"), history.items.value)
    }

    @Test fun openingAResultKeepsItsName() {
        history.addTyped("breaki"); wait(3)
        history.addOpened("breaki", "Breaking Bad")
        assertEquals(listOf("Breaking Bad"), history.items.value)
        // Something else than what was typed was opened: the search is kept as it was.
        history.addOpened("christian bale", "The Prestige")
        assertEquals(listOf("christian bale", "Breaking Bad"), history.items.value)
        history.addOpened("breaking bad", "Breaking Bad")
        assertEquals(listOf("Breaking Bad", "christian bale"), history.items.value)
        // Kept for next time.
        assertEquals(history.items.value, SearchHistory(platform).items.value)
    }

    @Test fun aLinkIsKeptByItsTitlesName() {
        history.add("https://www.imdb.com/title/tt1375666/"); wait(5)
        history.addTyped("Check this out https://boxd.it/29qU"); wait(5)
        history.add("tt1375666"); wait(5)
        assertEquals(emptyList<String>(), history.items.value)
        history.addOpened("https://www.imdb.com/title/tt1375666/", "Inception")
        assertEquals(listOf("Inception"), history.items.value)
    }
}

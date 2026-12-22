package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.StreamsNotice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What's kept from addons (a title's details, a search, its streams): how long, and what clears it. */
class KeptAnswersTest {
    private val addons = FakeAddons()
    private var now = 1_000_000L

    @Before fun setUp() { Core.init(TestPlatform("kept")); MetaCache.now = { now } }
    @After fun tearDown() { MetaCache.now = System::currentTimeMillis; addons.close() }

    private fun load(id: String) = runBlocking { MetaCache.load("series", id) }

    @Test fun detailsAreLookedUpAgainAfterAWhile() {
        val a = addons.catalogs("Cine", "series/shows")
        a.details("series", "tt900", "Show", videos = listOf(FakeAddons.episode("tt900", 1, 1)))
        addons.install()
        assertEquals(1, load("tt900")!!.videos.size)
        load("tt900")
        assertEquals(1, a.asked.count { it.startsWith("/meta/") })
        // Half an hour on there's a new episode.
        a.details("series", "tt900", "Show", videos = listOf(FakeAddons.episode("tt900", 1, 1), FakeAddons.episode("tt900", 1, 2)))
        now += 31 * 60_000L
        assertEquals(1, MetaCache.get("series", "tt900")!!.videos.size) // still there to show at once
        assertEquals(2, load("tt900")!!.videos.size)
        // Nobody answers: the older details do.
        now += 31 * 60_000L
        a.down = true
        assertEquals(2, load("tt900")!!.videos.size)
        assertNull(load("tt901"))
        // Play doesn't wait long for fresh ones.
        a.down = false
        a.details("series", "tt900", "Show", afterMs = 5_000)
        val t = System.currentTimeMillis()
        assertEquals(2, runBlocking { MetaCache.soon("series", "tt900", waitMs = 300) }!!.videos.size)
        assertTrue(System.currentTimeMillis() - t < 2_000)
    }

    @Test fun anotherAddonMeansAnotherAnswer() {
        val a = addons.catalogs("Cine", "movie/films")
        a.finds("movie/films", "heat", Triple("tt910", "Heat", "1995"))
        addons.streams("Quick").has("movie", "tt910", "Quick 480p" to 3)
        addons.install()
        runBlocking {
            assertEquals(1, Core.addons.search("heat").size)
            assertNotNull(Core.addons.cachedSearch("heat"))
            assertEquals(1, Core.addons.streams("movie", "tt910").size)
            // Kept: not asked again.
            Core.addons.search("heat"); Core.addons.streams("movie", "tt910")
            assertEquals(1, a.asked.count { it.startsWith("/catalog/") })
            addons.catalogs("Other", "movie/more").finds("movie/more", "heat", Triple("tt911", "Heat Wave", "2009"))
            addons.streams("Slow").has("movie", "tt910", "Slow 1080p" to 500)
            Core.addons.install(addons["Other"].url); Core.addons.install(addons["Slow"].url)
            assertNull(Core.addons.cachedSearch("heat"))
            assertEquals(2, Core.addons.search("heat").size)
            assertEquals(listOf("Slow 1080p", "Quick 480p"), Core.addons.streams("movie", "tt910").map { it.name })
        }
    }

    @Test fun anEmptySearchSaysWhy() {
        assertEquals("Nothing found for “heat”", StreamsNotice.nothingFound("heat", emptyList()).first)
        assertEquals("Couldn't reach Cinemeta", StreamsNotice.nothingFound("heat", listOf("Cinemeta")).first)
        assertEquals("You're offline", StreamsNotice.nothingFound("heat", listOf("Cinemeta"), online = false).first)
        assertEquals("Nothing to search with", StreamsNotice.nothingFound("heat", emptyList(), canSearch = false).first)
        assertNull(StreamsNotice.someMissing(emptyList()))
        assertEquals("A, B and C didn't answer, so some titles may be missing.", StreamsNotice.someMissing(listOf("A", "B", "C")))
    }
}

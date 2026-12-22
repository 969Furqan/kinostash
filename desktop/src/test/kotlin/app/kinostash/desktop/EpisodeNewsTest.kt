package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.WatchEntry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** The "New episode" notification: each one once, also when it turns up late. */
class EpisodeNewsTest {
    private val addons = FakeAddons()
    private val details = addons.catalogs("Details")
    private val now = System.currentTimeMillis()

    @Before fun setUp() { Core.init(TestPlatform("news")); addons.install() }
    @After fun tearDown() = addons.close()

    /** The show's episodes came out this many hours from now. */
    private fun show(id: String, vararg hours: Int) {
        details.details("series", id, "Show", videos = hours.mapIndexed { i, h -> FakeAddons.episode(id, 1, i + 1, released = Instant.ofEpochMilli(now + h * HOUR).toString()) })
        app.kinostash.android.data.AddonClient.refreshAll()
        runBlocking { Core.upcoming.refresh(force = true) }
    }
    private var told: Set<String>? = null
    private var since = now - 24 * HOUR
    /** What there is to tell about, [hours] from now. */
    private fun news(hours: Int): List<String> {
        val at = now + hours * HOUR
        val (fresh, t) = Core.upcoming.news(told, since, at)
        told = t; since = at
        return fresh.map { it.code }
    }

    @Test fun eachOneOnce() {
        Core.library.add(LibraryItem("tt1", "series", "Show", null, now - 900 * HOUR))
        show("tt1", -60, -30, -5, 20, 21)
        assertEquals("the first time: since the last look", listOf("S1E3"), news(0))
        assertEquals(emptyList<String>(), news(12))
        assertEquals(listOf("S1E4", "S1E5"), news(24))
        assertEquals(emptyList<String>(), news(36)); assertEquals(emptyList<String>(), news(120))
    }

    @Test fun oneListedDaysLateIsStillNews() {
        Core.library.add(LibraryItem("tt2", "series", "Show", null, now - 900 * HOUR))
        show("tt2", -200)
        news(0)
        show("tt2", -200, -40)
        assertEquals(listOf("S1E2"), news(12)); assertEquals(emptyList<String>(), news(24))
    }

    @Test fun notWhatYouveSeenOrWhatWasOutBeforeYouAddedIt() {
        Core.library.add(LibraryItem("tt3", "series", "Show", null, now - 3 * HOUR))
        show("tt3", -5, -2, -1)
        Core.history.setWatched(listOf(WatchEntry("tt3:1:2", "tt3", "series", "Show", null, null, 1, 1, now)), true)
        assertEquals(listOf("S1E3"), news(0))
    }

    private companion object { const val HOUR = 3600_000L }
}

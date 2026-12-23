package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.EpisodeNews
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.Notice
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.SmartDownloads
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

    @Before fun setUp() { Core.init(TestPlatform("news")); OfflineDownloads.init(); addons.install() }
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

    private fun look(hours: Int = 0) = runBlocking { EpisodeNews.look(now + hours * HOUR) }
    private fun watched(id: String, episode: Int) = Core.history.setWatched(listOf(WatchEntry("$id:1:$episode", id, "series", "Show", null, null, 1, 1, now)), true)

    @Test fun whatItSaysAndOffers() {
        Core.library.add(LibraryItem("tt4", "series", "Show", null, now - 900 * HOUR))
        show("tt4", -60, -30, -5, -4, 20, 200)
        val n = look().single()
        assertEquals("2 new episodes: Show", n.title); assertEquals("S1E3 Episode 3, S1E4 Episode 4", n.text)
        assertEquals("you haven't begun: the first of them", Notice.Watch("tt4:1:3", "S1E3"), n.watch)
        assertEquals(listOf("tt4:1:3", "tt4:1:4"), n.download)
        assertEquals(emptyList<Notice>(), look(1))
        // The next one, when you're two behind: it goes on where you are.
        watched("tt4", 1); watched("tt4", 2)
        look(24).single().let {
            assertEquals("New episode: Show", it.title); assertEquals("S1E5 Episode 5", it.text)
            assertEquals(Notice.Watch("tt4:1:3", "S1E3"), it.watch); assertEquals(listOf("tt4:1:5"), it.download)
        }
        // And when you've seen all until then: that one.
        watched("tt4", 3); watched("tt4", 4); watched("tt4", 5)
        assertEquals(Notice.Watch("tt4:1:6", null), look(210).single().watch)
    }

    @Test fun onesThatDownloadThemselves() {
        for (id in listOf("tt5", "tt6")) {
            Core.library.add(LibraryItem(id, "series", "Show $id", null, now - 900 * HOUR))
            show(id, -60, -5)
            SmartDownloads.followed.follow(id, "series", "Show", "$id:1:1", now - 900 * HOUR)
        }
        // This one's here already: that was told when it came.
        val file = java.io.File(Core.platform.downloadsDir, "e2.mkv").apply { writeText("x") }
        OfflineDownloads.store.add(DownloadItem("d", "Show · S1E2", "", null, "series", "tt5", "tt5:1:2", "http://x/2", null, null, null, status = DownloadStatus.COMPLETED, filePath = file.path))
        val n = look().single()
        assertEquals("tt6", n.metaId); assertEquals("(it's coming anyway)", emptyList<String>(), n.download)
    }

    @Test fun turnedOff() {
        Core.library.add(LibraryItem("tt7", "series", "Show", null, now - 900 * HOUR))
        show("tt7", -5, 20)
        Core.settings.episodeNotifications = false
        assertEquals(emptyList<Notice>(), look())
        Core.settings.episodeNotifications = true
        assertEquals("no pile of old ones", emptyList<Notice>(), look(1))
        assertEquals(1, look(24).size)
    }

    private companion object { const val HOUR = 3600_000L }
}

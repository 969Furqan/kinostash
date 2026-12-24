package app.kinostash.desktop

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.downloads.DownloadEngine
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.DownloadNow
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.TitleActions
import app.kinostash.desktop.ui.DesktopNav
import app.kinostash.desktop.ui.DetailPage
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A download that's paused, has failed, waits or is gone: what its title says, and what asking for it again does. */
class DownloadAgainTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private val mb = 1024L * 1024

    @Before fun setUp() {
        Core.init(TestPlatform("again")); OfflineDownloads.init()
        Core.settings.quality = QualityPref.of(VideoQuality.P1080)
        all().forEach { OfflineDownloads.store.remove(it.id) }
    }
    @After fun tearDown() { all().forEach { OfflineDownloads.store.remove(it.id) }; addons.close() }

    private fun all() = OfflineDownloads.store.items.value
    private fun film(id: String) = MetaDetail(id, "movie", "Film", null, null, null, null, null, null, emptyList(), null, emptyList())
    private fun stream(name: String, hash: String, idx: Int?, seeds: Int = 50) =
        JSONObject().put("name", "A").put("title", "$name\n👤 $seeds").put("infoHash", hash.repeat(20)).apply { if (idx != null) put("fileIdx", idx) }
    private fun FakeAddons.FakeAddon.has(id: String, vararg copies: JSONObject, type: String = "movie") =
        answer("/stream/$type/$id.json", JSONObject().put("streams", JSONArray(copies.toList())).toString())
    private fun ask(m: MetaDetail) = runBlocking { TitleActions.autoDownload(m, null) }
    private fun be(id: String, status: DownloadStatus, done: Long = 0, total: Long = 1000 * mb, error: String? = null, file: File? = null) =
        OfflineDownloads.store.update(id) { it.copy(status = status, bytesDone = done, bytesTotal = total, error = error, filePath = file?.path) }

    @Test fun aPausedOneCarriesOn() {
        addons.streams("A").has("tt8601", stream("Film 1080p", "a1", 0)); addons.install()
        val m = film("tt8601")
        assertEquals("Downloading 1080p", ask(m))
        val id = all().single().id
        assertEquals("Already in Downloads: queued", ask(m))
        be(id, DownloadStatus.WAITING_FOR_WIFI, 120 * mb)
        assertEquals("Already in Downloads: waiting for Wi‑Fi at 12%", ask(m))
        be(id, DownloadStatus.PAUSED, 340 * mb)
        assertEquals("Downloading again, from 34%", ask(m))
        assertEquals("the same one, not a second", listOf(id to DownloadStatus.QUEUED), all().map { it.id to it.status })
        // From the list of copies as well.
        be(id, DownloadStatus.PAUSED, 340 * mb)
        val copy = runBlocking { Core.addons.streams("movie", "tt8601") }.single()
        val about = DownloadMeta("Film", null, "movie", "tt8601", "tt8601", "Film")
        assertEquals("Downloading again, from 34%", TitleActions.download(copy, about))
        assertEquals("Already in Downloads: queued at 34%", TitleActions.download(copy, about))
        assertEquals(listOf(id to DownloadStatus.QUEUED), all().map { it.id to it.status })
    }

    @Test fun aFailedOneTriesAnotherCopy() {
        val a = addons.streams("A"); addons.install()
        a.has("tt8602", stream("First 1080p", "b1", 0, 90), stream("Second 1080p", "b2", 0, 40))
        val m = film("tt8602")
        assertEquals("Downloading 1080p", ask(m))
        val first = all().single()
        assertEquals("b1".repeat(20), first.infoHash)
        be(first.id, DownloadStatus.FAILED, error = "HTTP 404")
        assertEquals("Downloading another copy: 1080p", ask(m))
        assertEquals("in place of the first", listOf("b2".repeat(20)), all().map { it.infoHash })
        // With no other, it's that one again: in its place, not next to it.
        a.has("tt8603", stream("Only 1080p", "b3", 0))
        val only = film("tt8603")
        ask(only); val id = all().single { it.videoId == "tt8603" }.id
        be(id, DownloadStatus.FAILED, 10 * mb, error = "HTTP 503")
        assertEquals("Trying the download again", ask(only))
        assertEquals(listOf(Triple(id, DownloadStatus.QUEUED, null)), all().filter { it.videoId == "tt8603" }.map { Triple(it.id, it.status, it.error) })
        // Nor when no addon has anything any more.
        be(id, DownloadStatus.FAILED, 10 * mb, error = "HTTP 503")
        a.has("tt8603"); app.kinostash.android.data.AddonClient.refreshAll()
        assertEquals("Trying the download again", ask(only))
        assertEquals(DownloadStatus.QUEUED, OfflineDownloads.store.get(id)!!.status)
        assertTrue(listOf("Downloading 1080p", "Trying the download again", "Already downloaded", "Downloading again, from 3%").all(TitleActions::isComing))
    }

    @Test fun oneWhoseFileIsGoneComesBack() {
        addons.streams("A").has("tt8604", stream("Film 1080p", "c1", 0)); addons.install()
        val m = film("tt8604"); ask(m)
        val id = all().single().id
        val file = File.createTempFile("film", ".mkv").apply { writeText("x") }
        be(id, DownloadStatus.COMPLETED, 1000 * mb, file = file)
        assertEquals("Already downloaded", ask(m))
        assertEquals("Downloaded", DownloadNow.of(OfflineDownloads.of("tt8604"))!!.words)
        file.delete()
        assertNull("nothing to say about it", DownloadNow.of(OfflineDownloads.of("tt8604")))
        assertEquals("Downloading 1080p", ask(m))
        assertEquals(listOf(listOf(id, DownloadStatus.QUEUED, 0L, null)), all().map { listOf(it.id, it.status, it.bytesDone, it.filePath) })
    }

    /** Another episode of the same pack isn't here because one is; also when its addon doesn't say which file it is. */
    @Test fun oneEpisodeOfAPackIsNotTheOthers() {
        fun copy(idx: Int?) = StreamItem("A", "Pack", "", "d1".repeat(20), idx, null, emptyList(), null)
        fun about(n: Int) = DownloadMeta("Show · S1E$n", null, "series", "tt8605", "tt8605:1:$n", "Show", 1, n)
        val one = OfflineDownloads.enqueue(copy(0), about(1))!!
        assertEquals(one.id, OfflineDownloads.of(copy(0), "tt8605:1:1")!!.id)
        assertNull(OfflineDownloads.of(copy(1), "tt8605:1:2"))
        val open = OfflineDownloads.enqueue(copy(null), about(3))!!
        assertNull(OfflineDownloads.of(copy(null), "tt8605:1:4"))
        assertEquals("Added to Downloads", TitleActions.download(copy(null), about(4)))
        assertEquals(3, all().size); assertNotNull(OfflineDownloads.store.get(open.id))
    }

    @Test fun words() {
        val d = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null)
        fun says(s: DownloadStatus, done: Long = 0, total: Long = 1000, error: String? = null) = d.copy(status = s, bytesDone = done, bytesTotal = total, error = error).let { listOf(DownloadStatusText.brief(it), DownloadStatusText.here(it), DownloadStatusText.together(listOf(it))) }
        val q = DownloadStatus.QUEUED
        assertEquals(listOf("Download starting", "Starting here", "downloading 0%"), says(DownloadStatus.DOWNLOADING))
        assertEquals(listOf("Downloading 34%", "Downloading here · 34%", "downloading 34%"), says(DownloadStatus.DOWNLOADING, 340))
        assertEquals(listOf("Downloading 34 B", "Downloading here · 34 B", "downloading"), says(DownloadStatus.DOWNLOADING, 34, 0))
        assertEquals(listOf("Download waiting for Wi‑Fi", "Waiting for Wi‑Fi here", "waiting for Wi‑Fi"), says(DownloadStatus.WAITING_FOR_WIFI))
        assertEquals(listOf("Download queued · 34%", "Queued here · 34%", "queued at 34%"), says(q, 340))
        assertEquals(listOf("Download waits for charging", "Plug in here", "plug in"), says(q, error = DownloadEngine.CHARGING_NOTE))
        assertEquals(listOf("Download on hold · 34%", "On hold here · 34%", "on hold at 34%"), says(q, 340, error = DownloadEngine.STREAMING_NOTE))
        assertEquals(listOf("Download paused · 34%", "Paused here · 34%", "paused at 34%"), says(DownloadStatus.PAUSED, 340))
        assertEquals(listOf("Download failed", "Download failed here", null), says(DownloadStatus.FAILED, 340))
        assertEquals(listOf("Downloaded", "Downloaded here", null), says(DownloadStatus.COMPLETED, 1000))
        val waits = d.copy(status = DownloadStatus.WAITING_FOR_WIFI); val queued = d.copy(status = q)
        assertEquals("waiting", DownloadStatusText.together(listOf(waits, queued)))
        assertEquals("downloading 25%", DownloadStatusText.together(listOf(waits.copy(bytesTotal = 100), d.copy(status = DownloadStatus.DOWNLOADING, bytesDone = 50, bytesTotal = 100))))
        assertNull(DownloadStatusText.together(emptyList()))
    }

    // --- On a title's page ------------------------------------------------------------------------

    private fun there(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun button(what: String) = rule.onAllNodesWithContentDescription(what).fetchSemanticsNodes().size

    @Test fun aFilmsPage() {
        addons.catalogs("Cine").answer("/meta/movie/tt8606.json", JSONObject().put("meta", JSONObject().put("id", "tt8606").put("type", "movie").put("name", "Film")).toString())
        addons.streams("A").has("tt8606", stream("First 1080p", "e1", 0, 90), stream("Second 1080p", "e2", 0, 40)); addons.install()
        rule.setContent { KinostashTheme { DetailPage(DesktopNav(), "movie", "tt8606") } }
        rule.until("the button, and one for each copy") { there("Download best") && button("Download") == 3 }
        rule.onNodeWithText("Download best").performClick()
        rule.until("that it's queued, on the button and on the copy") { rule.onAllNodesWithText("Download queued").fetchSemanticsNodes().size == 2 }
        assertEquals("the other copy can be downloaded, too", 1, button("Download"))
        val id = all().single().id
        be(id, DownloadStatus.DOWNLOADING, 340 * mb)
        rule.until("how far it is") { rule.onAllNodesWithText("Downloading 34%").fetchSemanticsNodes().size == 2 }
        rule.onAllNodesWithText("Downloading 34%")[0].performClick()
        rule.until("paused") { there("Download paused · 34%") && all().single().status == DownloadStatus.PAUSED }
        rule.onAllNodesWithText("Download paused · 34%")[0].performClick()
        rule.until("on again") { there("Download queued · 34%") && all().single().status == DownloadStatus.QUEUED }
        be(id, DownloadStatus.FAILED, error = "HTTP 503")
        rule.until("failed") { there("Download failed") && button("Retry download") == 2 }
        be(id, DownloadStatus.COMPLETED, 1000 * mb, file = File.createTempFile("film", ".mkv").apply { deleteOnExit() })
        rule.until("here") { there("Downloaded") }
        rule.onAllNodesWithText("Downloaded")[0].assertIsNotEnabled()
    }

    @Test fun anEpisodesRow() {
        val id = "tt8607"
        addons.catalogs("Cine").answer("/meta/series/$id.json", JSONObject().put("meta", JSONObject().put("id", id).put("type", "series").put("name", "Show")
            .put("videos", JSONArray((1..3).map { FakeAddons.episode(id, 1, it) }))).toString())
        addons.install()
        val copy = StreamItem("A", "Pack 1080p", "", "f1".repeat(20), 0, null, emptyList(), null)
        val d = OfflineDownloads.enqueue(copy, DownloadMeta("Show · S1E2", null, "series", id, "$id:1:2", "Show", 1, 2))!!
        be(d.id, DownloadStatus.WAITING_FOR_WIFI, 120 * mb)
        rule.setContent { KinostashTheme { DetailPage(DesktopNav(), "series", id) } }
        rule.until("why it isn't getting anywhere") { there("Download waiting for Wi‑Fi · 12% · click to watch now") }
        be(d.id, DownloadStatus.PAUSED, 120 * mb)
        rule.until("that you paused it") { there("Download paused · 12% · click to watch now") }
        TitleActions.preparing.value = setOf("$id:1:3")
        rule.until("that a copy is looked for") { there("Finding a stream…") }
        TitleActions.preparing.value = emptySet()
    }
}

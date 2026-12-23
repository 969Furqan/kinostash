package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.Release
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.Video
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.groups.streamFrom
import app.kinostash.android.groups.streamJson
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.player.notePlayed
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The next episode comes from the release the show is watched in: the same season pack, or the same group's. */
class ReleaseTest {
    private val addons = FakeAddons()
    private var played: PlayRequest? = null
    private val p1080 = QualityPref.of(VideoQuality.P1080)

    @Before fun setUp() {
        Core.init(TestPlatform("release")); OfflineDownloads.init()
        Core.settings.quality = p1080
        Core.player = object : PlayerLauncher {
            override fun play(req: PlayRequest) { played = req; notePlayed(req, req.stream) }
            override fun playDownload(d: DownloadItem) {}
        }
    }
    @After fun tearDown() = addons.close()

    private fun s(name: String, seeds: Int?, torrent: String = "t-$name", group: String? = null, idx: Int = 0) =
        StreamItem("A", name, seeds?.let { "👤 $it" }.orEmpty(), torrent, idx, null, emptyList(), null, listOfNotNull(group))
    private fun pick(release: Release, vararg copies: StreamItem, pref: QualityPref = p1080) = StreamPicker.pick(copies.toList(), pref, release = release)!!.name

    @Test fun theSamePackOrGroupWhenItsAsGood() {
        val pack = Release("pack")
        assertEquals("the same torrent, however few share it", "mine 1080p", pick(pack, s("best 1080p", 900), s("mine 1080p", 3, "pack", idx = 4)))
        assertEquals("not in another quality than you want", "best 1080p", pick(pack, s("best 1080p", 900), s("mine 720p", 300, "pack")))
        assertEquals("unless you picked it yourself", "mine 720p", pick(pack.copy(byHand = true), s("best 1080p", 900), s("mine 720p", 300, "pack")))
        assertEquals("or any quality will do", "mine 720p", pick(pack, s("best 1080p", 900), s("mine 720p", 300, "pack"), pref = QualityPref.BEST))
        val group = Release("gone", listOf("nyaa-1080P-ember"))
        assertEquals("the same group's", "ember 1080p", pick(group, s("best 1080p", 900), s("ember 1080p", 25, group = "nyaa-1080P-ember"), s("ember 1080p too", 5, group = "nyaa-1080P-ember")))
        assertEquals("nobody says how well it's shared", "ember 1080p", pick(group, s("best 1080p", 900), s("ember 1080p", null, group = "nyaa-1080P-ember")))
        assertEquals("not one hardly anybody has", "best 1080p", pick(group, s("best 1080p", 900), s("ember 1080p", 8, group = "nyaa-1080P-ember")))
        assertEquals("when the others aren't shared much better", "ember 1080p", pick(group, s("best 1080p", 30), s("ember 1080p", 8, group = "nyaa-1080P-ember")))
        assertEquals("another show's release changes nothing", "best 1080p", pick(Release("x", listOf("y")), s("best 1080p", 900), s("other 1080p", 20)))
        assertEquals(0L, StreamPicker.patienceMs(s("mine 1080p", 3, "pack"), p1080, pack))
    }

    /** Streams of an episode, with their groups, as an addon sends them. */
    private fun FakeAddons.FakeAddon.episode(id: String, vararg streams: Triple<String, Int, String>) = answer("/stream/series/$id.json", JSONObject().put("streams", JSONArray(streams.map { (name, seeds, group) ->
        val torrent = if (group.startsWith("pack")) group else name + id
        JSONObject().put("name", name).put("title", "$name\n👤 $seeds").put("fileIdx", id.substringAfterLast(':').toInt()).put("infoHash", java.security.MessageDigest.getInstance("SHA-1").digest(torrent.toByteArray()).joinToString("") { "%02x".format(it) })
            .put("behaviorHints", JSONObject().put("bingeGroup", group).put("videoSize", 420_269_260))
    })).toString())

    private fun show(id: String) = (1..4).map { Video("$id:1:$it", "Episode $it", 1, it, "2020-01-0$it", null) }.let { MetaDetail(id, "series", "Show", null, null, null, null, null, null, emptyList(), null, it) }

    @Test fun episodeAfterEpisode() {
        val m = show("tt8101"); val a = addons.streams("A")
        a.episode("tt8101:1:1", Triple("One 1080p", 300, "g1"), Triple("Two 1080p", 200, "g2"))
        a.episode("tt8101:1:2", Triple("One 1080p", 300, "g1"), Triple("Two 1080p", 100, "g2"))
        a.episode("tt8101:1:3", Triple("One 1080p", 300, "g1"), Triple("Small 720p", 100, "g3"))
        a.episode("tt8101:1:4", Triple("One 1080p", 300, "g1"), Triple("Small 720p", 90, "g3"))
        addons.install()
        fun next(n: Int): String { runBlocking { assertNull(TitleActions.playBest(m, m.videos[n - 1])) }; return played!!.stream!!.name }
        fun list(n: Int) = runBlocking { Core.addons.streams("series", "tt8101:1:$n") }
        assertEquals("One 1080p", next(1))
        // You picked the other one from the list: the show goes on in it.
        Core.player.play(played!!.copy(stream = list(1).first { it.name == "Two 1080p" }, byHand = true))
        assertEquals("Two 1080p", next(2))
        assertEquals("401 MB", list(2).first().sizeLabel)
        assertEquals("its release doesn't have this one", "One 1080p", next(3))
        Core.player.play(played!!.copy(stream = list(3).first { it.name == "Small 720p" }, byHand = true))
        assertEquals("yours, though it's not the quality in Settings", "Small 720p", next(4))
        // Carried on with later, it's still your choice, until you say something else in Settings.
        assertTrue(TrackMemory.release("tt8101")!!.byHand)
        Core.settings.quality = p1080
        assertEquals("One 1080p", next(4))
    }

    @Test fun aSeasonIsDownloadedFromOneRelease() {
        val m = show("tt8102"); val a = addons.streams("A")
        a.episode("tt8102:1:1", Triple("Pack 1080p", 90, "pack-a"), Triple("One 1080p", 80, "g1"))
        a.episode("tt8102:1:2", Triple("Pack 1080p", 90, "pack-a"), Triple("One 1080p", 800, "g1"))
        a.episode("tt8102:1:3", Triple("One 1080p", 800, "g1"), Triple("Other 1080p", 900, "g4"))
        a.episode("tt8102:1:4", Triple("One 1080p", 400, "g1"), Triple("Other 1080p", 900, "g4"))
        addons.install()
        for (v in m.videos) runBlocking { assertTrue(TitleActions.autoDownload(m, v).startsWith("Downloading")) }
        val got = OfflineDownloads.store.items.value.filter { it.metaId == "tt8102" }.sortedBy { it.episode }
        assertEquals(listOf(listOf("pack-a"), listOf("pack-a"), listOf("g4"), listOf("g4")), got.map { it.groups })
        assertEquals(got[1], DownloadItem.fromJson(got[1].toJson()).copy(status = got[1].status))
        got.forEach { OfflineDownloads.store.remove(it.id) }
    }

    @Test fun whatAnAddonSaysIsKept() {
        val a = s("One 1080p", 10, "same", "g1"); val b = a.copy(addonName = "B", groups = listOf("b|1"), videoSize = 1_500_000_000)
        val both = StreamAggregator.aggregate(listOf(a, b)).single()
        assertEquals(listOf("g1", "b|1"), both.groups)
        assertEquals("1.4 GB", both.sizeLabel)
        assertEquals(both, streamFrom(JSONObject(streamJson(both).toString())))
        assertEquals("what the description says goes first", "2 GB", b.copy(description = "👤 3 💾 2 GB").sizeLabel)
        assertEquals("400.8 MiB", StreamItem("A", "x", "📏 400.8 MiB", "h", 0, null, emptyList(), null).sizeLabel)
        assertEquals(Release("same", listOf("g1"), true), Release.fromJson(Release.of(a, byHand = true)!!.toJson()))
        assertNull(Release.fromJson("nonsense"))
    }
}

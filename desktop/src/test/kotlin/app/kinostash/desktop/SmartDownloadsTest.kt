package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.FollowedShows
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.SmartDownloads
import app.kinostash.android.ui.MetaCache
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.Collections

/** Episodes that download by themselves: which ones, and when. */
class SmartDownloadsTest {
    private val addons = FakeAddons()
    private val details = addons.catalogs("Details")
    private val copies = addons.streams("Copies")
    private val said = Collections.synchronizedList(ArrayList<String>())
    @Volatile private var lookAt: Long? = null
    /** The time in the test: set by [at]. */
    private val start = System.currentTimeMillis()
    private var now = start

    @Before fun setUp() {
        Core.init(object : TestPlatform("smart") {
            override fun toast(message: String, long: Boolean) { said += message }
            override fun lookForEpisodesAt(at: Long?) { lookAt = at }
        })
        OfflineDownloads.init()
        Core.settings.quality = QualityPref.of(VideoQuality.P1080)
        addons.install()
        MetaCache.now = { now }
    }
    @After fun tearDown() { addons.close(); MetaCache.now = System::currentTimeMillis }

    /** A show whose episodes come out at these times (hours from the start of the test; null: not known yet). */
    private fun show(id: String, vararg hours: Int?, status: String = "Continuing") = details.answer("/meta/series/$id.json", JSONObject().put("meta",
        JSONObject().put("id", id).put("type", "series").put("name", "Show $id").put("status", status).put("videos", JSONArray(hours.mapIndexed { i, h ->
            JSONObject().put("id", "$id:1:${i + 1}").put("season", 1).put("episode", i + 1).put("name", "Part ${i + 1}")
                .apply { if (h != null) put("released", Instant.ofEpochMilli(start + h * HOUR).toString()) }
        }))).toString())

    private fun copy(id: String, episode: Int, quality: String = "1080p", seeders: Int = 90) = copies.has("series", "$id:1:$episode", "$id E$episode $quality" to seeders)
    private fun meta(id: String): MetaDetail = runBlocking { Core.addons.meta("series", id)!! }

    /** What Smart downloads starts when it looks [hours] into the test (and a little, as it may have looked by itself a moment after the start): "tt1:1:3"… */
    private fun at(hours: Double): List<String> {
        val before = queued()
        now = start + (hours * HOUR).toLong() + 60_000
        app.kinostash.android.data.AddonClient.refreshAll()
        runBlocking { SmartDownloads.check(now) }
        return queued() - before.toSet()
    }
    private fun at(hours: Int) = at(hours.toDouble())
    private fun queued() = OfflineDownloads.store.items.value.mapNotNull { it.videoId }

    private fun downloaded(id: String, episode: Int) = OfflineDownloads.store.add(
        DownloadItem("d$id$episode", "Show", "", null, "series", id, "$id:1:$episode", "http://x/$id/$episode", null, null, null, status = DownloadStatus.COMPLETED),
    )
    private fun entry(id: String, episode: Int, at: Long = start) = WatchEntry("$id:1:$episode", id, "series", "Show $id", null, "S1E$episode", 1_000, 1_000, at)
    /** You watch an episode to the end. */
    private fun watch(id: String, episode: Int) {
        Core.history.update(entry(id, episode))
        runBlocking { SmartDownloads.check(now) } // (after the look it started itself)
    }
    private fun followed(id: String) = SmartDownloads.followed[id]!!
    private fun hoursTo(at: Long?) = (at!! - start).toDouble() / HOUR

    @Test fun theNextEpisodeDownloadsOnceItsOut() {
        SmartDownloads.ahead = 1
        show("tt101", -400, -200, 50, 218)
        downloaded("tt101", 2)
        watch("tt101", 2)
        assertEquals("S1E3", followed("tt101").next)
        assertTrue(SmartDownloads.status(followed("tt101"), now).startsWith("S1E3 downloads once it's out · "))
        assertEquals("a look a day until then: dates move", 24.0, hoursTo(lookAt), 0.1)
        assertEquals(emptyList<String>(), at(24)); assertEquals(48.0, hoursTo(lookAt), 0.1)
        assertEquals(emptyList<String>(), at(48)); assertEquals("half an hour after it's out", 50.5, hoursTo(lookAt), 0.1)
        // Out, but nobody has it yet: an hour later again, then longer and longer.
        assertEquals(emptyList<String>(), at(50.5)); assertEquals(51.5, hoursTo(lookAt), 0.1)
        assertEquals("S1E3 is out; downloads once there's a good copy", SmartDownloads.status(followed("tt101"), now))
        assertEquals(emptyList<String>(), at(51.5)); assertEquals(52.5, hoursTo(lookAt), 0.1)
        assertEquals(emptyList<String>(), at(52.5)); assertEquals(54.5, hoursTo(lookAt), 0.1)
        said.clear()
        copy("tt101", 3)
        assertEquals("not before it's time", emptyList<String>(), at(54))
        assertEquals(listOf("tt101:1:3"), at(54.5))
        assertEquals(listOf("Smart downloads: downloading Show tt101 S1E3 · Part 3"), said)
        assertEquals("one ahead is enough until you've watched it", emptyList<String>(), at(230))
    }

    @Test fun oneYouDeletedStaysDeleted() {
        SmartDownloads.ahead = 1
        show("tt102", -400, -200, -100); copy("tt102", 2); copy("tt102", 3)
        downloaded("tt102", 1)
        watch("tt102", 1)
        assertEquals(listOf("tt102:1:1", "tt102:1:2"), queued())
        OfflineDownloads.delete(OfflineDownloads.store.items.value.first { it.videoId == "tt102:1:2" }.id)
        assertEquals(emptyList<String>(), at(24)); assertEquals(emptyList<String>(), at(48))
        // Watched after all (streamed): on with the next.
        watch("tt102", 2)
        assertTrue("tt102:1:3" in queued())
    }

    @Test fun aPoorCopySoonAfterItsOutIsLeftForABetterOne() {
        SmartDownloads.ahead = 1
        show("tt103", -400, 1); copy("tt103", 2, "720p", 300)
        downloaded("tt103", 1); watch("tt103", 1)
        assertEquals(emptyList<String>(), at(1.5)); assertEquals(emptyList<String>(), at(6))
        copy("tt103", 2, "1080p", 3)
        assertEquals("hardly shared yet", emptyList<String>(), at(10))
        assertEquals("half a day on, it's the best there is", listOf("tt103:1:2"), at(19))
    }

    @Test fun watchingItElsewhereMovesOn() {
        SmartDownloads.ahead = 1
        show("tt104", -400, -200, -100); copy("tt104", 2); copy("tt104", 3)
        downloaded("tt104", 1); watch("tt104", 1)
        assertEquals(emptyList<String>(), at(24))
        Core.history.setWatched(listOf(entry("tt104", 2)), true, notify = false) // from the account: seen on the TV
        assertEquals(listOf("tt104:1:3"), at(48))
    }

    @Test fun onlyShowsYouWatchFromDownloads() {
        SmartDownloads.ahead = 2
        show("tt105", -400, -300, -200, -100); (2..4).forEach { copy("tt105", it) }
        watch("tt105", 1)
        assertNull("streamed: not a show to download", SmartDownloads.followed["tt105"])
        downloaded("tt105", 1)
        Core.history.setWatched(listOf(entry("tt105", 1)), false)
        watch("tt105", 1)
        assertEquals(listOf("tt105:1:2", "tt105:1:3"), queued().drop(1))
        watch("tt105", 2) // streamed or not: it's looked after now
        assertEquals("tt105:1:4", queued().last())
        // Off: nothing more, and nothing to wake up for.
        SmartDownloads.ahead = 0
        watch("tt105", 3)
        assertNull(lookAt); assertFalse(SmartDownloads.looksAfter(followed("tt105")))
    }

    @Test fun askedForOnItsPageEveryNewOneDownloads() {
        show("tt106", -400, -300, -200, 10, 178, 346); (1..6).forEach { copy("tt106", it) }
        Core.history.setWatched(listOf(entry("tt106", 1)), true, notify = false)
        SmartDownloads.follow(meta("tt106"), on = true, now = now)
        assertEquals("New episodes of Show tt106 download by themselves now, while Kinostash is open", said.last())
        at(0)
        assertEquals("the one you're at", listOf("tt106:1:2"), queued())
        assertEquals("and new ones, watched the others or not", listOf("tt106:1:4"), at(10.5))
        assertEquals(listOf("tt106:1:5"), at(179))
        SmartDownloads.follow(meta("tt106"), on = false, now = now)
        assertEquals(emptyList<String>(), at(400)); assertNull(lookAt)
    }

    @Test fun askedForWithoutHavingSeenAnyOnlyWhatComesOutFromNowOn() {
        show("tt107", -400, -300, 10); (1..3).forEach { copy("tt107", it) }
        SmartDownloads.follow(meta("tt107"), on = true, now = now)
        assertEquals(emptyList<String>(), at(1))
        assertEquals(listOf("tt107:1:3"), at(11))
        // Nothing out yet at all: from the first one on.
        show("tt108", 5, 6, null); (1..3).forEach { copy("tt108", it) }
        SmartDownloads.follow(meta("tt108"), on = true, now = start)
        assertEquals(listOf("tt108:1:1", "tt108:1:2"), at(12))
    }

    @Test fun aWholeSeasonAtOnceDoesntFillTheStorage() {
        show("tt109", -400, *Array(8) { 10 }); (1..9).forEach { copy("tt109", it) }
        SmartDownloads.follow(meta("tt109"), on = true, now = now)
        assertEquals((2..6).map { "tt109:1:$it" }, at(11))
        watch("tt109", 2)
        assertEquals("tt109:1:7", queued().last())
    }

    @Test fun aShowThatsOverOrLeftIsLetGo() {
        SmartDownloads.ahead = 1
        show("tt110", -400, -300, status = "Ended"); copy("tt110", 2)
        downloaded("tt110", 1); watch("tt110", 1)
        assertEquals("tt110:1:2", queued().last())
        watch("tt110", 2)
        assertNull(SmartDownloads.followed["tt110"])
        show("tt111", -400, -300); copy("tt111", 2)
        downloaded("tt111", 1); watch("tt111", 1)
        at(50 * 24); assertEquals("left for weeks: now and then", 57.0 * 24, hoursTo(lookAt), 0.1)
        at(181 * 24); assertNull(SmartDownloads.followed["tt111"])
    }

    @Test fun noDetailsRightNowIsNoReasonToGiveUp() {
        SmartDownloads.ahead = 1
        details.down = true
        downloaded("tt112", 1); watch("tt112", 1)
        assertEquals(0.5, hoursTo(lookAt), 0.1)
        details.down = false
        show("tt112", -400, -300); copy("tt112", 2)
        app.kinostash.android.data.AddonClient.health.reset(details.url.removeSuffix("/manifest.json"))
        assertEquals(listOf("tt112:1:2"), at(0.5))
    }

    @Test fun carriesOnWithShowsFromBefore() {
        // Smart downloads was on in an earlier version, which only knew about episodes already out.
        Core.platform.prefs("downloads").edit().putInt("smart_ahead", 1).apply()
        show("tt113", -400, -10, 170); show("tt114", -400, -10); copy("tt113", 2); copy("tt114", 2)
        downloaded("tt113", 1); downloaded("tt114", 1)
        Core.history.update(entry("tt113", 1, start - 9 * 24 * HOUR), notify = false)
        Core.history.update(entry("tt114", 1, start - 90L * 24 * HOUR), notify = false)
        assertEquals("the one watched lately", listOf("tt113:1:2"), at(1))
        assertEquals(listOf("tt113"), SmartDownloads.followed.shows.value.map { it.metaId })
    }

    @Test fun turnedOnItPicksUpTheShowsYoureWatching() {
        show("tt115", -400, -10); copy("tt115", 2); show("tt116", -400, -10); copy("tt116", 2)
        SmartDownloads.follow(meta("tt116"), on = true, now = now); at(0) // (one show asked for by itself, before)
        downloaded("tt115", 1); Core.history.update(entry("tt115", 1, start - 9 * 24 * HOUR), notify = false)
        assertEquals(emptyList<String>(), at(1))
        SmartDownloads.ahead = 1
        at(2); assertTrue("tt115:1:2" in queued())
    }

    @Test fun whatsFollowedSurvivesARestart() {
        val dir = File(Core.platform.cacheDir, "shows").apply { mkdirs() }
        val a = FollowedShows(dir)
        assertTrue(a.isNew)
        a.finished("tt1", "series", "One", "tt1:1:1", 5); a.follow("tt2", "anime", "Two", "", 9)
        a.update("tt1") { it.copy(got = listOf("tt1:1:2"), checkAt = 77, misses = 2, next = "S1E3", nextAt = 88, off = true) }
        val b = FollowedShows(dir)
        assertFalse(b.isNew); assertEquals(a.shows.value, b.shows.value)
        // One damaged entry costs only that one.
        val file = File(dir, "followed_shows.json")
        file.writeText(JSONArray(file.readText()).apply { getJSONObject(0).remove("last") }.toString())
        assertEquals(listOf("tt2"), FollowedShows(dir).shows.value.map { it.metaId })
    }

    private companion object { const val HOUR = 3600_000L }
}

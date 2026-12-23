package app.kinostash.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.DataUse
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.Release
import app.kinostash.android.data.Room
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.AheadOnly
import app.kinostash.android.player.MobileData
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.ui.GeneralSettings
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.MobileDataQuestion
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** On a connection that's paid for by the gigabyte: copies that fit, and only as much of them as is watched. */
class MobileDataTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private val said = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile private var played: PlayRequest? = null
    @Volatile private var metered = true
    @Volatile private var network = true

    @Before fun setUp() {
        Core.init(object : TestPlatform("mobile") {
            override fun toast(message: String, long: Boolean) { said += message }
            override fun hasNetwork() = network
            override fun isUnmetered() = network && !metered
            override fun isMetered() = network && metered
            override val meteredName get() = "mobile data"
        })
        OfflineDownloads.init()
        Core.player = object : PlayerLauncher {
            override fun play(req: PlayRequest) { played = req }
            override fun playDownload(d: DownloadItem) {}
        }
    }
    @After fun tearDown() { MobileData.answer(null); addons.close() }

    private fun copy(name: String, size: String?, seeds: Int?, hash: String? = name) =
        StreamItem("Torrentio", name, "$name\n" + (seeds?.let { "👤 $it " } ?: "") + (size?.let { "💾 $it" } ?: ""), hash?.hashCode()?.toString(16)?.padStart(40, '0'), 0, if (hash == null) "https://x/$name" else null, emptyList(), null)
    private fun film(id: String, runtime: String? = "120 min", type: String = "movie") =
        MetaDetail(id, type, "Film", null, null, null, null, null, runtime, emptyList(), null, emptyList()).also(MetaCache::put)

    // --- What fits -------------------------------------------------------------------------------

    @Test fun howLongItIs() {
        for ((text, minutes) in listOf("148 min" to 148, "2h 28min" to 148, "2h28" to 148, "1 h" to 60, "24m" to 24, "45" to 45, "45-60 min" to 45, "" to null, "n/a" to null, null to null))
            assertEquals("$text", minutes, Room.minutes(text))
        film("tt7101", "90 min"); film("tt7102", null); film("tt7103", null, "series")
        assertEquals(1.5, MobileData.hours("movie", "tt7101"), 0.01)
        assertEquals(110 / 60.0, MobileData.hours("movie", "tt7102"), 0.01); assertEquals(0.75, MobileData.hours("series", "tt7103"), 0.01)
    }

    @Test fun theBestThatFits() {
        val best = QualityPref.BEST; val high = QualityPref.HIGHEST
        val all = listOf(
            copy("Film 2160p", "40 GB", 900), copy("Film 1080p BluRay", "9 GB", 700), copy("Film 1080p x265", "1.9 GB", 300), copy("Film 720p", "950 MB", 120), copy("Film 480p", "500 MB", 30),
            copy("Some cartoon 1080p", "10 MB", 400), // (the lists have such in them)
        )
        fun take(use: DataUse, pref: QualityPref = best, of: List<StreamItem> = all) = StreamPicker.pick(of, pref, room = use.room(2.0))!!.name
        assertEquals("Film 2160p", take(DataUse.AS_ON_WIFI))
        assertEquals("Film 1080p x265", take(DataUse.GB_1)); assertEquals("Film 1080p x265", take(DataUse.GB_1, high))
        assertEquals("Film 720p", take(DataUse.MB_500)); assertEquals("Film 480p", take(DataUse.LEAST))
        assertEquals("Film 480p", take(DataUse.MB_500, QualityPref.of(VideoQuality.P480)))
        // Nothing fits: the smallest that people share, not one that nobody does.
        val big = listOf(copy("Film 1080p BluRay", "9 GB", 700), copy("Film 1080p WEB", "3.5 GB", 200), copy("Film 720p", "2.4 GB", 80), copy("Film 480p", "700 MB", 1))
        assertEquals("Film 720p", take(DataUse.LEAST, of = big))
        // It doesn't say how big it is: as big as they usually are.
        val links = listOf(copy("Film 2160p", null, null, null), copy("Film 1080p", null, null, null), copy("Film 720p", null, null, null))
        assertEquals("Film 720p", take(DataUse.GB_1, high, links)); assertEquals("Film 2160p", take(DataUse.AS_ON_WIFI, high, links))
        // The release you picked by hand on Wi-Fi is too big here; one that fits stays.
        val mine = copy("Film 1080p x265", "1.9 GB", 300).let { Release.of(it, byHand = true)!! }
        assertEquals("Film 1080p x265", StreamPicker.pick(all, high, release = mine, room = DataUse.GB_1.room(2.0))!!.name)
        assertEquals("Film 720p", StreamPicker.pick(all, high, release = mine, room = DataUse.MB_500.room(2.0))!!.name)
    }

    /** A download with a size limit must not end up with somebody else's cartoon, just because that fits. */
    @Test fun aDownloadIsTheFilm() {
        val all = listOf(copy("Some cartoon 1080p", "10 MB", 400), copy("Film 1080p", "9 GB", 700), copy("Film 720p", "4 GB", 100))
        assertEquals("Film 720p", StreamPicker.pick(all, QualityPref.BEST, forDownload = true, maxBytes = 2L shl 30, hours = 2.0)!!.name)
        assertEquals("(not known how long it is)", "Some cartoon 1080p", StreamPicker.pick(all, QualityPref.BEST, forDownload = true, maxBytes = 2L shl 30)!!.name)
    }

    // --- Play ------------------------------------------------------------------------------------

    private fun play(meta: MetaDetail): String? { played = null; said.clear(); assertNull(runBlocking { TitleActions.playBest(meta, null) }); return played?.stream?.name }

    @Test fun playAsksOnceAndKeepsToIt() {
        addons.streams("Quick").hasSized("movie", "tt7110", Triple("Film 1080p", 500, "8 GB"), Triple("Film 1080p x265", 300, "1.8 GB"), Triple("Film 720p", 200, "900 MB"))
        addons["Quick"].hasSized("movie", "tt7111", Triple("Other 1080p", 500, "700 MB")); addons["Quick"].hasSized("movie", "tt7112", Triple("Third 1080p", 90, "6 GB"), Triple("Third 480p", 50, "600 MB"))
        addons.install()
        // Nothing on screen that could ask (the TV): as on Wi-Fi.
        assertEquals("Film 1080p", play(film("tt7110")))
        rule.setContent { KinostashTheme { MobileDataQuestion() } }; rule.waitForIdle()
        // One that's small anyway isn't worth a question, nor is the only one there is.
        assertEquals("Other 1080p", play(film("tt7111")))
        addons["Quick"].hasSized("movie", "tt7113", Triple("Lonely 1080p", 90, "6 GB")); assertEquals("Lonely 1080p", play(film("tt7113")))
        fun press(id: String) = CoroutineScope(Dispatchers.Default).async { played = null; said.clear(); TitleActions.playBest(film(id), null) }
        // Not now: nothing plays, and it's asked again.
        press("tt7110").let { rule.until("the question") { rule.onNodeWithText("You're on mobile data").isShown() }; rule.onNodeWithText("Don't play it now").performClick(); assertNull(runBlocking { it.await() }) }
        assertNull(played); assertNull(Core.settings.mobileData)
        press("tt7110").let {
            rule.until("the question") { rule.onNodeWithText("You're on mobile data").isShown() }
            rule.onNodeWithText("This one: 1080p, 8.0 GB").assertExists(); rule.onNodeWithText("This one: 1080p, 1.8 GB").assertExists()
            rule.onNodeWithText("Up to 500 MB an hour").performClick()
            assertNull(runBlocking { it.await() })
        }
        assertEquals("Film 720p", played!!.stream!!.name); assertEquals(listOf("On mobile data: 720p, 900 MB"), said.toList())
        assertEquals(DataUse.MB_500, Core.settings.mobileData)
        // From then on without a question. On Wi-Fi as always.
        assertEquals("Third 480p", play(film("tt7112")))
        metered = false; assertEquals("Third 1080p", play(film("tt7112"))); assertEquals(emptyList<String>(), said.toList())
    }

    /** Going on with a film: the copy you had, unless it's too big for here. */
    @Test fun goingOnWithIt() {
        Core.settings.mobileData = DataUse.GB_1
        addons.streams("Quick").hasSized("movie", "tt7120", Triple("Film 1080p", 500, "8 GB"), Triple("Film 1080p x265", 30, "1.8 GB"), Triple("Film 720p", 200, "900 MB"))
        addons.install()
        val copies = runBlocking { Core.addons.streams("movie", "tt7120") }
        fun stopped(name: String) { Core.lastStreams.record("tt7120", copies.first { it.name == name }); Core.history.update(WatchEntry("tt7120", "tt7120", "movie", "Film", null, null, 1_800_000, 7_200_000, System.currentTimeMillis()), force = true) }
        stopped("Film 1080p x265"); assertEquals("Film 1080p x265", play(film("tt7120")))
        stopped("Film 1080p"); assertEquals("Film 720p", play(film("tt7120")))
        metered = false; assertEquals("Film 1080p", play(film("tt7120")))
    }

    // --- Leaving Wi-Fi ---------------------------------------------------------------------------

    @Test fun leavingWifiWithAFilmOn() = runBlocking {
        Core.settings.mobileData = DataUse.MB_500; metered = false
        addons.streams("Quick").hasSized("movie", "tt7130", Triple("Film 1080p", 500, "8 GB"), Triple("Film 720p", 200, "900 MB")); addons.install()
        film("tt7130")
        val copies = Core.addons.streams("movie", "tt7130")
        val changes = java.util.Collections.synchronizedList(ArrayList<String>())
        val on = object : MobileData.Film {
            @Volatile var stream = copies.first { it.name == "Film 1080p" }
            override val request get() = PlayRequest(stream, "Film", "movie", "tt7130", "tt7130", "Film", null, null)
            override val streams = true
            @Volatile override var left = 0.9f
            override fun change(to: StreamItem) { changes += to.name; stream = to }
        }
        fun wait(ms: Long = 600) = Thread.sleep(ms)
        val watch = launch(Dispatchers.Default) { MobileData.whileOn(on, everyMs = 40) }
        wait(); assertEquals(emptyList<String>(), changes.toList())
        // Out of the door: no connection for a moment, then mobile data.
        network = false; wait(200); metered = true; network = true
        rule.until("the change") { changes.toList() == listOf("Film 720p") }
        assertEquals("On mobile data now: changing to 720p, 900 MB", said.last())
        // The big one picked by hand here stays, also through a tunnel.
        on.stream = copies.first { it.name == "Film 1080p" }; network = false; wait(200); network = true; wait()
        assertEquals(1, changes.size)
        // Nearly over: not worth it. And without a limit nothing happens.
        metered = false; wait(200); on.left = 0.005f; metered = true; wait(); assertEquals(1, changes.size)
        on.left = 0.9f; Core.settings.mobileData = DataUse.AS_ON_WIFI; metered = false; wait(200); metered = true; wait(); assertEquals(1, changes.size)
        watch.cancelAndJoin()
    }

    // --- Only what's watched ---------------------------------------------------------------------

    /** A film of two hours and 1.8 GB (250 KB a second) that comes in at 5 MB a second, minute by minute. */
    private class Rig : AheadOnly.Server, AheadOnly.Film {
        var t = 0L; override var positionMs = 0L; override val durationMs = 7_200_000L; override var speed = 1f; override var waiting = false
        var fetched = 0L; var asking = true; var rate = 5_000_000L; val told = ArrayList<Boolean>(); var gone = false
        val size = 1_800_000_000L
        override suspend fun state(hash: String, file: Int?) = if (gone) null else AheadOnly.State(fetched, if (asking) rate else 0, size)
        override suspend fun fetch(hash: String, on: Boolean) { told += on; asking = on }
        val ahead = AheadOnly(this, this) { t }
        fun run(seconds: Int, saves: Boolean = true) = runBlocking { repeat(seconds / 2) { ahead.step("h", 0, saves); t += 2_000; if (asking) fetched = minOf(size, fetched + rate * 2); positionMs += (2_000 * speed).toLong() } }
    }

    @Test fun onlyTheNextMinutesComeIn() {
        val wifi = Rig().apply { run(600, saves = false) }
        assertEquals("all of it on Wi-Fi", wifi.size, wifi.fetched); assertEquals(emptyList<Boolean>(), wifi.told)
        val r = Rig().apply { run(600) }
        val watched = 600 * 250_000L
        assertTrue("after ten minutes ${r.fetched / 1_000_000} MB", r.fetched - watched in 35_000_000..100_000_000)
        // Half of what's ahead is used up, then it goes on: a few times, not every moment.
        assertTrue("${r.told}", r.told.size in 3..9); assertTrue("never stuck", r.fetched > watched)
        // A jump: at once what's needed there, and then rest again.
        val before = r.fetched; r.positionMs += 3_000_000; r.asking = false; r.run(4)
        assertTrue(r.asking); r.run(60); assertTrue("${(r.fetched - before) / 1_000_000} MB", r.fetched - before in 70_000_000..100_000_000); assertTrue(!r.asking)
        // Paused: nothing more comes in, however long.
        r.speed = 0f; r.run(10); val paused = r.fetched; r.run(1_800); assertEquals(paused, r.fetched)
        // It has to wait all the same (a player's own idea of what it needs): more, now.
        r.speed = 1f; r.waiting = true; r.run(6); assertTrue(r.asking)
    }

    @Test fun nearTheEndOnlyTheRest() {
        val r = Rig().apply { run(60) }; val before = r.fetched
        r.positionMs = 7_200_000 - 120_000; r.asking = false; r.run(100)
        assertTrue("${(r.fetched - before) / 1_000_000} MB for the last 30", r.fetched - before in 30_000_000..60_000_000)
        assertTrue("it doesn't go on for something that isn't there", !r.asking)
    }

    @Test fun bigOnesAndStrangeAnswers() {
        // 4K picked by hand: five minutes of it would be 700 MB.
        val big = Rig().apply { rate = 20_000_000 }
        val huge = object : AheadOnly.Film by big { override val durationMs = 720_000L } // (the same film ten times as dense)
        val a = AheadOnly(huge, big) { big.t }
        runBlocking { repeat(60) { a.step("h", 0, true); big.t += 2_000; if (big.asking) big.fetched += big.rate * 2; big.positionMs += 2_000 } }
        assertTrue("${big.fetched / 1_000_000} MB for two minutes of 300", big.fetched in 300_000_000..620_000_000)
        // The server says nothing for a while, or starts asking again by itself.
        val r = Rig().apply { gone = true; run(20); assertEquals(emptyList<Boolean>(), told); gone = false; run(90) }
        assertTrue(!r.asking); r.asking = true; r.run(20); assertTrue("told again", !r.asking)
        // The limit is taken off (or you're on Wi-Fi again): all of it, as always.
        r.run(4, saves = false); assertTrue(r.asking); val n = r.told.size; r.run(60, saves = false); assertEquals(n, r.told.size)
    }

    @Test fun closingTheFilmEndsIt() = runBlocking {
        val r = Rig()
        fun watch(hash: String, saves: Boolean = true) = launch(Dispatchers.Default) { AheadOnly(r, r).watch(hash, 0) { saves } }
        val one = watch("aa"); val two = watch("aa"); Thread.sleep(200)
        one.cancelAndJoin(); assertEquals("the next episode is in the same torrent", emptyList<Boolean>(), r.told)
        two.cancelAndJoin(); assertEquals(listOf(false), r.told)
        watch("bb", saves = false).let { Thread.sleep(100); it.cancelAndJoin() }; assertEquals(listOf(false), r.told)
        // One that keeps nothing (on a phone) is left alone.
        val phone = object : AheadOnly.Server by r { override suspend fun hoards() = false; override suspend fun state(hash: String, file: Int?) = error("not asked") }
        launch(Dispatchers.Default) { AheadOnly(r, phone).watch("cc", 0) { true } }.join(); assertEquals(listOf(false), r.told)
    }

    @Test fun whatTheServerIsTold() {
        org.json.JSONObject(ServerUrls.paceBody(-1)).getJSONObject("growler").let { assertEquals(0, it.getInt("flood")); assertEquals(-1, it.getInt("pulse")) }
        assertTrue("uploads" !in ServerUrls.createBody("aa", emptyList())); assertTrue("\"uploads\":false" in ServerUrls.createBody("aa", emptyList(), share = false))
    }

    // --- Settings --------------------------------------------------------------------------------

    @Test fun theSetting() {
        rule.setContent { KinostashTheme { Column(Modifier.verticalScroll(rememberScrollState())) { GeneralSettings() } } }
        rule.onNodeWithText("On a metered connection").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Up to 1 GB an hour").performScrollTo().performClick()
        assertEquals(DataUse.GB_1, Core.settings.mobileData); rule.onNodeWithText("Mostly 1080p, in smaller files.").assertExists()
        rule.onNodeWithText("As on Wi‑Fi").performScrollTo().performClick()
        assertEquals(DataUse.AS_ON_WIFI, Core.settings.mobileData)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.isShown() = runCatching { assertExists() }.isSuccess
}

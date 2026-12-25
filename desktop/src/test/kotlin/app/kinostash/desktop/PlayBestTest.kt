package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AddonHealth
import app.kinostash.android.data.AddonHttp
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.Video
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Play starts with what the addons have, instead of waiting for the slowest of them. */
class PlayBestTest {
    private val addons = FakeAddons()
    private var played: PlayRequest? = null

    @Before fun setUp() {
        Core.init(TestPlatform("play"))
        OfflineDownloads.init()
        Core.settings.quality = QualityPref.of(VideoQuality.P1080)
        Core.player = object : PlayerLauncher {
            override fun play(req: PlayRequest) { played = req }
            override fun playDownload(d: DownloadItem) {}
        }
    }
    @After fun tearDown() = addons.close()

    /** Presses Play; what it says when nothing plays, and how long it took. */
    private fun play(id: String): Pair<String?, Long> {
        played = null
        val meta = MetaDetail(id, "movie", "Film", null, null, null, null, null, null, emptyList(), null, emptyList())
        val start = System.currentTimeMillis()
        val said = runBlocking { TitleActions.playBest(meta, null) }
        return said to System.currentTimeMillis() - start
    }

    @Test fun aHangingAddonDoesntHoldUpTheFilm() {
        addons.streams("Quick").has("movie", "tt1", "Quick 1080p" to 90, "Quick 720p" to 200)
        addons.streams("Hangs").has("movie", "tt1", "Hangs 1080p" to 500, afterMs = 9_000)
        addons.install()
        play("tt1").let { (said, ms) ->
            assertNull(said); assertEquals("Quick 1080p", played!!.stream!!.name)
            assertTrue("after $ms ms", ms in 2_500..5_000)
        }
        // Pressed again (or the page had been open for a while): at once.
        play("tt1").let { (_, ms) -> assertEquals("Quick 1080p", played!!.stream!!.name); assertTrue("after $ms ms", ms < 1_500) }
    }

    /** The best shared copy is a dub: the one in the film's own language plays, or one in yours. When there's none, it says so. */
    @Test fun itPlaysInTheRightLanguage() {
        val said = ArrayList<String>()
        Core.init(object : TestPlatform("sound-play") { override fun toast(message: String, long: Boolean) { said += message } }); OfflineDownloads.init()
        Core.settings.quality = QualityPref.of(VideoQuality.P1080)
        addons.streams("Quick").has("movie", "tt33", "Film 2001 Castellano 1080p" to 500, "Film 2001 1080p" to 60, "Film 2001 GERMAN 720p" to 30)
        addons["Quick"].has("movie", "tt34", "Film 2001 ITA 1080p" to 40)
        addons.install()
        fun play(id: String, language: String): String {
            said.clear(); Core.settings.soundLanguage = language
            runBlocking { assertNull(TitleActions.playBest(MetaDetail(id, "movie", "Film", null, null, null, null, null, null, emptyList(), null, emptyList(), countries = listOf("United States")), null)) }
            return played!!.stream!!.name
        }
        assertEquals("Film 2001 1080p", play("tt33", "")); assertTrue(said.isEmpty())
        assertEquals("Film 2001 GERMAN 720p", play("tt33", "de")); assertTrue(said.isEmpty())
        assertEquals("Film 2001 1080p", play("tt33", "fr")); assertEquals(listOf("No copy in French: this one has the original sound"), said.map { it.replace("Französisch", "French") })
        assertEquals("Film 2001 ITA 1080p", play("tt34", "")); assertEquals(listOf("Only found it in Italian"), said)
    }

    @Test fun theCopyYouWereWatchingIsWaitedFor() {
        val slow = addons.streams("Slow"); slow.has("movie", "tt2", "Slow 720p" to 9)
        addons.install()
        play("tt2")
        val mine = played!!.stream!!
        Core.lastStreams.record("tt2", mine)
        Core.history.update(WatchEntry("tt2", "tt2", "movie", "Film", null, null, 600_000, 6_000_000, System.currentTimeMillis()))
        // Another addon has a better one at once, and the slow one takes four seconds.
        addons.streams("Quick").has("movie", "tt2", "Quick 1080p" to 90)
        slow.has("movie", "tt2", "Slow 720p" to 9, afterMs = 4_000)
        runBlocking { Core.addons.install(addons["Quick"].url) }
        app.kinostash.android.data.AddonClient.refreshAll()
        play("tt2").let { (said, ms) -> assertNull(said); assertEquals(mine.key, played!!.stream!!.key); assertTrue("after $ms ms", ms < 7_000) }
    }

    /** The addon had mixed in the seventh season's fifth, and that was played: going on doesn't go on with that, unless you picked it. */
    @Test fun notTheWrongEpisodeAgain() {
        addons.streams("Quick").has("series", "tt41:1:5", "Star.Show.S07E05.1080p" to 300, "Star.Show.S01E05.1080p" to 40); addons.install()
        val video = Video("tt41:1:5", "Five", 1, 5, null, null)
        fun go(): String { runBlocking { assertNull(TitleActions.playBest(MetaDetail("tt41", "series", "Star Show", null, null, null, null, null, null, emptyList(), null, listOf(video)), video)) }; return played!!.stream!!.description.lineSequence().first() }
        assertEquals("Star.Show.S01E05.1080p", go())
        val wrong = runBlocking { Core.addons.streams("series", "tt41:1:5") }.first { it.other != null }; assertEquals("S7E5", wrong.other)
        Core.lastStreams.record("tt41:1:5", wrong); Core.history.update(WatchEntry("tt41:1:5", "tt41", "series", "Star Show", null, null, 30_000, 1_200_000, System.currentTimeMillis()))
        assertEquals("Star.Show.S01E05.1080p", go())
        app.kinostash.android.player.TrackMemory.rememberRelease("tt41", wrong, byHand = true); assertEquals("you know better", "Star.Show.S07E05.1080p", go())
    }

    @Test fun theNextEpisodeComesInTheQualityYouChangedTo() {
        fun next(show: String): String {
            val video = Video("$show:1:2", "Two", 1, 2, null, null)
            runBlocking { assertNull(TitleActions.playBest(MetaDetail(show, "series", "Show", null, null, null, null, null, null, emptyList(), null, listOf(video)), video)) }
            return played!!.stream!!.name
        }
        val quick = addons.streams("Quick")
        for (show in listOf("tt30", "tt31")) quick.has("series", "$show:1:2", "Quick 4K" to 40, "Quick 1080p" to 90, "Quick 720p" to 200)
        addons.install()
        assertEquals("your setting", "Quick 1080p", next("tt30"))
        TrackMemory.rememberQuality("tt30", VideoQuality.P2160)
        assertEquals("Quick 4K", next("tt30"))
        assertEquals("another show", "Quick 1080p", next("tt31"))
        Core.settings.quality = QualityPref.of(VideoQuality.P720)
        assertEquals("what you said last", "Quick 720p", next("tt30"))
    }

    @Test fun anAddonThatStumblesGetsASecondChance() {
        val slow = addons.streams("Slow"); addons.streams("Empty")
        slow.has("movie", "tt32", "Slow 720p" to 9)
        addons.install()
        slow.stumbles.set(AddonHttp.MAX_ATTEMPTS)
        assertNull(play("tt32").first)
        assertEquals("Slow 720p", played!!.stream!!.name)
        assertEquals(1, addons["Empty"].asked.count { it.startsWith("/stream/") })
    }

    @Test fun oneThatHasBeenFailingForAWhileIsntWaitedFor() {
        val dead = addons.streams("Dead")
        addons.install()
        dead.down = true
        repeat(AddonHealth.TRIP_AFTER) { AddonClient.health.failure(dead.url.removeSuffix("/manifest.json"), "HTTP 504") }
        assertEquals("No streams found: Dead didn't answer. Try again in a moment.", play("tt33").first)
        assertEquals(0, dead.asked.count { it.startsWith("/stream/") })
    }

    @Test fun nothingToPlaySaysWhoDidntAnswer() {
        addons.streams("Empty"); addons.streams("Broken").down = true
        addons.install()
        assertEquals("No streams found: Broken didn't answer. Try again in a moment.", play("tt3").first)
        addons["Broken"].down = false
        assertEquals("No streams found", play("tt3").first)
    }
}

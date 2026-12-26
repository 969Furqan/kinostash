package app.kinostash.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlaybackRecovery
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.ui.KinostashTheme
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.State
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * The Windows player with the real VLC engine and real files: which subtitles and audio come on, what
 * carries over to another copy, and what happens when a copy hangs, the connection breaks or the
 * internet is away. Skipped where VLC or ffmpeg isn't installed.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class DesktopPlayerLiveTest {
    private lateinit var server: HttpServer
    private var session: PlayerSession? = null
    /** Like a torrent that needs a few seconds for its first piece. */
    private val slowStart = java.util.concurrent.atomic.AtomicBoolean(true)
    /** The middle of /hangs/long.mkv never comes, that of /breaks/long.mkv breaks the connection off. */
    private val troubled = java.util.concurrent.atomic.AtomicBoolean(true)
    private val internet = java.util.concurrent.atomic.AtomicBoolean(true)
    private val sendsAfterAll = java.util.concurrent.atomic.AtomicBoolean(false)
    /** What the streaming server of /mixed/ was asked for. */
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val opened = java.util.concurrent.atomic.AtomicInteger()
    private val began = System.currentTimeMillis()
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before fun setUp() {
        assumeTrue(runCatching { NativeDiscovery().discover() }.getOrDefault(false) && File("/usr/bin/ffmpeg").exists())
        makeVideos()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            createContext("/manifest.json") { it.reply("""{"id":"test.subs","name":"Subs","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""") }
            createContext("/subtitles/") { it.reply("""{"subtitles":[{"id":"1","url":"$base/broken.srt","lang":"eng"},{"id":"2","url":"$base/en.srt","lang":"eng"},{"id":"3","url":"$base/fr.srt","lang":"fre"}]}""") }
            createContext("/qualities/manifest.json") { it.reply("""{"id":"test.qualities","name":"Test","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}""") }
            createContext("/qualities/stream/") { x -> x.reply(listOf("1080p", "720p", "480p").joinToString(",", "{\"streams\":[", "]}") { q -> """{"name":"Test $q","title":"$q","url":"$base/video/long.mkv?$q"}""" }) }
            createContext("/torrents/") { Thread.sleep(60_000); it.close() }
            // Two torrents: one that nobody sends, and one that comes in.
            createContext("/mixed/manifest.json") { it.reply("""{"id":"test.mixed","name":"Test","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}""") }
            createContext("/mixed/stream/") { x -> x.reply("""{"streams":[{"name":"Nobody 1080p","title":"👤 6","infoHash":"$NOBODY","fileIdx":0},{"name":"Everybody 1080p","title":"👤 60","infoHash":"$EVERYBODY","fileIdx":0}]}""") }
            createContext("/mixed/") { x ->
                val path = x.requestURI.path; asked += path.removePrefix("/mixed/")
                when {
                    path.endsWith("/stats.json") -> x.reply(if (NOBODY in path) """{"peers":0,"downloadSpeed":0}""" else """{"peers":9,"downloadSpeed":900000}""")
                    path.endsWith("/remove") || path.endsWith("/settings") -> x.reply("{}")
                    NOBODY in path -> { while (!sendsAfterAll.get()) Thread.sleep(50); x.file(File(videos, "long.mkv")) }
                    else -> { Thread.sleep(300); x.file(File(videos, "long.mkv")) }
                }
            }
            // Two links: one that has a lot to read before the film begins, and one that's there at once.
            createContext("/links/manifest.json") { it.reply("""{"id":"test.links","name":"Test","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}""") }
            createContext("/links/stream/") { x -> x.reply("""{"streams":[{"name":"Fonts 1080p","title":"x","url":"$base/fonts/fonts.mkv"},{"name":"Other 1080p","title":"x","url":"$base/video/long.mkv?other"}]}""") }
            createContext("/fonts/") { it.film { _, _ -> Thread.sleep(18); true } } // some 450 KB a second
            createContext("/read/manifest.json") { it.reply("""{"id":"test.read","name":"Test","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}""") }
            createContext("/read/stream/") { x -> x.reply("""{"streams":[{"name":"Test 1080p","title":"Show 1080p","url":"$base/video/spanish.mkv"},{"name":"Test 1080p","title":"Show 1080p EngSubs","url":"$base/video/both.mkv"}]}""") }
            createContext("/broken.srt") { it.reply("<html>Busy</html>") }
            createContext("/en.srt") { it.reply("1\n00:00:00,000 --> 00:01:00,000\nADDON ENGLISH\n") }
            createContext("/fr.srt") { it.reply("1\n00:00:00,000 --> 00:01:00,000\nADDON FRENCH\n") }
            createContext("/video/") { it.file(File(videos, it.requestURI.path.substringAfterLast('/'))) }
            createContext("/hangs/") {
                it.film(answersFirst = true) { from, at ->
                    // Asked for the middle: nothing. Read on into it from the start: a trickle.
                    if (troubled.get() && from !in MIDDLE && at in MIDDLE) Thread.sleep(200)
                    while (troubled.get() && from in MIDDLE) Thread.sleep(50)
                    true
                }
            }
            createContext("/breaks/") { it.film { _, at -> !(troubled.get() && at in MIDDLE) } }
            createContext("/channel") { x -> // what's on right now: its last four pieces of two seconds each
                val on = ((System.currentTimeMillis() - began) / 2_000).toInt() + 4
                x.reply("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${on - 4}\n" + (on - 4 until on).joinToString("") { "#EXTINF:2.0,\n/video/part${it % 100}.ts\n" })
            }
            createContext("/hiccup/") { // breaks off three seconds in, the first time it's opened
                if (it.from() == 0L) opened.incrementAndGet()
                it.film { _, at -> opened.get() > 1 || at !in 0.01..0.98 }
            }
            createContext("/slow/") { if (slowStart.getAndSet(false)) Thread.sleep(3_500); it.file(File(videos, it.requestURI.path.substringAfterLast('/'))) }
            start()
        }
        Core.init(TestPlatform("live"))
        OfflineDownloads.init()
        runBlocking { Core.addons.install("$base/manifest.json") }
        Core.settings.subtitleLanguage = "en"
        app.kinostash.android.player.TrackMemory.forgetAll() // (what was chosen for this film in another test)
        Connectivity.ask = { internet.get() }
    }

    @After fun tearDown() {
        troubled.set(false)
        ServerUrls.base = ServerUrls.BASE_URL
        session?.close()
        DesktopPlayer.session.value = null
        if (::server.isInitialized) server.stop(0)
    }

    private fun play(path: String, before: PlayerSession? = null, id: String = "tt1"): PlayerSession {
        val s = PlayerSession(PlayRequest(copy(path), "Film", "movie", id, id, "Film", null, null), before)
        session = s
        DesktopPlayer.session.value = s
        return s
    }
    private fun leftOffAt(seconds: Int) = Core.history.update(WatchEntry("tt1", "tt1", "movie", "Film", null, null, seconds * 1_000L, 300_000, 1_000), force = true)
    private val PlayerSession.at get() = positionMs.longValue / 1000.0
    private fun PlayerSession.state() = mp?.status()?.state()
    private fun copy(path: String) = StreamItem("Test", path, "", null, null, "$base/$path", emptyList(), path.substringAfterLast('/'))

    private fun until(what: String, seconds: Int = 15, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); Thread.sleep(50) }
    }
    private fun PlayerSession.shown() = cues.value.map { it.text }
    private fun PlayerSession.ownTrack() = mp?.subpictures()?.track() ?: -1
    private fun PlayerSession.audio() = audioTracks().firstOrNull { it.selected }?.label.orEmpty()

    @Test fun addonSubtitlesTakeTheFilesPlaceWhenItLacksYourLanguage() {
        val s = play("video/spanish.mkv")
        until("the addon's English lines") { s.shown() == listOf("ADDON ENGLISH") } // the broken one is passed over
        repeat(20) { assertEquals("the file's Spanish ones are off", -1, s.ownTrack()); Thread.sleep(50) }
    }

    @Test fun theFilesOwnComeFirst() {
        val s = play("slow/both.mkv") // slower to start than the subtitles are to arrive
        until("the file's English track") { s.subtitleTracks().any { it.selected && "English" in it.label && it.addon == null } }
        Thread.sleep(800)
        assertEquals(emptyList<String>(), s.shown())
    }

    @Test fun offMeansOff() {
        Core.settings.subtitleLanguage = ""
        val s = play("video/spanish.mkv")
        until("playing") { s.positionMs.longValue > 1_500 }
        assertEquals(-1, s.ownTrack())
        assertEquals(emptyList<String>(), s.shown())
    }

    /** In a language you don't speak: the film's subtitles that don't say what they're in come on, and with none at all a copy that says it has yours is offered. */
    @Test fun whenNothingIsInYourLanguage() {
        runBlocking { Core.addons.addons.value.toList().forEach(Core.addons::remove); Core.addons.install("$base/read/manifest.json") }
        TrackMemory.rememberOriginal("ttread", listOf("jpn"), 100)
        val s = play("video/unnamed.mkv", id = "ttread")
        until("the only ones there are") { s.subtitleTracks().singleOrNull()?.selected == true }
        until("a while") { s.positionMs.longValue > 7_500 }; assertEquals(null, s.unread.offer.value)
        s.switchSource(copy("video/japanese.mkv"))
        until("the offer") { s.unread.offer.value != null }
        assertEquals("Show 1080p EngSubs" to "English", s.unread.offer.value!!.description to s.unread.language)
        s.pickSource(s.unread.offer.value!!)
        until("its English ones") { s.subtitleTracks().any { it.selected && "English" in it.label } }; assertEquals(null, s.unread.offer.value)
    }

    /** The file begins with English: Japanese is taken when the film was made in it, or when that's what you want in general. */
    @Test fun theSoundYouWant() {
        TrackMemory.rememberOriginal("ttsound1", listOf("jpn"), 100)
        for (id in listOf("ttsound1", "ttsound2")) {
            if (id == "ttsound2") Core.settings.soundLanguage = "ja"
            val s = play("video/both.mkv", id = id)
            until("Japanese") { "Japanese" in s.audio() }
            s.close()
        }
        // Your choice while watching is for this show, and comes first.
        val s = play("video/both.mkv", id = "ttsound2")
        until("audio tracks") { "Japanese" in s.audio() }
        s.selectAudio(s.audioTracks().first { "English" in it.label })
        until("English") { "English" in s.audio() }
        s.close()
        val again = play("video/both.mkv", id = "ttsound2")
        until("English again") { again.at > 1.5 && "English" in again.audio() }
        again.close()
    }

    @Test fun anotherCopyKeepsYourAudioAndSubtitles() {
        val s = play("video/both.mkv")
        until("audio tracks") { s.audioTracks().size == 2 }
        s.selectAudio(s.audioTracks().first { "Japanese" in it.label })
        until("the subtitle list") { s.availableSubs.value.size == 3 }
        s.loadAddonSubtitle("fre")
        until("the French lines") { s.shown() == listOf("ADDON FRENCH") }
        until("Japanese audio") { "Japanese" in s.audio() }
        s.switchSource(copy("video/spanish.mkv"))
        until("the other copy") { s.req.stream?.name == "video/spanish.mkv" && s.isPlaying.value && s.audioTracks().size == 2 }
        until("Japanese audio again") { "Japanese" in s.audio() }
        assertEquals(listOf("ADDON FRENCH"), s.shown())
        assertEquals(-1, s.ownTrack())
        assertEquals("fre", TrackMemory.subtitles("tt1"))
    }

    /** Of the picture that's on, what's drawn in its top left corner: "red", "green" or nothing. (The films for this are dark.) */
    private fun PlayerSession.sign(): String? {
        val p = frame.value?.toAwtImage() ?: return null
        var red = 0; var green = 0; var n = 0
        for (y in 2 until p.height / 4) for (x in 2 until p.width / 4) { val c = java.awt.Color(p.getRGB(x, y)); n++; if (c.red > 150 && c.green < 100) red++; if (c.green > 150 && c.red < 100) green++ }
        return if (red > n / 2) "red" else if (green > n / 2) "green" else null
    }

    /** An addon's .ass file with a look of its own is shown as it was made, by VLC: in this copy and in the next. */
    @Test fun anAddonsAnimeSubtitlesAsTheyWereMade() {
        val head = "[Script Info]\nScriptType: v4.00+\nPlayResX: 320\nPlayResY: 180\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n" +
            "Style: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,10,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
        fun box(from: String, to: String, colour: String) = "Dialogue: 0,$from,$to,Default,,0,0,0,,{\\an7\\pos(0,0)\\p1\\bord0\\1c&H$colour&}m 0 0 l 90 0 90 50 0 50\n"
        server.createContext("/anime/manifest.json") { it.reply("""{"id":"test.anime","name":"Anime","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""") }
        server.createContext("/anime/subtitles/") { it.reply("""{"subtitles":[{"id":"1","url":"$base/anime/de.ass","lang":"ger"}]}""") }
        server.createContext("/anime/de.ass") { it.reply(head + box("0:00:00.00", "0:00:30.00", "0000FF") + box("0:00:30.00", "0:01:00.00", "00FF00") + "Dialogue: 0,0:00:00.00,0:01:00.00,Default,,0,0,0,,WORTE\n") }
        runBlocking { Core.addons.install("$base/anime/manifest.json") }
        val s = play("video/dark.mkv")
        until("it plays") { s.isPlaying.value && s.availableSubs.value.any { it.lang == "ger" } }
        s.loadAddonSubtitle("ger")
        until("the sign as it was made") { s.sign() == "red" }
        until("not its words as well") { s.shown().isEmpty() }
        assertEquals(listOf("German · addon"), s.subtitleTracks().filter { it.selected }.map { it.label })
        assertTrue("VLC's own name for it isn't in the list: ${s.subtitleTracks().map { it.label }}", s.subtitleTracks().all { it.addon != null })
        s.seekTo(35_000); until("the sign that's there") { s.sign() == "green" }
        s.changeSubtitleDelay(8_000); s.seekTo(27_000)
        until("eight seconds later: still the one before") { s.at > 31 && s.sign() == "red" }
        until("and then the next") { s.sign() == "green" }
        assertTrue("at ${s.at} s", s.at >= 37)
        s.changeSubtitleDelay(-8_000)
        s.switchSource(copy("video/dark2.mkv"))
        until("the other copy") { s.req.stream?.name == "video/dark2.mkv" && s.isPlaying.value }
        until("as it was made there, too") { s.sign() == "green" && s.shown().isEmpty() }
        s.selectSubtitle(null)
        until("off") { s.sign() == null && s.shown().isEmpty() }
    }

    /** The graphics card says it can decode a film, and no picture comes: it's decoded without it, from the same moment. */
    @Test fun aGraphicsCardThatShowsNothingIsLeftOut() {
        DesktopPlayer.cardIsBlind = true
        try {
            leftOffAt(30)
            val s = play("video/long.mkv")
            until("it plays, unseen") { s.at > 31 && s.frame.value == null }
            until("a picture after all") { s.frame.value != null }
            assertTrue(DesktopPlayer.inSoftware)
            assertTrue("from the same moment, as nothing of it has been seen (${s.at})", s.at in 30.0..33.0)
            until("and on") { s.at > 40 && s.isPlaying.value }
        } finally { DesktopPlayer.cardIsBlind = false; DesktopPlayer.inSoftware = false }
    }

    /** The delay you've set for all subtitles, and one you set for this film, hold for each copy. */
    @Test fun theDelayStaysWithAnotherCopy() {
        Core.settings.subtitleDelayMs = 750
        try {
            val s = play("video/both.mkv")
            fun vlc() = s.mp?.subpictures()?.delay()
            assertEquals(750, s.subtitleDelayMs.intValue)
            until("the usual delay") { s.isPlaying.value && vlc() == 750_000L }
            s.changeSubtitleDelay(500)
            until("half a second more") { vlc() == 1_250_000L }
            s.switchSource(copy("video/spanish.mkv"))
            until("the other copy") { s.req.stream?.name == "video/spanish.mkv" && s.isPlaying.value && vlc() == 1_250_000L }
        } finally { Core.settings.subtitleDelayMs = 0 }
    }

    /** In the player's own window, while it plays: Q, then a tap on another quality. */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun anotherQualityIsATapAwayAndGoesOnFromThere() {
        runBlocking { Core.addons.install("$base/qualities/manifest.json") }
        leftOffAt(100)
        val s = play("video/long.mkv?1080p")
        until("it plays") { s.at > 101 }
        runDesktopComposeUiTest(1100, 620) {
            setContent { KinostashTheme { PlayerOverlay(s) {} } }
            fun wait(what: String, ok: () -> Boolean) = until(what) { waitForIdle(); ok() }
            fun quality(name: String) = onAllNodes(isSelectable() and hasText(name))
            wait("keys") { s.inFront }
            onRoot().performKeyInput { pressKey(Key.Q) }
            wait("the qualities") { quality("480p").fetchSemanticsNodes().isNotEmpty() }
            quality("1080p")[0].assertIsSelected()
            System.getenv("KS_SHOTS")?.let { dir ->
                File(dir).mkdirs()
                javax.imageio.ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", File(dir, "quality.png"))
            }
            val at = s.at
            quality("720p")[0].performClick()
            wait("it goes on in 720p") { s.source.value?.name == "Test 720p" && s.isPlaying.value && s.at > at + 1 }
            assertTrue("from the same moment", s.at < at + 15)
            wait("the dialog's gone") { quality("480p").fetchSemanticsNodes().isEmpty() }
        }
        assertEquals(QualityPref.of(VideoQuality.P720), TrackMemory.quality("tt1"))
        assertEquals("the copy to carry on with another time", s.source.value!!.key, Core.lastStreams.byVideo.value["tt1"])
    }

    /** The subtitle made for such a copy comes on, not a badly timed one; and the one made for this very file, when there is one. */
    @Test fun theSubtitleThatFitsThisCopy() = InPieces(File(videos, "big.mkv"), 40, 900).use { torrent ->
        ServerUrls.base = torrent.base
        Core.server = app.kinostash.android.FakeServer()
        val forThis = java.util.concurrent.atomic.AtomicBoolean()
        server.createContext("/fit/manifest.json") { it.reply("""{"id":"test.fit","name":"Fit","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""") }
        server.createContext("/fit/subtitles/") { x ->
            fun sub(name: String, lang: String, release: String, m: String = "i") = """{"id":"$name","url":"$base/fit/srt/$name","lang":"$lang","movieReleaseName":"$release","m":"$m"}"""
            x.reply(listOfNotNull(
                sub("DVD", "eng", "Film.2020.DVDRip.XviD-aXXo"), sub("LATE", "eng", "Film.2020.BluRay.x264-LATE"), sub("GOOD", "eng", "Film.2020.720p.BluRay.x264-GOOD"),
                sub("FR", "fre", "Film.2020.BluRay-FR"), sub("DE", "ger", "Film.2020.BluRay-DE"),
                sub("EXACT", "eng", "Film", "h").takeIf { forThis.get() && "videoHash=" in x.requestURI.toString() },
            ).joinToString(",", "{\"subtitles\":[", "]}"))
        }
        server.createContext("/fit/srt/") { x ->
            val name = x.requestURI.path.substringAfterLast('/')
            // A line every second and a half, for a second, in all of them but the DVD's and the late one at the same moments.
            fun at(ms: Int) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
            x.reply((0 until 190).joinToString("\n\n") { n -> val ms = n * 1_500 + (n * 37 % 11) * 40 + (if (name == "DVD") n * 13 else if (name == "LATE") 700 else 0); "${n + 1}\n${at(ms)} --> ${at(ms + 1_000)}\n$name $n" })
        }
        runBlocking { Core.addons.install("$base/fit/manifest.json") }
        for ((id, name, label) in listOf(Triple("ttfit1", "GOOD", "BluRay GOOD"), Triple("ttfit2", "EXACT", "made for this file"))) {
            forThis.set(name == "EXACT")
            val s = PlayerSession(PlayRequest(StreamItem("Test", "Test 1080p", "", "ab".repeat(20), 0, null, emptyList(), "Film.2020.1080p.BluRay.x264-XYZ.mkv"), "Film", "movie", id, id, "Film", null, null))
            session = s; DesktopPlayer.session.value = s
            val seen = LinkedHashSet<String>()
            until(name, 40) { s.shown().firstOrNull()?.let { seen += it.substringBefore(' ') }; name in seen }
            assertTrue("$seen", "DVD" !in seen && seen.last() == name)
            assertEquals("English · $label", s.subtitleTracks().single { it.selected }.label)
            // One you pick stays, also when the addons are asked again.
            s.subtitleTracks().firstOrNull { "LATE" in it.label }?.let(s::selectSubtitle) ?: s.loadAddonSubtitle("eng")
            until("yours") { s.shown().any { it.startsWith("LATE") } }
            Thread.sleep(if (name == "GOOD") 6_000 else 500)
            assertEquals("English · BluRay LATE", s.subtitleTracks().single { it.selected }.label)
            s.close()
        }
    }

    /** Carrying on in the middle of a torrent: only the pieces it takes for that are waited for. */
    @Test fun resumingATorrentTakesOnlyThePiecesItNeeds() {
        // Its start, its index at the end, where the film is (26), and what comes in while those are asked for. (That's more when the
        // computer is busy with something else, and never less: the best of three counts.)
        fun fine(came: List<Int>) = came.indexOf(26) in 0..5
        val all = ArrayList<List<Int>>()
        while (all.size < 3 && all.none(::fine)) InPieces(File(videos, "big.mkv"), 40, 700).use { torrent ->
            ServerUrls.base = torrent.base
            Core.server = app.kinostash.android.FakeServer()
            leftOffAt(200)
            val began = System.currentTimeMillis()
            val s = PlayerSession(PlayRequest(StreamItem("Test", "Test 720p", "", "ab".repeat(20), 0, null, emptyList(), "big.mkv"), "Film", "movie", "tt1", "tt1", "Film", null, null))
            session = s; DesktopPlayer.session.value = s
            until("it plays", 60) { s.isPlaying.value && s.at > 200.3 }
            println("RESUMED after ${System.currentTimeMillis() - began} ms, pieces ${torrent.came}")
            all += torrent.came.toList()
            s.close()
        }
        assertTrue("pieces $all", all.any(::fine))
    }

    /** A torrent needs a while to get going: the film plays on until it has. */
    @Test fun theFilmPlaysOnUntilTheOtherCopyIsReady() = InPieces(File(videos, "big.mkv"), 40, 700).use { torrent ->
        ServerUrls.base = torrent.base
        Core.server = app.kinostash.android.FakeServer()
        leftOffAt(100)
        val s = play("video/long.mkv?1080p")
        until("it plays") { s.at > 101 }
        val other = StreamItem("Test", "Test 720p", "", "ab".repeat(20), 0, null, emptyList(), "big.mkv")
        s.pickSource(other)
        val at = s.at; val began = System.currentTimeMillis()
        until("it gets ready") { s.copyChange.next.value?.name == "Test 720p" }
        var last = at; var gap = 0L; var seen = System.currentTimeMillis(); var changed = 0.0
        until("it goes on in 720p", 40) {
            if (changed == 0.0 && s.source.value?.name == "Test 720p") { changed = s.at; println("changes over after ${System.currentTimeMillis() - began} ms") }
            if (s.isPlaying.value && s.at > last) { last = s.at; gap = maxOf(gap, System.currentTimeMillis() - seen); seen = System.currentTimeMillis() }
            changed > 0 && s.isPlaying.value && s.at > changed + 3
        }
        println("the film stood still for $gap ms at most, pieces ${torrent.came}")
        assertTrue("the film stood still for $gap ms", gap < 1_500)
        assertNull(s.copyChange.next.value)
        // Another one after all, and never mind.
        ServerUrls.base = "$base/torrents"
        s.pickSource(other.copy(name = "Test 4K", infoHash = "cd".repeat(20)))
        until("it gets ready") { s.copyChange.next.value?.name == "Test 4K" }
        assertEquals(QualityPref.of(VideoQuality.P2160), TrackMemory.quality("tt1"))
        s.pickSource(s.source.value!!)
        assertNull(s.copyChange.next.value)
        assertEquals(QualityPref.of(VideoQuality.P720), TrackMemory.quality("tt1"))
        assertEquals("Test 720p", s.source.value?.name)
    }

    @Test fun aSlowStartStillGetsYourAudioLanguage() {
        TrackMemory.rememberAudio("tt1", "jpn")
        val s = play("slow/nosubs.mkv")
        until("Japanese audio") { "Japanese" in s.audio() }
    }

    // --- Trouble on the way ------------------------------------------------------------------

    private fun mixed(): PlayerSession {
        ServerUrls.base = "$base/mixed"; Core.server = app.kinostash.android.FakeServer()
        val copies = runBlocking { Core.addons.install("$base/mixed/manifest.json"); Core.addons.streams("movie", "tt1") }
        leftOffAt(100)
        return PlayerSession(PlayRequest(copies.first { it.name.startsWith("Nobody") }, "Film", "movie", "tt1", "tt1", "Film", null, null)).also { session = it; DesktopPlayer.session.value = it }
    }

    /** Paused, the picture is drawn once, and VLC's drawing thread rests. It's there at once when it's needed: to play on, to jump, to close. */
    @Test fun aPausedPictureIsDrawnOnce() {
        val s = play("video/long.mkv")
        until("it plays") { s.isPlaying.value && s.at > 1 }
        fun paused() { s.pause(); until("paused") { !s.isPlaying.value }; Thread.sleep(StillPicture.SETTLES_MS + 2 * StillPicture.REST_MS) }
        fun after(what: String, act: () -> Unit): Long { val v = s.frameVersion.intValue; val from = System.nanoTime(); act(); until(what) { s.frameVersion.intValue != v }; return (System.nanoTime() - from) / 1_000_000 }
        val on = ArrayList<Long>(); val jumps = ArrayList<Long>()
        repeat(4) {
            paused()
            val v = s.frameVersion.intValue; Thread.sleep(1_000)
            assertEquals("the same picture isn't drawn again", v, s.frameVersion.intValue)
            on += after("it plays on") { s.play() }
            paused()
            jumps += after("the picture there") { s.seekTo(20_000L + it * 30_000) }
        }
        println("RESULT plays on after $on ms, another picture after $jumps ms")
        assertTrue("$on", on.sorted()[1] < 350); assertTrue("$jumps", jumps.sorted()[1] < 1_000)
        paused()
        val from = System.nanoTime(); s.close(); until("it's closed") { s.mp == null || runCatching { s.state() }.getOrNull().let { it == null || it == State.STOPPED } }
        assertTrue("closed at once", (System.nanoTime() - from) / 1_000_000 < 1_500)
    }

    /** A torrent that nobody sends: after some seconds the next one is tried too, and plays. */
    @Test fun aTorrentNobodySends() {
        val start = System.currentTimeMillis()
        val s = mixed()
        until("the other one plays, where you were", 20) { s.source.value?.name == "Everybody 1080p" && s.isPlaying.value && s.at > 101 }
        println("plays after ${System.currentTimeMillis() - start} ms"); assertTrue(s.at < 115)
        until("the first one is let go") { "$NOBODY/remove" in asked }; assertTrue("$asked", "$EVERYBODY/remove" !in asked)
    }

    /** A link that takes longer to open than another one would, but does come in: it's kept. */
    @Test fun aLinkWithALotOfFonts() {
        val copies = runBlocking { Core.addons.install("$base/links/manifest.json"); Core.addons.streams("movie", "tt1") }
        val start = System.currentTimeMillis()
        val s = PlayerSession(PlayRequest(copies.first { it.name.startsWith("Fonts") }, "Film", "movie", "tt1", "tt1", "Film", null, null)).also { session = it; DesktopPlayer.session.value = it }
        val names = linkedSetOf<String?>()
        until("it plays", 40) { names += s.source.value?.name; s.isPlaying.value && s.at > 1 }
        println("plays ${s.source.value?.name} after ${System.currentTimeMillis() - start} ms")
        assertEquals("never another one", setOf<String?>("Fonts 1080p"), names); assertTrue("it took long enough to matter", System.currentTimeMillis() - start > 10_000)
        assertTrue("no word of another one any more", s.status.value != PlaybackRecovery.ALONGSIDE_NOTE)
    }

    /** It starts after all, a moment before the other one is ready: it stays, and the other one is let go. */
    @Test fun oneThatStartsAfterAll() {
        val s = mixed()
        until("the other one gets ready", 14) { asked.any { it.startsWith("$EVERYBODY/0") } }
        sendsAfterAll.set(true)
        until("something plays") { s.isPlaying.value && s.at > 101 }
        val name = s.source.value?.name; println("$name plays")
        until("the one that isn't needed is let go") { (if (name!!.startsWith("Nobody")) "$EVERYBODY/remove" else "$NOBODY/remove") in asked }
        val at = s.at; until("it goes on") { s.at > at + 2 }; assertEquals("no more changes", name, s.source.value?.name)
    }

    @Test fun aCopyThatHangsKeepsYourPlace() {
        leftOffAt(150)
        val s = play("hangs/long.mkv")
        until("it's open") { s.durationMs.longValue > 290_000 }
        Thread.sleep(700) // VLC says 0:00 as long as nothing comes
        assertEquals(150.0, s.at, 0.0)
        s.close()
        assertEquals("closed while it hung", 150_000, Core.history.positionFor("tt1"))

        val t = play("hangs/long.mkv")
        until("it's open again") { t.durationMs.longValue > 290_000 }
        t.switchSource(copy("video/long.mkv"))
        var lowest = Double.MAX_VALUE
        until("the other copy goes on from there") { lowest = minOf(lowest, t.at); t.at > 151 }
        assertTrue("never from the start ($lowest)", lowest >= 149)
        assertTrue(t.at < 160)
    }

    @Test fun aBrokenConnectionIsNotTheEndAndTheFilmWaitsForTheInternet() {
        leftOffAt(100)
        internet.set(false)
        val s = play("breaks/long.mkv")
        until("it says there's no internet", 25) { s.status.value == PlaybackRecovery.OFFLINE_NOTE }
        val brokeAt = s.at
        assertTrue("$brokeAt", brokeAt in 100.0..125.0)
        assertSame("still open", s, DesktopPlayer.session.value)
        assertTrue(s.isBuffering.value)
        troubled.set(false); internet.set(true)
        until("it goes on by itself") { s.at > brokeAt + 1 }
        assertTrue("from where it was (${s.at})", s.at < brokeAt + 10)
        assertEquals("breaks/long.mkv", s.req.stream?.name)
        assertNull(s.error.value)
    }

    @Test fun aFilmInPieces() {
        val s = play("video/pieces.m3u8")
        until("it plays") { s.state() == State.PLAYING && s.at > 0.5 }
        assertEquals(200_000.0, s.durationMs.longValue.toDouble(), 2_000.0)
        s.seekTo(100_000)
        until("it's there") { s.at in 100.5..110.0 }
        assertTrue(!s.live.value)
        s.close()
        assertTrue("${Core.history.positionFor("tt1")}", Core.history.positionFor("tt1") in 100_000..110_000)
    }

    @Test fun aLiveChannel() {
        val s = play("channel", id = "channel")
        until("it plays, and it's known to be live") { s.state() == State.PLAYING && s.at > 0.5 && s.live.value }
        val began = s.at
        s.seekTo(1_000); s.seekBy(-10_000) // it's always now
        until("it goes on") { s.at > began + 10 } // (VLC says that it's eight seconds long)
        assertEquals(0, s.durationMs.longValue)
        s.pause(); until("paused") { s.state() == State.PAUSED }
        Thread.sleep(2_000); s.play()
        val then = s.at
        until("it goes on after a pause") { s.at > then + 2 }
        assertNull(s.error.value)
        System.getenv("KS_SHOTS")?.let { dir ->
            val scene = ImageComposeScene(1000, 560, Density(1f)) { KinostashTheme { PlayerOverlay(s) {} } }
            val from = System.nanoTime(); var picture = scene.render(0)
            repeat(20) { Thread.sleep(20); picture = scene.render(System.nanoTime() - from) }
            File(dir).mkdirs(); File(dir, "live.png").writeBytes(picture.encodeToData()!!.bytes); scene.close()
        }
        s.close()
        assertTrue("nothing to come back to", Core.history.entries.value.none { it.videoId == "channel" })
    }

    @Test fun aBreakRightAtTheStartIsPickedUpAgain() {
        val s = play("hiccup/long.mkv")
        until("it plays on", 30) { s.at > 6 || s.error.value != null }
        assertNull(s.error.value)
        assertEquals("opened again once", 2, opened.get())
    }

    @Test fun aFileThatStopsHalfwaySaysSo() {
        leftOffAt(100)
        val s = play("breaks/long.mkv")
        until("it's explained", 40) { s.error.value != null }
        assertSame("not closed as if it was over", s, DesktopPlayer.session.value)
        assertTrue("${s.at}", s.at in 100.0..125.0)
        assertTrue(Core.history.positionFor("tt1") >= 100_000)
    }

    /** From a certain place on a download is nothing but rubbish: that isn't the end of the film, and no next episode is due. It's put right, and goes on by itself. */
    @Test fun aDownloadThatBreaksOff() {
        val whole = File(videos, "long.mkv").readBytes(); val at = whole.size / 5 // (a minute into it)
        val f = File(Core.platform.filesDir, "breaks.mkv").apply { writeBytes(whole.copyOf(at) + ByteArray(whole.size - at).also(java.util.Random(1)::nextBytes)) }
        putRightFirst(f, whole, leftOff = 50, says = 50.0..66.0)
    }

    /** As good as all of it is gone. VLC doesn't say so: its clock runs, and there's never a picture. (And it isn't the graphics card's fault.) */
    @Test fun aDownloadThatsAsGoodAsGone() {
        val whole = File(videos, "big.mp4").readBytes(); val f = File(Core.platform.filesDir, "gone.mp4").apply { writeBytes(whole.copyOf(whole.size / 10) + ByteArray(whole.size - whole.size / 10)) }
        val was = SILENT_S; SILENT_S = 4
        try { putRightFirst(f, whole, leftOff = 100, says = 99.0..101.0); assertFalse(DesktopPlayer.inSoftware) } finally { SILENT_S = was; DesktopPlayer.inSoftware = false }
    }

    private fun putRightFirst(f: File, whole: ByteArray, leftOff: Int, says: ClosedFloatingPointRange<Double>) {
        val hash = "ab".repeat(20)
        OfflineDownloads.store.add(DownloadItem("breaks", "Film", "", null, "movie", "tt1", "tt1", "http://127.0.0.1:11470/$hash/0", hash, 0, f.name, status = DownloadStatus.COMPLETED, filePath = f.path, bytesDone = whole.size.toLong(), bytesTotal = whole.size.toLong()))
        try {
            leftOffAt(leftOff); val s = PlayerSession(PlayRequest(null, "Film", "movie", "tt1", "tt1", "Film", null, null, filePath = f.path, downloadId = "breaks")); session = s; DesktopPlayer.session.value = s
            until("it says so", 40) { s.error.value != null }
            assertEquals("This download is damaged", s.error.value); assertSame("it isn't over", s, DesktopPlayer.session.value); assertTrue("${s.at}", s.at in says)
            assertTrue("it's to be repaired", OfflineDownloads.store.get("breaks")!!.repair)
            f.delete(); f.writeBytes(whole); OfflineDownloads.store.update("breaks") { it.copy(repair = false, damaged = app.kinostash.android.downloads.DownloadRepairs.AS_SHARED) }
            until("it goes on by itself", 20) { s.error.value == null && s.isPlaying.value && s.frame.value != null && s.at > says.endInclusive + 2 }
        } finally { session?.close(); OfflineDownloads.store.remove("breaks") }
    }

    /**
     * At the end of a film VLC is told to stop, on a thread of vlcj's own, which waits there until everyone has heard of the
     * end. Asking VLC something from in there (where are we?) had the two wait for each other for good, and with them
     * everyone else who asked: the window froze, now and then, at the end of an episode.
     */
    @Test fun theEndNeverLocksUp() {
        // The film's own end, after which it closes; and a connection that breaks off halfway, for good.
        for ((path, from) in listOf("video/long.mkv" to 200, "breaks/long.mkv" to 100)) {
            leftOffAt(from)
            val s = play(path)
            until("it plays") { s.isPlaying.value && s.at > from }
            s.mp!!.stopComesFirst()
            if (from == 200) s.seekTo(298_000)
            val over = runCatching { until("$path is over", 40) { if (from == 200) DesktopPlayer.session.value == null else s.error.value != null } }
            val closing = kotlin.concurrent.thread(isDaemon = true) { s.close() }.apply { join(5_000) }
            if (closing.isAlive) session = null // (closing it once more would hang here for good)
            assertFalse("the window hangs after the end of $path", closing.isAlive)
            over.getOrThrow()
            if (from == 200) assertTrue("it's watched", Core.history.isWatched("tt1")) else assertTrue(Core.history.positionFor("tt1") in 100_000..125_000)
        }
    }

    /** The stop is there long before the app hears of the end. (Usually it's a matter of microseconds.) */
    private fun uk.co.caprica.vlcj.player.base.MediaPlayer.stopComesFirst() {
        fun of(o: Any, name: String): Any = generateSequence<Class<*>>(o.javaClass) { it.superclass }.firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }.get(o)
        @Suppress("UNCHECKED_CAST")
        val all = of(of(events(), "eventManager"), "eventListenerList") as MutableList<uk.co.caprica.vlcj.player.base.MediaPlayerEventListener>
        all.add(all.lastIndex, object : uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter() {
            override fun finished(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer) = Thread.sleep(500)
        })
    }

    @Test fun pausedStaysPausedUnlessYouPickTheCopy() {
        leftOffAt(100)
        val s = play("slow/long.mkv")
        s.pause() // while it's still loading
        until("open, and paused") { s.state() == State.PAUSED }
        assertEquals(100.0, s.at, 0.0)
        assertTrue(s.durationMs.longValue > 290_000)
        s.switchSource(copy("video/long.mkv"), byHand = false) // as when a copy is replaced by itself
        until("the other copy, paused too") { s.req.stream?.name == "video/long.mkv" && s.state() == State.PAUSED && !s.isPlaying.value }
        repeat(10) { assertEquals(100.0, s.at, 0.0); assertTrue(!s.isPlaying.value); Thread.sleep(50) }
        s.play()
        until("it plays from there") { s.at > 101 }
        assertTrue(s.at < 110)
        s.pause()
        until("paused") { s.state() == State.PAUSED }
        val at = s.at
        s.switchSource(copy("slow/long.mkv"))
        until("one you picked plays") { s.req.stream?.name == "slow/long.mkv" && s.at > at + 1 }
        assertTrue(s.wantsPlay)
    }

    @Test fun yourVolumeCountsFromTheStartAndIsKept() {
        fun PlayerSession.real() = mp?.audio()?.volume()
        fun PlayerSession.silent() = mp?.audio()?.isMute
        val s = play("video/long.mkv")
        until("sound") { s.real() == 100 && s.silent() == false }
        s.setVolume(55); s.toggleMute()
        val next = play("video/long.mkv", before = s).also { s.close() } // the next episode
        until("as loud, and as silent") { next.real() == 55 && next.silent() == true }
        assertTrue(next.muted.value)
        next.close()
        val later = play("video/long.mkv") // another film
        until("as loud, but not silent") { later.real() == 55 && later.silent() == false }
        later.setVolume(0)
        assertEquals("silence isn't kept", 55, Core.settings.playerVolume)
    }

    @Test fun keysOnTheKeyboardOrAHeadset() {
        Core.settings.seekStepSec = 10
        leftOffAt(100)
        val s = play("video/long.mkv")
        until("playing") { s.at > 100.5 }
        s.pressed(MediaKeys.Key.PLAY_PAUSE)
        until("paused") { s.state() == State.PAUSED }
        val at = s.at
        s.pressed(MediaKeys.Key.NEXT)
        until("ten seconds on") { s.at in at + 8..at + 12 }
        s.pressed(MediaKeys.Key.PREVIOUS); s.pressed(MediaKeys.Key.PREVIOUS)
        until("twenty back") { s.at in at - 12..at - 8 }
        s.pressed(MediaKeys.Key.PLAY_PAUSE)
        until("playing again") { s.state() == State.PLAYING }
        s.pressed(MediaKeys.Key.STOP)
        until("paused by Stop") { s.state() == State.PAUSED }
        assertTrue(!s.wantsPlay)
        Thread.sleep(500)
        assertTrue("paused with a key: the key plays it again", MediaKeys.wanted)
        s.pressed(MediaKeys.Key.PLAY_PAUSE)
        until("playing again") { s.state() == State.PLAYING }
        s.pause()
        until("paused by hand: the keys go back to the other apps") { !MediaKeys.wanted }
    }

    /** In a watch party: what you do is said, what a friend does is done here too, and nothing else is said. */
    @Test fun watchingTogether() {
        val line = app.kinostash.android.FakeLine { System.currentTimeMillis() }; app.kinostash.android.groups.WatchParties.line = line
        try {
            line.begin("p", "me", 0)
            val s = PlayerSession(PlayRequest(copy("video/long.mkv"), "Film", "movie", "tt1", "tt1", "Film", null, null, party = app.kinostash.android.groups.PartyRef("g", "p", true)))
            session = s; DesktopPlayer.session.value = s
            fun apart() = kotlin.math.abs(s.at * 1000 - line.party!!.expectedAt(line.relayNow()))
            until("it plays with the others") { s.isPlaying.value && s.at > 0.5 && apart() < 2_000 }
            s.seekTo(60_000); until("your jump is said") { line.said.any { !it.auto && it.positionMs in 59_000..64_000 } }
            until("it's there") { s.at > 59 && s.isPlaying.value }
            val mine = line.said.count { !it.auto }
            line.friend(to = 150_000); until("a friend's jump") { s.at > 149 && apart() < 2_000 }
            line.friend(playing = false); until("a friend's pause") { !s.isPlaying.value }
            Thread.sleep(2_500); assertTrue("paused at ${s.at}", s.at in 149.0..156.0)
            line.friend(playing = true); until("a friend's play") { s.isPlaying.value }
            Thread.sleep(3_000)
            assertEquals("said ${line.said.map { "${it.positionMs}${if (it.auto) " by itself" else ""}" }}", mine, line.said.count { !it.auto })
            assertTrue("${apart()} ms apart", apart() < 2_000)
        } finally { app.kinostash.android.groups.WatchParties.line = null; app.kinostash.android.groups.WatchParties.current = null; app.kinostash.android.groups.WatchParties.currentGroup = null }
    }

    /** The keys stay with the player in front, from one episode to the next. */
    @Test fun theNextEpisodeIsInFrontToo() {
        val first = play("video/long.mkv")
        val shown = androidx.compose.runtime.mutableStateOf(first)
        val scene = ImageComposeScene(900, 500, Density(1f)) { KinostashTheme { PlayerOverlay(shown.value) {} } }
        fun frames() = repeat(10) { scene.render(System.nanoTime()); Thread.sleep(20) }
        try {
            frames(); assertTrue(first.inFront)
            val next = play("video/long.mkv", before = first, id = "tt2").also { first.close() }
            shown.value = next; frames()
            assertTrue(next.inFront && !first.inFront)
        } finally { scene.close() }
    }

    @Test fun clicksAndTheShapeOfThePicture() {
        val s = play("video/long.mkv")
        until("a picture") { s.frame.value != null }
        val scene = ImageComposeScene(900, 500, Density(1f)) { KinostashTheme { PlayerOverlay(s) {} } }
        val began = System.nanoTime()
        fun frames(ms: Int) = repeat(ms / 20) { scene.render(System.nanoTime() - began); Thread.sleep(20) }
        fun click(x: Float, y: Float) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(x, y), button = PointerButton.Primary, buttons = PointerButtons(isPrimaryPressed = true)); frames(40)
            scene.sendPointerEvent(PointerEventType.Release, Offset(x, y), button = PointerButton.Primary); frames(40)
        }
        try {
            frames(200)
            click(450f, 120f); frames(500)
            assertTrue("a click pauses", !s.wantsPlay)
            click(450f, 120f); frames(500)
            assertTrue("another plays", s.wantsPlay)
            click(450f, 120f); click(450f, 120f); frames(500)
            assertTrue("a double click goes full screen", DesktopPlayer.fullscreen.value)
            assertTrue("and the film plays on", s.wantsPlay)
        } finally { DesktopPlayer.fullscreen.value = false; scene.close() }
        assertEquals(Fit.FIT, s.fit.value)
        s.nextFit()
        s.close()
        assertEquals("the same show again", Fit.ZOOM, play("video/long.mkv").also { it.close() }.fit.value)
        assertEquals("another one", Fit.FIT, play("video/long.mkv", id = "tt2").fit.value)
    }

    /** The mouse over the seek bar shows what's there; a click goes there. (With our decoders, where KS_DECODERS says they are.) */
    @Test fun whatsAtThePlaceUnderTheMouse() {
        val lib = System.getenv("KS_DECODERS"); assumeTrue(lib != null); System.setProperty("kinostash.decoders", lib!!)
        val s = play("video/long.mkv")
        until("a picture") { s.frame.value != null }
        val scene = ImageComposeScene(1200, 700, Density(1f)) { KinostashTheme { PlayerOverlay(s) {} } }
        val began = System.nanoTime()
        fun frames(ms: Int) = repeat(ms / 20) { scene.render(System.nanoTime() - began); Thread.sleep(20) }
        fun mouse(x: Float, y: Float) { scene.sendPointerEvent(PointerEventType.Move, Offset(x, y)); frames(40) }
        fun picture(name: String) = scene.render(System.nanoTime() - began).encodeToData()!!.bytes.let { File(System.getProperty("java.io.tmpdir"), "ks-$name.png").writeBytes(it) }
        try {
            frames(300)
            for (x in listOf(300f, 420f, 600f)) mouse(x, 662f)
            until("the picture there") { frames(20); s.glances.now.value != null }
            val first = s.glances.now.value!!.ms
            assertTrue("in the middle of it: $first", first in 100_000..200_000)
            frames(200); picture("glance")
            mouse(700f, 662f); until("another place, another picture") { frames(20); s.glances.now.value?.ms?.let { it > first } == true }
            assertTrue("the film stays where it is", s.at < 30)
            // Away from the bar.
            mouse(700f, 300f); until("gone") { frames(20); s.glances.now.value == null }
            // Dragging along it.
            scene.sendPointerEvent(PointerEventType.Move, Offset(300f, 662f)); frames(40)
            scene.sendPointerEvent(PointerEventType.Press, Offset(300f, 662f), button = PointerButton.Primary, buttons = PointerButtons(isPrimaryPressed = true)); frames(40)
            for (x in 310..900 step 10) scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), 662f), buttons = PointerButtons(isPrimaryPressed = true)).also { frames(20) }
            until("what's there") { frames(20); (s.glances.now.value?.ms ?: 0) > 200_000 }
            picture("glance-drag")
            scene.sendPointerEvent(PointerEventType.Release, Offset(900f, 662f), button = PointerButton.Primary); frames(100)
            until("the film goes there") { frames(20); s.at > 200 }
        } finally { scene.close() }
    }

    private fun HttpExchange.reply(text: String) {
        val b = text.toByteArray(); responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(200, b.size.toLong()); responseBody.use { it.write(b) }
    }

    private fun HttpExchange.from() = requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0

    private fun HttpExchange.file(f: File) = runCatching {
        val size = f.length()
        val from = from()
        responseHeaders.add("Accept-Ranges", "bytes"); responseHeaders.add("Content-Type", "video/x-matroska")
        if (requestHeaders.containsKey("Range")) responseHeaders.add("Content-Range", "bytes $from-${size - 1}/$size")
        sendResponseHeaders(if (requestHeaders.containsKey("Range")) 206 else 200, size - from)
        responseBody.use { o -> f.inputStream().use { i -> i.skipNBytes(from); i.copyTo(o) } }
    }

    /** A film in pieces: [goesOn] is asked before each, by where the request started and where the piece is (0 to 1); false breaks the connection off. */
    private fun HttpExchange.film(answersFirst: Boolean = false, goesOn: (Double, Double) -> Boolean) = runCatching {
        val f = File(videos, requestURI.path.substringAfterLast('/')); val size = f.length()
        val from = from()
        fun ok(at: Long) = goesOn(from.toDouble() / size, at.toDouble() / size)
        if (!answersFirst && !ok(from)) return@runCatching
        responseHeaders.add("Accept-Ranges", "bytes"); responseHeaders.add("Content-Range", "bytes $from-${size - 1}/$size")
        sendResponseHeaders(206, size - from)
        f.inputStream().use { i ->
            i.skipNBytes(from); var at = from; val b = ByteArray(8_192)
            while (ok(at)) { val n = i.read(b); if (n < 0) break; responseBody.write(b, 0, n); at += n }
        }
    }.also { runCatching { close() } }

    private companion object {
        val NOBODY = "aa".repeat(20); val EVERYBODY = "bb".repeat(20)
        /** Of the five-minute film: what doesn't come through while it's troubled (its index at the end does). */
        val MIDDLE = 0.36..0.98

        val videos: File by lazy { passing("ks-videos") }

        /** A minute of test picture with English and Japanese audio, and Spanish (on by default) and English subtitles. */
        fun makeVideos() {
            if (File(videos, "big.mp4").exists() && File(videos, "unnamed.mkv").exists()) return
            File(videos, "es.srt").writeText("1\n00:00:00,000 --> 00:01:00,000\nPROPIO\n"); File(videos, "en.srt").writeText("1\n00:00:00,000 --> 00:01:00,000\nOWN\n")
            fun ffmpeg(args: String) = check(ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y") + args.split(' ')).directory(videos).inheritIO().start().waitFor() == 0)
            ffmpeg("-f lavfi -i testsrc=s=320x180:r=10:d=60 -f lavfi -i sine=440:d=60 -f lavfi -i sine=880:d=60 -i es.srt -i en.srt -map 0:v -map 1:a -map 2:a -map 3 -map 4 " +
                "-c:v libx264 -preset ultrafast -g 10 -c:a aac -b:a 48k -c:s srt -metadata:s:a:0 language=eng -metadata:s:a:1 language=jpn " +
                "-metadata:s:s:0 language=spa -metadata:s:s:1 language=eng -disposition:s:0 default -disposition:s:1 0 both.mkv")
            ffmpeg("-i both.mkv -map 0:v -map 0:a -map 0:s:0 -c copy -disposition:s:0 default spanish.mkv")
            ffmpeg("-i both.mkv -map 0:v -map 0:a -c copy nosubs.mkv")
            ffmpeg("-i both.mkv -map 0:v -map 0:a:1 -map 0:s:1 -c copy -metadata:s:s:0 language=und -disposition:s:0 0 unnamed.mkv"); ffmpeg("-i both.mkv -map 0:v -map 0:a:1 -c copy japanese.mkv")
            ffmpeg("-f lavfi -i testsrc=s=160x90:r=10:d=200 -f lavfi -i sine=440:d=200 -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -sc_threshold 0 -c:a aac -b:a 48k " +
                "-f hls -hls_time 2 -hls_playlist_type vod -hls_segment_filename part%d.ts pieces.m3u8")
            // About a megabyte for every 8 seconds, like a small film.
            ffmpeg("-f lavfi -i testsrc2=s=640x360:r=24:d=300 -f lavfi -i sine=440:d=300 -c:v libx264 -preset ultrafast -b:v 1M -minrate 1M -maxrate 1M -bufsize 1M -x264-params nal-hrd=cbr -g 96 -c:a aac -b:a 48k big.mkv")
            ffmpeg("-i big.mkv -c copy -movflags +faststart big.mp4")
            ffmpeg("-f lavfi -i testsrc=s=160x90:r=5:d=300 -f lavfi -i sine=440:d=300 -c:v libx264 -preset ultrafast -g 5 -c:a aac -b:a 48k long.mkv")
            for (n in listOf("dark", "dark2")) ffmpeg("-f lavfi -i color=c=0x101010:s=320x180:r=10:d=60 -f lavfi -i sine=440:d=60 -c:v libx264 -preset ultrafast -g 10 -c:a aac -b:a 48k $n.mkv")
            File(videos, "font.ttf").writeBytes(ByteArray(5_000_000).also { java.util.Random(1).nextBytes(it) })
            ffmpeg("-i long.mkv -t 30 -c copy -attach font.ttf -metadata:s:t mimetype=application/x-truetype-font fonts.mkv")
        }
    }
}

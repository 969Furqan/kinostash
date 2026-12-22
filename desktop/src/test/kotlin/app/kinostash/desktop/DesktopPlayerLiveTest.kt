package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.TrackMemory
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * The Windows player with the real VLC engine and real files: which subtitles and audio come on, and
 * what carries over to another copy. Skipped where VLC or ffmpeg isn't installed.
 */
class DesktopPlayerLiveTest {
    private lateinit var server: HttpServer
    private var session: PlayerSession? = null
    /** Like a torrent that needs a few seconds for its first piece. */
    private val slowStart = java.util.concurrent.atomic.AtomicBoolean(true)
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before fun setUp() {
        assumeTrue(runCatching { NativeDiscovery().discover() }.getOrDefault(false) && File("/usr/bin/ffmpeg").exists())
        makeVideos()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            createContext("/manifest.json") { it.reply("""{"id":"test.subs","name":"Subs","version":"1","resources":["subtitles"],"types":["movie"],"catalogs":[]}""") }
            createContext("/subtitles/") { it.reply("""{"subtitles":[{"id":"1","url":"$base/broken.srt","lang":"eng"},{"id":"2","url":"$base/en.srt","lang":"eng"},{"id":"3","url":"$base/fr.srt","lang":"fre"}]}""") }
            createContext("/broken.srt") { it.reply("<html>Busy</html>") }
            createContext("/en.srt") { it.reply("1\n00:00:00,000 --> 00:01:00,000\nADDON ENGLISH\n") }
            createContext("/fr.srt") { it.reply("1\n00:00:00,000 --> 00:01:00,000\nADDON FRENCH\n") }
            createContext("/video/") { it.file(File(videos, it.requestURI.path.substringAfterLast('/'))) }
            createContext("/slow/") { if (slowStart.getAndSet(false)) Thread.sleep(3_500); it.file(File(videos, it.requestURI.path.substringAfterLast('/'))) }
            start()
        }
        Core.init(TestPlatform("live"))
        OfflineDownloads.init()
        runBlocking { Core.addons.install("$base/manifest.json") }
        Core.settings.subtitleLanguage = "en"
    }

    @After fun tearDown() {
        session?.close()
        if (::server.isInitialized) server.stop(0)
    }

    private fun play(path: String): PlayerSession {
        val s = PlayerSession(PlayRequest(copy(path), "Film", "movie", "tt1", "tt1", "Film", null, null))
        session = s
        return s
    }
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

    @Test fun aSlowStartStillGetsYourAudioLanguage() {
        TrackMemory.rememberAudio("tt1", "jpn")
        val s = play("slow/nosubs.mkv")
        until("Japanese audio") { "Japanese" in s.audio() }
    }

    private fun HttpExchange.reply(text: String) {
        val b = text.toByteArray(); responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(200, b.size.toLong()); responseBody.use { it.write(b) }
    }

    private fun HttpExchange.file(f: File) = runCatching {
        val size = f.length()
        val from = requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0
        responseHeaders.add("Accept-Ranges", "bytes"); responseHeaders.add("Content-Type", "video/x-matroska")
        if (requestHeaders.containsKey("Range")) responseHeaders.add("Content-Range", "bytes $from-${size - 1}/$size")
        sendResponseHeaders(if (requestHeaders.containsKey("Range")) 206 else 200, size - from)
        responseBody.use { o -> f.inputStream().use { i -> i.skipNBytes(from); i.copyTo(o) } }
    }

    private companion object {
        val videos: File by lazy { java.nio.file.Files.createTempDirectory("ks-videos").toFile() }

        /** A minute of test picture with English and Japanese audio, and Spanish (on by default) and English subtitles. */
        fun makeVideos() {
            if (File(videos, "nosubs.mkv").exists()) return
            File(videos, "es.srt").writeText("1\n00:00:00,000 --> 00:01:00,000\nPROPIO\n"); File(videos, "en.srt").writeText("1\n00:00:00,000 --> 00:01:00,000\nOWN\n")
            fun ffmpeg(args: String) = check(ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y") + args.split(' ')).directory(videos).inheritIO().start().waitFor() == 0)
            ffmpeg("-f lavfi -i testsrc=s=320x180:r=10:d=60 -f lavfi -i sine=440:d=60 -f lavfi -i sine=880:d=60 -i es.srt -i en.srt -map 0:v -map 1:a -map 2:a -map 3 -map 4 " +
                "-c:v libx264 -preset ultrafast -g 10 -c:a aac -b:a 48k -c:s srt -metadata:s:a:0 language=eng -metadata:s:a:1 language=jpn " +
                "-metadata:s:s:0 language=spa -metadata:s:s:1 language=eng -disposition:s:0 default -disposition:s:1 0 both.mkv")
            ffmpeg("-i both.mkv -map 0:v -map 0:a -map 0:s:0 -c copy -disposition:s:0 default spanish.mkv")
            ffmpeg("-i both.mkv -map 0:v -map 0:a -c copy nosubs.mkv")
        }
    }
}

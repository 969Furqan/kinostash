package app.kinostash.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.ui.KinostashTheme
import org.junit.Assume.assumeTrue
import org.junit.Test
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.io.File
import javax.swing.SwingUtilities

/** Opt-in (KS_COST=a film's file, on Linux): what each thread uses while a film plays and while it's paused. */
class PlayerCostCheck {
    private fun threads(): Map<String, Double> {
        val by = HashMap<String, Double>()
        File("/proc/self/task").listFiles().orEmpty().forEach { t ->
            runCatching {
                val f = File(t, "stat").readText(); val name = f.substringAfter('(').substringBeforeLast(')'); val n = f.substringAfterLast(") ").split(' ')
                by.merge(name.replace(Regex("[-_ #]*\\d+$"), ""), (n[11].toLong() + n[12].toLong()) * 10.0, Double::plus)
            }
        }
        return by
    }

    @Test fun cost() {
        val film = File(System.getenv("KS_COST") ?: ""); assumeTrue(film.isFile && NativeDiscovery().discover())
        Core.init(TestPlatform("cost")); OfflineDownloads.init()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it, "server").apply { isDaemon = true } }
            createContext("/film.mkv") { x ->
                val from = x.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()
                if (from != null) x.responseHeaders.add("Content-Range", "bytes $from-${film.length() - 1}/${film.length()}")
                x.responseHeaders.add("Accept-Ranges", "bytes"); x.sendResponseHeaders(if (from != null) 206 else 200, film.length() - (from ?: 0))
                runCatching { java.io.RandomAccessFile(film, "r").use { f -> f.seek(from ?: 0); val b = ByteArray(1 shl 18); while (true) { val n = f.read(b); if (n < 0) break; x.responseBody.write(b, 0, n) } } }
                x.close()
            }
            start()
        }
        val s = PlayerSession(PlayRequest(StreamItem("Test", "Film 1080p", "", null, null, "http://127.0.0.1:${server.address.port}/film.mkv", emptyList(), "film.mkv"), "Film", "movie", "tt1", "tt1", "Film", null, null))
        DesktopPlayer.session.value = s
        lateinit var scene: ImageComposeScene; var drawn = 0
        SwingUtilities.invokeAndWait { scene = ImageComposeScene(1280, 720, Density(1f), kotlinx.coroutines.Dispatchers.Unconfined) { KinostashTheme { app.kinostash.desktop.PlayerOverlay(s) {} } } }
        // Like the window: a frame only when there's something new to draw.
        val screen = kotlin.concurrent.thread(isDaemon = true, name = "screen") { var t = 0L; while (true) { SwingUtilities.invokeAndWait { if (scene.hasInvalidations()) { scene.render(t); drawn++ } }; t += 16_000_000; Thread.sleep(16) } }
        fun measure(what: String, seconds: Int = 8) {
            val a = threads(); val v = s.frameVersion.intValue; val d = drawn; val from = System.nanoTime(); Thread.sleep(seconds * 1000L)
            val ms = (System.nanoTime() - from) / 1e6; val b = threads()
            val use = b.mapValues { (k, x) -> (x - (a[k] ?: 0.0)) / ms * 100 }.filter { it.value >= 0.4 }.entries.sortedByDescending { it.value }
            println("RESULT %s: %.0f%% of a core; %.1f frames a second from the player, %.1f drawn; %s".format(what, use.sumOf { it.value }, (s.frameVersion.intValue - v) / ms * 1000, (drawn - d) / ms * 1000, use.take(12).joinToString { "%s %.1f".format(it.key, it.value) }))
        }
        val end = System.currentTimeMillis() + 20_000; while (!(s.isPlaying.value && s.positionMs.longValue > 3000)) { check(System.currentTimeMillis() < end) { "It doesn't play" }; Thread.sleep(50) }
        Thread.sleep(4000)
        measure("playing"); s.pause(); Thread.sleep(3000); measure("paused"); s.play(); Thread.sleep(2000); measure("playing again")
        s.close(); server.stop(0)
    }
}

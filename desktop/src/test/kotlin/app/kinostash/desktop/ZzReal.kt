package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Unfinished
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** (Only for a while, on GitHub's machines:) a real torrent, Big Buck Bunny, is downloaded again and again, with somebody watching it or not. When it stands still, everything about it is written down. */
class ZzReal {
    private val hash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"; private val trackers = listOf("udp://tracker.opentrackr.org:1337/announce"); private val size = 276134947L

    private fun read(at: String, from: Long, n: Long, rate: Double) = runCatching {
        val c = URL(at).openConnection() as HttpURLConnection; c.setRequestProperty("Range", "bytes=$from-"); c.readTimeout = 300_000; val i = c.inputStream; val b = ByteArray(64 * 1024); var got = 0L; val t0 = System.nanoTime()
        while (got < n && !Thread.interrupted()) { val r = i.read(b); if (r < 0) break; got += r; val ahead = got / rate / 1048576 * 1e9 - (System.nanoTime() - t0); if (ahead > 0) Thread.sleep((ahead / 1e6).toLong()) }
        c.disconnect()
    }

    @Test fun again() {
        assumeTrue(System.getenv("GITHUB_ACTIONS") != null)
        val end = System.nanoTime() + 13 * 60 * 1_000_000_000L; val r = kotlin.random.Random(System.nanoTime()); var n = 0; var stuck = 0; DesktopDownloader.summary.value
        val platform = TestPlatform("real"); Core.init(platform); OfflineDownloads.init(); platform.prefs("stremio_server_updates").edit().putLong("last_check", System.currentTimeMillis()).commit()
        val folder = File(platform.filesDir, "stremio-server")
        while (System.nanoTime() < end) {
            n++; File(folder, "stremio-cache").deleteRecursively(); val server = DesktopServer(folder); Core.server = server
            runBlocking { Core.server.look(hash, trackers, 60_000) }; if (r.nextBoolean()) { Core.server.prewarm(hash, trackers, true, size); Thread.sleep(r.nextLong(4_000)) }
            val d = OfflineDownloads.enqueue(StreamItem("Test", "Big Buck Bunny", "", hash, 1, null, trackers, "Big Buck Bunny.mp4"), DownloadMeta("Film", null, "movie", "tt$n", "tt$n", "Film"))!!; DesktopDownloader.ensureRunning()
            fun now() = OfflineDownloads.store.get(d.id)!!
            val t = System.nanoTime(); fun s(): Double = (System.nanoTime() - t) / 1e9
            val share = r.nextDouble(0.05, 0.6); val watches = r.nextInt(4) > 0; while (now().bytesDone < share * size && s() < 60) Thread.sleep(20)
            val me = Any(); val began = s(); val readers = ArrayList<Thread>()
            val item = if (watches) Unfinished.of(PlayRequest(null, "Film", "movie", "tt$n", "tt$n", "Film", null, null, downloadId = d.id)) else null
            if (item != null) { Unfinished.watch(me, item); OfflineDownloads.setStreaming(me, true); val u = Unfinished.address(item); readers += thread { read(u, 0, 400_000, 100.0); read(u, size - 300_000, 300_000, 100.0); read(u, 0, size, 0.5) } }
            var last = now().bytesDone; var lastAt = s(); var longest = 0.0
            while (now().status != DownloadStatus.COMPLETED && s() - lastAt < 45) { val b = now().bytesDone; if (b != last) { longest = maxOf(longest, s() - lastAt); last = b; lastAt = s() }; Thread.sleep(50) }
            val ok = now().status == DownloadStatus.COMPLETED; if (!ok) stuck++
            println("RESULT ${if (ok) "done" else "STUCK"} #$n: ${if (item != null) "watched from ${(share * 100).toInt()}%" else "not watched"} after ${"%.1f".format(began)} s, ${now().bytesDone * 100 / size}% after ${"%.1f".format(s())} s, longest pause ${"%.1f".format(longest)} s; ${now().status} ${now().error} ${now().peers} peers")
            if (!ok) {
                Unfinished.incoming(d.id)?.seg?.ranges?.filter { !it.complete }?.forEach { println("RESULT   missing ${it.next shr 10}..${it.end shr 10} KB of ${size shr 10}, taken ${it.taken}, had ${it.done shr 10}") }; println("RESULT   front at ${Unfinished.front(d.id)?.at?.shr(10)} KB, waited ${Unfinished.front(d.id)?.waited}")
                println("RESULT   stats " + runCatching { URL("${ServerUrls.base}/$hash/stats.json").readText().replace(Regex("\"sources\".*?\\]"), "").take(2500) }.getOrElse { "$it" })
                println("RESULT   cache " + File(folder, "stremio-cache").walk().filter { it.isFile }.joinToString { "${it.relativeTo(folder)} ${it.length() shr 10}" }.take(400))
                println("RESULT   log " + File(folder, "server.log").readLines().takeLast(40).joinToString(" / ") { it.replace(hash, "HASH").replace(Regex("[?&]tr=\\S*"), "").take(130) })
                val w = s(); var said = 0.0; while (now().status != DownloadStatus.COMPLETED && s() - w < 150) { Thread.sleep(200); if (s() - said > 30) { said = s(); println("RESULT   ${"%.0f".format(s())} s: ${now().status} ${now().bytesDone * 1000 / size} per mille ${now().error}") } }; println("RESULT   and then: ${now().status} after ${"%.0f".format(s() - w)} s more")
            }
            readers.forEach { it.interrupt() }; if (item != null) { Unfinished.watch(me, null); OfflineDownloads.setStreaming(me, false) }
            runBlocking { DesktopDownloader.standDown() }; OfflineDownloads.delete(d.id); server.stop(); Thread.sleep(1_000)
        }
        println("RESULT $n times, stuck $stuck")
    }
}

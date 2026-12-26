package app.kinostash.desktop
import app.kinostash.android.Core
import app.kinostash.android.downloads.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
/** On a real Windows: what the streaming server says about an old download's torrent. (Big Buck Bunny, free for everybody.) */
class ZzWinOld {
    private val hash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"; private val trackers = listOf("udp://tracker.opentrackr.org:1337/announce")
    @Test fun sessions() {
        DesktopDownloader.summary.value
        val platform = TestPlatform("winold"); Core.init(platform); OfflineDownloads.init(); val folder = File(platform.filesDir, "stremio-server")
        println("RESULT ${System.getProperty("os.name")}, ${platform.filesDir}, ${folder.apply { mkdirs() }.usableSpace shr 30} GB free")
        val f = File(OfflineDownloads.itemDir("old"), "Big Buck Bunny.mp4").apply { parentFile.mkdirs() }; RandomAccessFile(f, "rw").use { it.setLength(276_134_947) }
        OfflineDownloads.store.add(DownloadItem("old", "Film", "", null, "movie", "tt2", "tt2", "http://127.0.0.1:11470/$hash/1", hash, 1, "Big Buck Bunny.mp4", trackers = trackers, status = DownloadStatus.COMPLETED, filePath = f.path, bytesDone = f.length(), bytesTotal = f.length()))
        fun now() = OfflineDownloads.store.get("old")!!
        fun tree(): String { val at = File(folder, "stremio-cache"); return at.walk().filter { it != at }.joinToString { "${it.relativeTo(at)}${if (it.isDirectory) "/" else " " + it.length()}" }.ifEmpty { "nothing" } + "; torrentFile ${Core.server.torrentFile(hash)}, checksums ${Core.server.torrentFile(hash)?.let(Checksums::read)?.count}" }
        for (n in 1..3) {
            File(f.parentFile, "checksums").delete(); OfflineDownloads.store.update("old") { it.copy(damaged = 0, repair = false, error = null) }
            val server = DesktopServer(folder); Core.server = server; println("RESULT == session $n: ${tree()}")
            if (n != 3) { val t = System.nanoTime(); val i = runBlocking { server.look(hash, trackers, 60_000) }; println("RESULT   looked: ${i?.files} after ${(System.nanoTime() - t) / 1_000_000} ms; ${tree()}"); runBlocking { delay(3_000) } }
            val t = System.nanoTime(); OfflineDownloads.foundDamage("old"); DesktopDownloader.ensureRunning(); var last = -1L; var seen = ""
            while (now().repair && (System.nanoTime() - t) / 1_000_000_000L <= 25L) {
                Thread.sleep(50); val s = (System.nanoTime() - t) / 5_000_000_000L; val note = now().error.orEmpty().replace(Regex("\\d+"), "N")
                if (s != last || note != seen) { last = s; seen = note; println("RESULT   ${(System.nanoTime() - t) / 1_000_000} ms: ${now().error}; ${tree()}") }
            }
            println("RESULT   server: " + File(folder, "server.log").readLines().filter { "GET /$hash" !in it && "hls" !in it }.takeLast(14).joinToString(" / ") { it.replace(hash, "HASH").take(110) })
            runBlocking { DesktopDownloader.standDown() }; server.stop(); Thread.sleep(1_500); println("RESULT   after it: ${tree()}")
        }
    }
}

package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.io.File
import java.nio.file.Files

/**
 * Opt-in (KS_SWARM=a file that says what's shared: hash, tracker, size, film; KS_SERVER=server.js; KS_NODE=node; on Linux):
 * the real streaming server with a real torrent, in Kinostash's own player and downloader, with room on the disk and without.
 */
class RealTorrentCheck {
    private val said = System.getenv("KS_SWARM")?.let { JSONObject(File(it).readText()) }
    private val gb = 1L shl 30
    private var free = 100 * gb
    private lateinit var server: DesktopServer
    private lateinit var folder: File
    private val hash get() = said!!.getString("hash")
    private fun copy(size: String) = StreamItem("Test", "Film 1080p", "👤 9 💾 $size", hash, 0, null, listOf(said!!.getString("tracker")), "film.mkv")
    private fun cache() = File(folder, "stremio-cache").walkBottomUp().filter { it.isFile }.sumOf { it.length() } shr 20
    private fun until(what: String, seconds: Int = 30, ok: () -> Boolean): Long {
        val from = System.nanoTime(); while (!ok()) { check((System.nanoTime() - from) / 1_000_000_000 < seconds) { "Never: $what" }; Thread.sleep(20) }; return (System.nanoTime() - from) / 1_000_000
    }

    private fun begin(name: String) {
        assumeTrue(said != null && NativeDiscovery().discover())
        val platform = TestPlatform("swarm-$name"); Core.init(platform); OfflineDownloads.init()
        folder = File(platform.filesDir, "stremio-server"); File(folder, "bin").mkdirs()
        Files.createSymbolicLink(File(folder, "bin/server-v4.21.1.js").toPath(), File(System.getenv("KS_SERVER")).toPath())
        File(platform.filesDir, "node/v18.20.4/bin").mkdirs(); Files.createSymbolicLink(File(platform.filesDir, "node/v18.20.4/bin/node").toPath(), File(System.getenv("KS_NODE")).toPath())
        platform.prefs("stremio_server_updates").edit().putString("good", "v4.21.1").putLong("last_check", System.currentTimeMillis()).commit()
        server = DesktopServer(folder) { free }; Core.server = server
    }

    /** (Whole films: a few of them fill the disk.) */
    @org.junit.After fun clear() { if (::folder.isInitialized) { runCatching { server.stop() }; folder.parentFile.parentFile.takeIf { it.name.startsWith("ks-") }?.deleteRecursively() } }

    private fun play(size: String): PlayerSession {
        val req = PlayRequest(copy(size), "Film", "movie", "tt1", "tt1", "Film", null, null)
        Core.warmUp(req.stream) // (as pressing Play does)
        return PlayerSession(req).also { DesktopPlayer.session.value = it }
    }
    private val PlayerSession.at get() = positionMs.longValue / 1000.0
    /** It plays on from about there: how long that took. */
    private fun PlayerSession.jump(to: Int): Long { seekTo(to * 1000L); return until("it plays at $to s", 40) { at > to + 0.4 && at < to + 20 && !isBuffering.value } }

    @Test fun playing() {
        for ((what, size) in listOf("room for it" to "331 MB", "no room for it" to "95 GB")) {
            begin(what.replace(' ', '-')); free = 100 * gb
            val s = play(size); val start = until("it plays", 60) { s.isPlaying.value && s.at > 0.5 }
            val jumps = listOf(120, 200, 20, 60).map { s.jump(it) }
            Thread.sleep(4_000)
            println("RESULT $what: plays after $start ms, jumps $jumps ms, ${cache()} MB on the disk; server: ${runBlocking { java.net.URL("${app.kinostash.android.server.ServerUrls.base}/settings").readText() }.let { JSONObject(it).getJSONObject("values").getLong("cacheSize") } shr 20} MB may stay")
            if (what == "room for it") {
                free = 1 * gb // something else fills the drive
                val at = s.at; var stood = 0L; var last = s.at; var lastAt = System.nanoTime(); val end = System.nanoTime() + 25_000_000_000
                while (System.nanoTime() < end) { Thread.sleep(50); if (s.at != last) { last = s.at; lastAt = System.nanoTime() } else stood = maxOf(stood, (System.nanoTime() - lastAt) / 1_000_000) }
                println("RESULT the drive fills up: from ${at.toInt()} s to ${s.at.toInt()} s in 25 s, stood still for $stood ms at most, ${cache()} MB on the disk, error ${s.error.value}")
            }
            s.close(); DesktopPlayer.session.value = null
            runBlocking { server.films.left(hash) }; Thread.sleep(13_000); println("RESULT afterwards: ${cache()} MB on the disk")
            server.stop()
        }
    }

    /** The server's own process, as the system sees it. */
    private fun node() = File(folder, "node.pid").readText().trim()
    /** It stops in the middle of everything, and keeps its connections: nobody hears anything from it any more. */
    private fun freeze() { println("(frozen: ${node()})"); ProcessBuilder("kill", "-STOP", node()).start().waitFor() }

    @Test fun frozenWhilePlaying() {
        begin("frozen"); free = 100 * gb
        val s = play("331 MB"); until("it plays", 60) { s.isPlaying.value && s.at > 0.5 }; Thread.sleep(5_000)
        for (n in 1..2) {
            val pid = node(); val at = s.at; freeze(); val from = System.nanoTime()
            until("another one", 60) { runCatching { node() }.getOrNull().let { it != null && it != pid } }; val there = (System.nanoTime() - from) / 1_000_000
            // (It stands still where the frozen one left it, and goes on from there.)
            var last = s.at; var lastAt = System.nanoTime(); var stood = 0L; val end = System.nanoTime() + 25_000_000_000
            while (System.nanoTime() < end) { Thread.sleep(50); if (s.at != last) { last = s.at; stood = maxOf(stood, (System.nanoTime() - lastAt) / 1_000_000); lastAt = System.nanoTime() } }
            println("RESULT frozen at ${at.toInt()} s of the film: a new one after $there ms; at ${s.at.toInt()} s now, moving ${(System.nanoTime() - lastAt) / 1_000_000 < 3_000}, stood still for $stood ms more, the same copy ${s.req.stream?.infoHash == hash}, error ${s.error.value}, note ${s.status.value}")
        }
        s.close(); DesktopPlayer.session.value = null; server.stop()
    }

    @Test fun frozenWhileDownloading() {
        begin("frozen-download"); free = 1 * gb
        val d = OfflineDownloads.enqueue(copy("331 MB"), DownloadMeta("Film", null, "movie", "tt2", "tt2", "Film"))!!
        app.kinostash.android.downloads.SpeedLimit.bytesPerSec = 12L shl 20
        DesktopDownloader.ensureRunning(); fun now() = OfflineDownloads.store.get(d.id)!!
        var told = 0L
        until("a quarter", 60) { val i = now(); if (System.currentTimeMillis() - told > 2_000) { told = System.currentTimeMillis(); println("RESULT ${i.status} ${i.bytesDone shr 20} MB, ${i.speed shr 10} KB/s, ${i.peers} peers, ${i.error}") }; i.bytesDone > 80 shl 20 }; val pid = node(); val had = now().bytesDone; freeze(); val from = System.nanoTime()
        until("another one", 60) { runCatching { node() }.getOrNull().let { it != null && it != pid } }; val there = (System.nanoTime() - from) / 1_000_000
        until("it goes on", 60) { now().bytesDone > had + (20 shl 20) }; val on = (System.nanoTime() - from) / 1_000_000
        until("it's here", 200) { val i = now(); check(i.status != DownloadStatus.FAILED) { "${i.error}" }; i.status == DownloadStatus.COMPLETED }
        println("RESULT frozen at ${had shr 20} MB: a new one after $there ms, going on after $on ms; the same: ${Files.mismatch(File(now().filePath!!).toPath(), File(said!!.getString("film")).toPath()) == -1L}")
        app.kinostash.android.downloads.SpeedLimit.bytesPerSec = 0; server.stop()
    }

    private fun now(id: String) = OfflineDownloads.store.get(id)!!
    private fun same(id: String) = Files.mismatch(File(now(id).filePath!!).toPath(), File(said!!.getString("film")).toPath()) == -1L

    /** The film's opened in the middle of its download: it's played from what's there of it, and the rest comes in where it's needed. */
    @Test fun watchedWhileItsDownloaded() {
        for (room in listOf(true, false)) {
            begin("watched-$room"); free = if (room) 100 * gb else 1 * gb
            val d = OfflineDownloads.enqueue(copy("331 MB"), DownloadMeta("Film", null, "movie", "tt2", "tt2", "Film"))!!
            app.kinostash.android.downloads.SpeedLimit.bytesPerSec = 10L shl 20
            DesktopDownloader.ensureRunning(); until("some of it", 60) { now(d.id).bytesDone > 60 shl 20 }
            app.kinostash.android.downloads.SpeedLimit.bytesPerSec = 6L shl 20 // (so that it lasts while it's watched)
            val had = now(d.id).bytesDone shr 20
            DesktopPlayer.playDownload(now(d.id)); val s = DesktopPlayer.session.value!!
            val start = until("it plays", 60) { s.isPlaying.value && s.at > 0.5 }
            val jumps = listOf(120, 200, 20, 60, 150).map { s.jump(it) }
            var last = s.at; var lastAt = System.nanoTime(); var stood = 0L; val end = System.nanoTime() + 15_000_000_000
            while (System.nanoTime() < end) { Thread.sleep(50); if (s.at != last) { last = s.at; stood = maxOf(stood, (System.nanoTime() - lastAt) / 1_000_000); lastAt = System.nanoTime() } }
            println("RESULT ${if (room) "with" else "without"} room, $had MB there: plays after $start ms, jumps $jumps ms, then stood still for $stood ms at most; ${now(d.id).bytesDone shr 20} MB there, ${now(d.id).status}, error ${s.error.value}")
            app.kinostash.android.downloads.SpeedLimit.bytesPerSec = 0
            until("all of it is there while it plays", 120) { now(d.id).status == DownloadStatus.COMPLETED }; val at = s.at; Thread.sleep(3_000)
            println("RESULT finished meanwhile: plays on ${s.at > at + 2}, the same ${same(d.id)}")
            s.close(); DesktopPlayer.session.value = null; Thread.sleep(1_000); server.stop()
        }
    }

    @Test fun downloading() {
        begin("download"); free = 1 * gb
        val d = OfflineDownloads.enqueue(copy("331 MB"), DownloadMeta("Film", null, "movie", "tt2", "tt2", "Film"))!!
        Core.warmUp(copy("331 MB")) // (its title's page)
        val t0 = System.nanoTime(); DesktopDownloader.ensureRunning(); var most = 0L
        until("it's here", 200) { most = maxOf(most, cache()); val i = OfflineDownloads.store.get(d.id)!!; check(i.status != DownloadStatus.FAILED) { "${i.error}" }; i.status == DownloadStatus.COMPLETED }
        val f = File(OfflineDownloads.store.get(d.id)!!.filePath!!)
        println("RESULT downloaded ${f.length() shr 20} MB in ${(System.nanoTime() - t0) / 1_000_000_000} s, $most MB on the disk besides; the same: ${Files.mismatch(f.toPath(), File(said!!.getString("film")).toPath()) == -1L}")
        server.stop()
    }
}

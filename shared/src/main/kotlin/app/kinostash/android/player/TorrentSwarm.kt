package app.kinostash.android.player

import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** What the streaming server says about a torrent you're watching. */
data class SwarmStats(val peers: Int, val speed: Long)

/** Talks to the local streaming server about the torrent being watched, for both players. */
object TorrentSwarm {
    /** Peers and download speed (bytes/s), or null when the server doesn't answer quickly. */
    suspend fun stats(infoHash: String): SwarmStats? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("${ServerUrls.base}/$infoHash/stats.json").openConnection() as HttpURLConnection
            c.connectTimeout = 1_000; c.readTimeout = 2_000
            val json = try { JSONObject(c.inputStream.bufferedReader().readText()) } finally { c.disconnect() }
            SwarmStats(json.optInt("peers"), json.optDouble("downloadSpeed").toLong())
        }.getOrNull()
    }

    /** Drop a torrent that isn't needed after all ([playing] is what's on: often another file of the same one). Not while a download uses it. */
    suspend fun forget(infoHash: String, playing: String?): Unit = withContext(Dispatchers.IO) {
        val hash = infoHash.lowercase()
        if (hash == playing?.lowercase() || app.kinostash.android.downloads.OfflineDownloads.store.items.value.any { it.infoHash?.lowercase() == hash && it.status.isActive }) return@withContext
        runCatching {
            (URL("${ServerUrls.base}/$hash/remove").openConnection() as HttpURLConnection).run {
                connectTimeout = 2_000; readTimeout = 5_000
                try { inputStream.use { it.readBytes() } } finally { disconnect() }
            }
        }
    }

    /**
     * Drop the torrent from the server and start it again with every peer source, so it
     * reconnects from scratch. Skipped while a download uses the same torrent.
     */
    suspend fun reconnect(infoHash: String, trackers: List<String>): Boolean = withContext(Dispatchers.IO) {
        val hash = infoHash.lowercase()
        val downloading = app.kinostash.android.downloads.OfflineDownloads.store.items.value
            .any { it.infoHash?.lowercase() == hash && it.status.isActive }
        if (downloading) return@withContext false
        runCatching {
            (URL("${ServerUrls.base}/$hash/remove").openConnection() as HttpURLConnection).run {
                connectTimeout = 2_000; readTimeout = 5_000
                try { inputStream.use { it.readBytes() } } finally { disconnect() }
            }
            val window = app.kinostash.android.Core.server.windowFor(hash)
            (URL(ServerUrls.createUrl(hash)).openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; connectTimeout = 2_000; readTimeout = 30_000
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(ServerUrls.createBody(hash, trackers, minPeers = 60, maxPeers = 250, share = !MobileData.saving, window = window).toByteArray()) }
                try { inputStream.use { it.readBytes() } } finally { disconnect() }
            }
            true
        }.getOrDefault(false)
    }
}

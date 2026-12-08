package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Notices a torrent stream that has stalled mid-film: buffering, with the few peers left sending
 * nothing. The streaming server keeps those peers and asks the trackers for more only now and
 * then, so a stall can last minutes even though the swarm has plenty of others.
 *
 * First it reconnects (the server starts the torrent afresh: new DHT lookup, tracker announces,
 * new connections), which is what closing and reopening the video used to fix by hand. If that
 * doesn't help, it suggests a better-seeded copy of the same quality.
 */
class StallWatch(private val now: () -> Long = System::currentTimeMillis) {
    enum class Action { NONE, RECONNECT, SUGGEST_SWITCH }

    private var stalledSince = 0L
    private var lastReconnect = 0L
    private var reconnects = 0

    /** Feed one sample a second; [speed] in bytes/s. */
    fun sample(buffering: Boolean, speed: Long): Action {
        val t = now()
        if (!buffering || speed >= SLOW) {
            stalledSince = 0
            // Playing properly for a good while: a later stall gets a fresh reconnect.
            if (!buffering && lastReconnect > 0 && t - lastReconnect > RESET_MS) reconnects = 0
            return Action.NONE
        }
        if (stalledSince == 0L) stalledSince = t
        val stalled = t - stalledSince
        return when {
            reconnects < MAX_RECONNECTS && stalled >= RECONNECT_AFTER_MS && (lastReconnect == 0L || t - lastReconnect >= RECONNECT_GAP_MS) -> {
                reconnects++; lastReconnect = t; stalledSince = t
                Action.RECONNECT
            }
            reconnects >= MAX_RECONNECTS && stalled >= SUGGEST_AFTER_MS -> Action.SUGGEST_SWITCH
            else -> Action.NONE
        }
    }

    companion object {
        /** Below this, buffering counts as stalled. */
        const val SLOW = 16L * 1024
        const val RECONNECT_AFTER_MS = 15_000L
        const val RECONNECT_GAP_MS = 60_000L
        const val MAX_RECONNECTS = 1
        const val SUGGEST_AFTER_MS = 20_000L
        const val RESET_MS = 5 * 60_000L

        /** The buffering line: what's happening, in words. */
        fun status(peers: Int, speed: Long, stalled: Boolean): String = when {
            peers <= 0 -> "Finding people sharing this…"
            stalled -> "Waiting for data · ${if (peers == 1) "1 person" else "$peers people"} connected"
            else -> "$peers connected · ${app.kinostash.android.downloads.formatBytes(speed)}/s"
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
                (URL("${ServerUrls.BASE_URL}/$hash/remove").openConnection() as HttpURLConnection).run {
                    connectTimeout = 2_000; readTimeout = 5_000
                    try { inputStream.use { it.readBytes() } } finally { disconnect() }
                }
                (URL(ServerUrls.createUrl(hash)).openConnection() as HttpURLConnection).run {
                    requestMethod = "POST"; doOutput = true; connectTimeout = 2_000; readTimeout = 30_000
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(ServerUrls.createBody(hash, trackers, minPeers = 60, maxPeers = 250).toByteArray()) }
                    try { inputStream.use { it.readBytes() } } finally { disconnect() }
                }
                true
            }.getOrDefault(false)
        }

        /** A better-seeded copy of [current] (same quality when there is one), or null. */
        suspend fun betterCopy(type: String, videoId: String, current: StreamItem): StreamItem? = runCatching {
            val streams = Core.addons.streams(type, videoId).filter { it.isPlayable && it.isTorrent && it.infoHash != current.infoHash }
            val mine = current.seeders ?: 0
            val better = streams.filter { (it.seeders ?: 0) >= maxOf(20, mine * 2) }
            (better.filter { it.quality == current.quality }.ifEmpty { better }).maxByOrNull { it.seeders ?: 0 }
        }.getOrNull()
    }
}

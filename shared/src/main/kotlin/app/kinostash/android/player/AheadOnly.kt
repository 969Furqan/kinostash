package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * On a computer the streaming server fetches all of a torrent's film as fast as it comes in, however far you are
 * in it: after ten minutes it can have cost the whole two hours. On a metered connection it's told to stop asking
 * for more once the next minutes are there, and to go on when half of them are used up. (On Android it keeps
 * nothing on the disk, and is never more than a little ahead by itself: there's nothing to do then.)
 */
class AheadOnly(private val film: Film, private val server: Server = Streaming, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    interface Film {
        val positionMs: Long
        val durationMs: Long
        val speed: Float
        /** It's meant to play, but has to wait for more to come in. */
        val waiting: Boolean
    }

    /** [fetched]: what came in since the torrent was started; [speed]: bytes a second; [size]: all of the film. */
    class State(val fetched: Long, val speed: Long, val size: Long)

    interface Server {
        suspend fun state(hash: String, file: Int?): State?
        /** Have it ask others for more, or not for now. */
        suspend fun fetch(hash: String, on: Boolean)
        /** It gets all of a film at once, and keeps it. */
        suspend fun hoards(): Boolean = true
    }

    /** Not asking for more at the moment. */
    var resting = false
        private set
    private var changedAt = 0L
    /** From here on it's counted what came in, and how much of that is used up. */
    private var base: Pair<Long, Long>? = null
    private var last: Pair<Long, Long>? = null

    /** Runs while [hash] plays. [saves]: it's to be used sparingly at the moment. */
    suspend fun watch(hash: String, file: Int?, saves: () -> Boolean) {
        while (!saves()) delay(3_000)
        if (!server.hoards()) return
        synchronized(watched) { watched[hash] = (watched[hash] ?: 0) + 1 }
        try {
            while (true) { step(hash, file, saves()); delay(if (resting) 4_000 else 2_000) }
        } finally {
            val others = synchronized(watched) { val n = (watched[hash] ?: 1) - 1; if (n > 0) watched[hash] = n else watched.remove(hash); n > 0 }
            // Closed: nothing more of it is needed (by itself the server goes on for a minute). Unless the next episode is in there, too.
            if (saves() && !others && !downloads(hash)) withContext(NonCancellable) { runCatching { server.fetch(hash, false) } }
        }
    }

    internal suspend fun step(hash: String, file: Int?, saves: Boolean) {
        if (!saves || downloads(hash)) { if (resting) go(hash); base = null; last = null; return }
        val s = server.state(hash, file) ?: return
        val t = now(); val pos = film.positionMs
        // Somewhere else in the film, or it's stuck: what came in before doesn't count, and more is needed now.
        val jumped = last?.let { (at, p) -> pos < p - JUMP_MS || pos > p + (t - at) * film.speed + JUMP_MS } == true
        last = t to pos
        if (jumped || film.waiting && t - changedAt > PATIENCE_MS) { base = s.fetched to pos; go(hash); return }
        // (Less than before: it was started afresh, and counts from there.)
        val (fetched, from) = base?.takeIf { it.first <= s.fetched } ?: (s.fetched to pos).also { base = it }
        if (film.durationMs <= 0 || s.size <= 0) return
        val perMs = s.size.toDouble() / film.durationMs
        val aheadMs = (s.fetched - fetched) / perMs - (pos - from)
        // Five minutes, or less when that would be a lot (never as little as a player keeps itself). At the end: the rest of the film.
        val five = minOf(ENOUGH_MS.toDouble(), maxOf(LEAST_MS.toDouble(), MOST_BYTES / perMs))
        val rest = film.durationMs - pos + SPARE_MS
        when {
            !resting && aheadMs >= minOf(five, rest.toDouble()) -> { server.fetch(hash, false); resting = true; changedAt = t }
            resting && aheadMs < minOf(maxOf(five / 2, LEAST_MS * 0.7), rest - 2.0 * SPARE_MS) -> go(hash)
            // Something had it go on (the player asked again).
            resting && s.speed > STILL && t - changedAt > SLOWING_MS -> { server.fetch(hash, false); changedAt = t }
        }
    }

    private suspend fun go(hash: String) { server.fetch(hash, true); resting = false; changedAt = now() }

    private fun downloads(hash: String) = runCatching { OfflineDownloads.store.items.value.any { it.infoHash.equals(hash, true) && it.status.isActive } }.getOrDefault(false)

    /** The real one. */
    object Streaming : Server {
        override suspend fun state(hash: String, file: Int?): State? = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL("${ServerUrls.base}/${hash.lowercase()}/${file ?: 0}/stats.json").openConnection() as HttpURLConnection
                c.connectTimeout = 1_000; c.readTimeout = 3_000
                val o = try { JSONObject(c.inputStream.bufferedReader().readText()) } finally { c.disconnect() }
                val size = o.optLong("streamLen").takeIf { it > 0 } ?: o.optJSONArray("files")?.let { f -> (0 until f.length()).maxOfOrNull { f.getJSONObject(it).optLong("length") } } ?: 0
                State(o.optLong("downloaded"), o.optDouble("downloadSpeed", 0.0).toLong(), size)
            }.getOrNull()
        }

        override suspend fun hoards(): Boolean = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL("${ServerUrls.base}/settings").openConnection() as HttpURLConnection
                c.connectTimeout = 1_000; c.readTimeout = 3_000
                val o = try { JSONObject(c.inputStream.bufferedReader().readText()) } finally { c.disconnect() }
                o.optJSONObject("values")?.optLong("cacheSize", -1) != 0L
            }.getOrDefault(true)
        }

        override suspend fun fetch(hash: String, on: Boolean): Unit = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL(ServerUrls.createUrl(hash)).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 1_000; c.readTimeout = 5_000
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(ServerUrls.paceBody(if (on) Core.settings.torrentProfile.values["btDownloadSpeedHardLimit"]?.toLong() ?: 3_670_016 else -1).toByteArray()) }
                try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
            }
        }
    }

    private companion object {
        val watched = HashMap<String, Int>()
        const val ENOUGH_MS = 5 * 60_000L
        const val LEAST_MS = 90_000L
        const val MOST_BYTES = 150.0 * 1024 * 1024
        const val JUMP_MS = 10_000L
        /** (Not every byte that comes in is one that's needed next.) */
        const val SPARE_MS = 20_000L
        const val PATIENCE_MS = 3_000L
        /** It takes this long to come to rest. */
        const val SLOWING_MS = 15_000L
        const val STILL = 150L * 1024
    }
}

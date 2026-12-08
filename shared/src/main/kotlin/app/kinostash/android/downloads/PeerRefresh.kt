package app.kinostash.android.downloads

/**
 * The streaming server looks for peers once, when a torrent starts. Over a long download peers
 * leave, and it can sit at "2 peers · 0 B/s" while the swarm has many more. When a torrent
 * download has been crawling with few peers for a while, it is restarted on the server, which
 * runs a fresh search (trackers and DHT) and connects to everyone it finds. The bytes already
 * downloaded are kept: the download picks up where it stopped.
 */
class PeerRefresh(private val now: () -> Long = System::currentTimeMillis) {
    private var slowSince = 0L
    private var lastRefresh = 0L

    /**
     * Feed one stats sample; true when the torrent should be refreshed now. A download that has
     * received nothing yet is left alone (FasterCopy swaps those for a better-seeded copy).
     */
    fun sample(speed: Long, peers: Int, bytesDone: Long): Boolean {
        val t = now()
        val crawling = bytesDone > 0 && speed < SLOW_SPEED && peers in 0..MAX_PEERS
        if (!crawling) { slowSince = 0; return false }
        if (slowSince == 0L) slowSince = t
        if (t - slowSince < SLOW_FOR_MS) return false
        if (lastRefresh != 0L && t - lastRefresh < GAP_MS) return false
        lastRefresh = t; slowSince = 0
        return true
    }

    companion object {
        /** Below this (bytes/s)… */
        const val SLOW_SPEED = 32L * 1024
        /** …with this many peers or fewer… */
        const val MAX_PEERS = 6
        /** …for this long: refresh. */
        const val SLOW_FOR_MS = 75_000L
        /** At most once in this long per download. */
        const val GAP_MS = 5 * 60_000L
    }
}

package app.kinostash.android.server

import java.net.URLEncoder

/** Addresses on the local streaming server (Stremio's server.js), the same on every platform. */
object ServerUrls {
    /** Where the server usually is. A torrent's download is written down with this address, wherever the server was at the time. */
    const val BASE_URL = "http://127.0.0.1:11470"

    /** Where it is now. When another program has the usual port (Stremio itself has the same server) it takes one of the next. */
    @Volatile var base = BASE_URL
        internal set

    /**
     * Big public trackers, added to every torrent. Most addon streams carry no trackers of their own
     * (Torrentio: about 1 in 6 does), which leaves the server finding peers through DHT alone: slow.
     */
    val PUBLIC_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.dler.org:6969/announce",
    )

    /**
     * Where the server looks for peers, in its own format ("tracker:<url>", "dht:<hash>"): the
     * addon's sources, the public trackers and DHT. The server uses this list *instead of* its
     * default (DHT only), so DHT must be in it.
     */
    fun peerSources(infoHash: String, trackers: List<String>): List<String> {
        val given = trackers.filter { it.isNotBlank() }.map { if (it.startsWith("tracker:") || it.startsWith("dht:")) it else "tracker:$it" }
        return (given + PUBLIC_TRACKERS.map { "tracker:$it" } + "dht:${infoHash.lowercase()}").distinct()
    }

    /** One more of those: where the server tells this app what's in a torrent (see [LocalPeer]). */
    @Volatile internal var own: ((infoHash: String) -> String)? = null

    fun torrentUrl(infoHash: String, fileIdx: Int?, trackers: List<String>, download: Boolean = false): String {
        val params = buildList {
            if (download) add("download=1")
            peerSources(infoHash, trackers).forEach { add("tr=" + URLEncoder.encode(it, "UTF-8")) }
        }
        return "$base/$infoHash/${fileIdx ?: -1}" + params.joinToString("&", prefix = "?")
    }

    /** Stremio's own "start this torrent now" call: metadata and peers before the player asks for data. */
    fun createUrl(infoHash: String) = "$base/${infoHash.lowercase()}/create"

    /** From now on at most this many bytes a second; -1: ask others for nothing more. (What a player asks for next sets it back to the usual.) */
    fun paceBody(bytesPerSecond: Long): String = org.json.JSONObject().put("growler", org.json.JSONObject().put("flood", 0).put("pulse", bytesPerSecond)).toString()

    /** [minPeers]/[maxPeers]: how many peers to look for; downloads ask for more than streaming. [share]: others get from you what you have. [window]: how it's kept. */
    fun createBody(infoHash: String, trackers: List<String>, minPeers: Int = 40, maxPeers: Int = 200, share: Boolean = true, window: Window? = null): String {
        val sources = org.json.JSONArray(listOfNotNull(own?.invoke(infoHash)) + peerSources(infoHash, trackers))
        return org.json.JSONObject()
            .put("torrent", org.json.JSONObject().put("infoHash", infoHash.lowercase()))
            .put("peerSearch", org.json.JSONObject().put("sources", sources).put("min", minPeers).put("max", maxPeers))
            .put("guessFileIdx", org.json.JSONObject())
            .apply { if (!share) put("uploads", false); window?.into(this) }
            .toString()
    }
}

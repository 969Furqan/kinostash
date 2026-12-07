package app.kinostash.android.server

import java.net.URLEncoder

/** Addresses on the local streaming server (Stremio's server.js), the same on every platform. */
object ServerUrls {
    const val BASE_URL = "http://127.0.0.1:11470"

    fun torrentUrl(infoHash: String, fileIdx: Int?, trackers: List<String>, download: Boolean = false): String {
        val params = buildList {
            if (download) add("download=1")
            // The addon's trackers let the server find peers much faster than DHT alone.
            trackers.forEach { add("tr=" + URLEncoder.encode(it, "UTF-8")) }
        }
        return "$BASE_URL/$infoHash/${fileIdx ?: -1}" + if (params.isEmpty()) "" else params.joinToString("&", prefix = "?")
    }
}

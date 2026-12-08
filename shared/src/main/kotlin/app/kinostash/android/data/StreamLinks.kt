package app.kinostash.android.data

import java.net.URLEncoder

/** Links for using a stream elsewhere: a magnet for torrents, the address for direct links. */
object StreamLinks {
    /** magnet:?xt=urn:btih:… with a name and up to 12 trackers (Stremio lists them as "tracker:…"). */
    fun magnet(s: StreamItem): String? {
        val hash = s.infoHash?.takeIf { it.isNotBlank() } ?: return null
        val name = (s.filename ?: s.description.lineSequence().firstOrNull { it.isNotBlank() } ?: s.name).trim()
        val tr = s.trackers.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") }.distinct().take(12)
        return buildString {
            append("magnet:?xt=urn:btih:").append(hash.lowercase())
            if (name.isNotEmpty()) append("&dn=").append(enc(name))
            tr.forEach { append("&tr=").append(enc(it)) }
        }
    }

    /** What "Copy link" gives: the magnet for a torrent, the URL for a direct stream. */
    fun copyable(s: StreamItem): String? = magnet(s) ?: s.url?.takeIf { it.startsWith("http") }

    private fun enc(v: String) = URLEncoder.encode(v, Charsets.UTF_8).replace("+", "%20")
}

package app.kinostash.android.server

import org.json.JSONObject

/**
 * What the streaming server keeps of a torrent in memory: [size] bytes, and [ahead] of each place it's read at it fetches so
 * much. Said when a torrent is started. (Its own way: on a computer all of the film goes to the disk; on Android 45 MB, looking
 * 15 ahead.)
 */
data class Window(val size: Long, val ahead: Long) {
    fun into(body: JSONObject): JSONObject =
        body.put("circularBuffer", JSONObject().put("type", "memory").put("size", size)).put("buffer", ahead)

    companion object {
        /**
         * For a download, which is read at four places at once. Looking 15 MB ahead of each doesn't fit into 45. When more came in
         * than the storage took (with a fast connection, any time) the server had no room for it, lost it, and those parts stood
         * still for two minutes each: 2 to 3 MB a second instead of 10, with real torrents.
         */
        val DOWNLOAD = Window(45L shl 20, 8L shl 20)
    }
}

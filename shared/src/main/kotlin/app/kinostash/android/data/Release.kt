package app.kinostash.android.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The release a copy is from: its torrent, which can have more episodes (a season pack), and what its
 * addon calls the ones that belong together ("bingeGroup": the same group's, in the same quality).
 * The next episode from it looks the same, with the same audio and subtitles; from the same torrent it
 * also starts sooner, since the others who share it are there already.
 */
data class Release(
    val torrent: String?,
    val groups: List<String> = emptyList(),
    /** You picked it yourself, so its quality is the one you want for this show. */
    val byHand: Boolean = false,
) {
    fun isPack(s: StreamItem) = torrent != null && s.infoHash == torrent
    fun has(s: StreamItem) = isPack(s) || s.groups.any { it in groups }

    fun toJson(): String = JSONObject().put("t", torrent).put("g", JSONArray(groups)).put("h", byHand).toString()

    companion object {
        fun of(s: StreamItem, byHand: Boolean = false) = Release(s.infoHash, s.groups, byHand).takeIf { it.torrent != null || it.groups.isNotEmpty() }

        fun fromJson(text: String): Release? = runCatching {
            val o = JSONObject(text)
            Release(o.optString("t").takeIf { it.isNotBlank() && it != "null" }, o.optJSONArray("g")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty(), o.optBoolean("h"))
        }.getOrNull()
    }
}

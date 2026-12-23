package app.kinostash.android.player

import app.kinostash.android.data.StreamItem
import app.kinostash.android.groups.streamFrom
import app.kinostash.android.groups.streamJson
import org.json.JSONObject

/** What to play, plus what to remember it as in watch history. */
data class PlayRequest(
    val stream: StreamItem?,
    val title: String,
    val metaType: String,
    val metaId: String,
    val videoId: String,
    val metaName: String,
    val poster: String?,
    val label: String?,
    val filePath: String? = null,
    val downloadId: String? = null,
    /** Set when this is part of a group watch party. */
    val party: app.kinostash.android.groups.PartyRef? = null,
    /** You picked this very copy from a list. */
    val byHand: Boolean = false,
) {
    /** The copy that's streamed; null for a download. */
    val source: StreamItem? get() = stream.takeIf { filePath == null }

    /** Written down (without the watch party): for a linked TV, and to come back to it after the system closed the app. */
    fun toJson(): JSONObject = JSONObject().put("stream", stream?.let(::streamJson)).put("title", title).put("type", metaType)
        .put("metaId", metaId).put("videoId", videoId).put("metaName", metaName).put("poster", poster).put("label", label)
        .put("path", filePath).put("download", downloadId)

    companion object {
        fun fromJson(o: JSONObject): PlayRequest {
            fun text(key: String) = o.optString(key).takeIf { it.isNotBlank() && it != "null" }
            return PlayRequest(
                stream = o.optJSONObject("stream")?.let(::streamFrom), title = o.getString("title"), metaType = o.getString("type"),
                metaId = o.getString("metaId"), videoId = o.getString("videoId"), metaName = o.optString("metaName"),
                poster = text("poster"), label = text("label"), filePath = text("path"), downloadId = text("download"),
            )
        }
    }
}

/** [stream] is what [req]'s video is watched in now: the copy to carry on with another time, and the release to go on in with the next episode. */
fun notePlayed(req: PlayRequest, stream: StreamItem?, byHand: Boolean = req.byHand) {
    app.kinostash.android.Core.lastStreams.record(req.videoId, stream)
    if (stream != null && byHand) Sound.picked(req.metaId, stream)
    if (stream != null && req.metaType != "movie" && req.metaId.isNotBlank()) TrackMemory.rememberRelease(req.metaId, stream, byHand)
}

/** Opens the player (an Activity on Android, a window on desktop). */
interface PlayerLauncher {
    fun play(req: PlayRequest)
    fun playDownload(d: app.kinostash.android.downloads.DownloadItem)
}

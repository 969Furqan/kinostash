package app.kinostash.android.player

import app.kinostash.android.data.StreamItem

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
)

/** Opens the player (an Activity on Android, a window on desktop). */
interface PlayerLauncher {
    fun play(req: PlayRequest)
    fun playDownload(d: app.kinostash.android.downloads.DownloadItem)
}

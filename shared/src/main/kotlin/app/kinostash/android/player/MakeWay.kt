package app.kinostash.android.player

import app.kinostash.android.downloads.OfflineDownloads

/**
 * Downloads make way for a film that streams, so it gets the whole connection: while it plays or
 * loads, and for a minute after you paused it. Not while it's only left open in the background.
 */
class MakeWay(private val player: Any, private val now: () -> Long) {
    private var pausedAt = -1L

    /** [here]: you're at the player, not in another app. Called whenever something changes, and every moment in between. */
    fun update(streams: Boolean, wantsPlay: Boolean, here: Boolean = true) {
        if (wantsPlay) pausedAt = -1 else if (pausedAt < 0) pausedAt = now()
        OfflineDownloads.setStreaming(player, streams && here && (wantsPlay || now() - pausedAt < PAUSED_MS))
    }

    fun end() = OfflineDownloads.setStreaming(player, false)

    companion object { const val PAUSED_MS = 60_000L }
}

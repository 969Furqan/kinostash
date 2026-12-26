package app.kinostash.android.server

import kotlinx.coroutines.flow.StateFlow
import java.io.File

sealed interface ServerState {
    data object Stopped : ServerState
    data object Starting : ServerState
    data class Ready(val version: String) : ServerState
    data class Failed(val message: String) : ServerState
}

/** The local streaming server (Stremio's server.js on Node), run by each platform its own way. */
interface StreamingServer {
    val state: StateFlow<ServerState>
    /** A newer server.js that's downloaded and will be used on the next start. */
    val pendingUpdate: StateFlow<String?>
    val logFile: File
    suspend fun ensureRunning()
    /** Counts how many times it has been started; null while it isn't there. Another one than before: what was read from it has broken off. */
    val run: Int? get() = null

    /**
     * Start the server if it isn't running, and (given a torrent) start finding its peers right
     * away, without waiting for the player. Returns at once; failures are ignored. A [speculative]
     * warm-up (a copy you might play) is dropped again after a couple of minutes unless it's played.
     * [size]: of the film, when that's known.
     */
    fun prewarm(infoHash: String? = null, trackers: List<String> = emptyList(), speculative: Boolean = false, size: Long? = null) {}

    /**
     * Asked before a torrent is started (off the main thread): how it's to be kept, or null for the server's own way. It may be there
     * already, made for something else: then it's started afresh if need be. [size]: of the film, when that's known.
     */
    suspend fun windowFor(infoHash: String, size: Long? = null, download: Boolean = false): Window? = null

    /** The torrent file of one that has been started, once others have told what's in it. */
    fun torrentFile(infoHash: String): File? = null

    /** [who] reads this torrent now, and it isn't one of the app's own players; null: no longer. */
    fun reading(who: Any, stream: app.kinostash.android.data.StreamItem?) {}

    /**
     * What's in a torrent, as the others who have it say; null when nobody answers within [maxMs].
     * It's dropped again like a speculative [prewarm] unless it's played.
     */
    suspend fun look(infoHash: String, trackers: List<String>, maxMs: Long): app.kinostash.android.data.TorrentInfo? = null
}

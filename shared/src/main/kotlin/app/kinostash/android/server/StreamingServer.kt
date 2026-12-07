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

    /**
     * Start the server if it isn't running, and (given a torrent) start finding its peers right
     * away, without waiting for the player. Returns at once; failures are ignored.
     */
    fun prewarm(infoHash: String? = null, trackers: List<String> = emptyList()) {}
}

/** [StreamingServer.prewarm] for a stream (only torrents need it). */
fun StreamingServer.prewarm(stream: app.kinostash.android.data.StreamItem?) {
    if (stream?.infoHash != null) prewarm(stream.infoHash, stream.trackers)
}

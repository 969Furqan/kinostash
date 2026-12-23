package app.kinostash.android

import app.kinostash.android.data.TorrentFile
import app.kinostash.android.data.TorrentInfo
import app.kinostash.android.server.ServerState
import app.kinostash.android.server.StreamingServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** A streaming server for tests: nothing plays, but it knows what's in the torrents it's told about. */
class FakeServer : StreamingServer {
    override val state = MutableStateFlow<ServerState>(ServerState.Stopped)
    override val pendingUpdate = MutableStateFlow<String?>(null)
    override val logFile = java.io.File("none")
    override suspend fun ensureRunning() {}

    private val torrents = ConcurrentHashMap<String, TorrentInfo>()
    /** Which torrents it was asked about, in order. */
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    /** How long the others who have it take to answer. */
    @Volatile var afterMs = 0L
    /** They answer once this is done. */
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** A torrent called [name] with these files, about a gigabyte each. */
    fun has(hash: String, name: String, vararg files: String) { torrents[hash] = TorrentInfo(name, files.mapIndexed { i, f -> TorrentFile(i, f, 1_000_000_000L + i) }) }

    override suspend fun look(infoHash: String, trackers: List<String>, maxMs: Long): TorrentInfo? {
        asked += infoHash
        gate?.await()
        withContext(Dispatchers.Default) { delay(minOf(afterMs, maxMs)) } // (really that long, also where a test's own clock runs ahead)
        return torrents[infoHash].takeIf { afterMs < maxMs }
    }
}

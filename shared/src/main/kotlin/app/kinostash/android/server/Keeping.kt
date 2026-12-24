package app.kinostash.android.server

import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How the streaming server keeps each of its torrents (see [Window]). That's settled when one is started, so one that's there
 * already for something else has to be started afresh: open a title, and its best copy is got ready to be played; then you download it.
 */
open class Keeping(protected val server: Torrents, protected val now: () -> Long = System::currentTimeMillis) {
    /** The streaming server, as far as its torrents go. */
    interface Torrents {
        /** Those it has at the moment; null when it doesn't say. */
        suspend fun there(): Set<String>?
        suspend fun remove(hash: String)
    }

    enum class Kind {
        /** To be played, kept in the server's own way. */
        PLAY,
        /** To be downloaded, read at several places at once. */
        DOWNLOAD,
        /** To be played from the computer's memory, as there isn't enough room on its disk. */
        MEMORY,
    }
    private class Kept(val kind: Kind, val since: Long)

    protected val lock = Mutex()
    private val kept = HashMap<String, Kept>()

    /** Before [hash] is started: see [StreamingServer.windowFor]. */
    suspend fun windowFor(hash: String, size: Long?, download: Boolean): Window? = lock.withLock {
        val has = kind(hash)
        // (One that's there can be played, whatever it was made for. And one that's being played isn't taken away.)
        val want = if (download) toDownload(hash, size) else has ?: toPlay(hash, size)
        if (has == null || has != want && !isPlayed(hash)) {
            if (has != null) server.remove(hash)
            keep(hash, want); begins(hash, want)
        }
        window(hash)
    }

    /** The server has just begun, without any torrent. */
    open suspend fun started(): Unit = lock.withLock { forget() }

    /** How a film of [size] is kept that's going to be played. */
    protected open suspend fun toPlay(hash: String, size: Long?): Kind = Kind.PLAY
    protected open suspend fun toDownload(hash: String, size: Long?): Kind = Kind.DOWNLOAD
    /** [hash] is about to be started like that. */
    protected open suspend fun begins(hash: String, kind: Kind) {}
    protected open fun isPlayed(hash: String): Boolean = OfflineDownloads.streaming.value

    /** What the server has [hash] as; null: it doesn't have it. */
    protected suspend fun kind(hash: String): Kind? {
        val there = server.there()
        // (One that was only just asked about may not have been started yet.)
        if (there != null) kept.entries.removeAll { (h, k) -> h !in there && now() - k.since > SOON_MS }
        return kept[hash]?.kind ?: Kind.PLAY.takeIf { there != null && hash in there }
    }
    protected fun keep(hash: String, kind: Kind?) { if (kind == null) kept.remove(hash) else kept[hash] = Kept(kind, now()) }
    protected fun forget() = kept.clear()
    protected fun has(what: (hash: String, kind: Kind) -> Boolean) = kept.any { (h, k) -> what(h, k.kind) }
    protected fun window(hash: String): Window? = when (kept[hash]?.kind) { null, Kind.PLAY -> null; Kind.DOWNLOAD -> Window.DOWNLOAD; Kind.MEMORY -> IN_MEMORY }

    companion object {
        const val SOON_MS = 10_000L
        /** For a computer: VLC keeps only a second or so of a film itself. (With 20 GB for two hours that's a minute ahead, and a bit less back.) */
        val IN_MEMORY = Window(256L shl 20, 165L shl 20)
    }
}

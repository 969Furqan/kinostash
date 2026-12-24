package app.kinostash.desktop

import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.server.Keeping
import app.kinostash.android.server.Window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Where what's streamed is kept on a computer. By itself, the streaming server writes all of a film to the disk, as fast as it
 * comes in, and only clears that away when the next one is opened: 25 GB of a big one, if need be until there's not a byte left
 * on the drive. So a film there isn't much room for is played from memory, with a window around where you are. A download goes
 * through memory as well when there isn't plenty of room, as the server would have a copy of its own. And what you've watched
 * is cleared away soon after.
 *
 * [folder]: where the server puts it, one folder for each torrent.
 */
class FilmsOnDisk(
    private val local: Local, private val folder: File, private val scope: CoroutineScope,
    private val free: () -> Long = { folder.apply { mkdirs() }.usableSpace }, now: () -> Long = System::currentTimeMillis,
) : Keeping(local, now) {
    interface Local : Torrents {
        /** It's there once this returns (what's in it may take longer). */
        suspend fun start(hash: String, trackers: List<String>, window: Window?)
        /** So much of what's been streamed stays on the disk; what's over is cleared away in a moment. Unless it's 0, the server gets all of a film as soon as a player opens it. */
        suspend fun limit(bytes: Long)
    }

    /** Which torrent each player reads from. */
    private val players = ConcurrentHashMap<Any, String>()
    override fun isPlayed(hash: String) = players.containsValue(hash)
    private fun isDownloaded(hash: String) = OfflineDownloads.store.items.value.any { it.status.isActive && it.infoHash.equals(hash, ignoreCase = true) }

    /** What's there of a film: [file] is its number in the torrent, if that's known. (The server's files are called like that.) */
    private fun onDisk(hash: String, file: Int?): Long {
        val dir = of(hash) ?: return 0
        val films = if (file != null) listOf(File(dir, "$file")) else dir.listFiles { f -> f.name.toIntOrNull() != null }.orEmpty().toList()
        return films.singleOrNull()?.length() ?: 0
    }
    /** (The name comes from an addon, and what's in this folder gets deleted: nothing but a real one.) */
    private fun of(hash: String): File? = if (HASH.matches(hash)) File(folder, hash) else null

    /** What's there from before is no use to one that's in memory. */
    override suspend fun begins(hash: String, kind: Kind) { if (kind != Kind.PLAY) clear(hash) }

    private fun fits(hash: String, size: Long?, file: Int?) = free() - ((size ?: USUAL) - onDisk(hash, file)).coerceAtLeast(0) >= SPARE
    override suspend fun toPlay(hash: String, size: Long?): Kind = if (fits(hash, size, null)) Kind.PLAY else Kind.MEMORY
    override suspend fun toDownload(hash: String, size: Long?): Kind =
        if (free() - (2 * (size ?: USUAL) - onDisk(hash, null)).coerceAtLeast(0) >= SPARE) Kind.PLAY else Kind.DOWNLOAD

    /** A player is about to read this torrent (the [file] with that number in it): once this returns, it may. */
    suspend fun open(infoHash: String, trackers: List<String>, size: Long?, file: Int? = null): Unit = lock.withLock {
        val hash = infoHash.lowercase()
        val has = kind(hash)
        // (What's played from memory goes on like that. And one that was started to be downloaded looks too little ahead for VLC.)
        var want = if (has == Kind.MEMORY || !fits(hash, size, file)) Kind.MEMORY else Kind.PLAY
        if (has != want) {
            if (has != null) local.remove(hash)
            // (The episodes you've watched from the same torrent may have been what took the room.)
            if (want == Kind.MEMORY) { clear(hash); if (fits(hash, size, file)) want = Kind.PLAY }
            keep(hash, want)
        }
        tell()
        // (It has to be there by now: started by the player's own question, it would be kept in the server's way.)
        if (local.there()?.contains(hash) != true) local.start(hash, trackers, window(hash))
    }

    /** [player] plays this torrent now; null: none any more. */
    fun playing(player: Any, infoHash: String?, trackers: List<String> = emptyList()) {
        val hash = infoHash?.lowercase()
        val before = if (hash != null) players.put(player, hash) else players.remove(player)
        if (before == hash) return
        if (hash != null) scope.launch { while (players[player] == hash) { delay(LOOK_MS); if (free() < LOW) toMemory(hash, trackers) } }
        if (before != null) scope.launch { delay(AFTER_MS); left(before) }
    }

    /** It's filling up all the same (nobody said how big the film is, or something else takes the room): the rest is played from memory. The player's connection breaks off for that, and it comes back. */
    internal suspend fun toMemory(hash: String, trackers: List<String>): Unit = lock.withLock {
        if (kind(hash) != Kind.PLAY) return
        keep(hash, Kind.MEMORY)
        tell()
        local.remove(hash); clear(hash)
        local.start(hash, trackers, window(hash))
    }

    /** You're done with it. (Not at once: you may come back in a moment.) */
    internal suspend fun left(hash: String): Unit = lock.withLock {
        if (!isPlayed(hash) && !isDownloaded(hash)) { if (kind(hash) != null) local.remove(hash); keep(hash, null) }
        tell(again = true)
    }

    private var told: Long? = null
    private suspend fun tell(again: Boolean = false) {
        // (With one that's in memory, "all of the film at once" would go round and round in there.)
        val most = if (free() < SPARE || has { h, k -> k == Kind.MEMORY || k == Kind.DOWNLOAD && isPlayed(h) }) 0L else KEPT
        if (again || most != told) { local.limit(most); told = most }
    }

    /** The server has just begun, without any torrent. */
    suspend fun started(): Unit = lock.withLock { forget(); tell(again = true) }

    /** Its files, from when it was kept on the disk. (The server lets go of them a moment after it was told to.) */
    private suspend fun clear(hash: String) { val dir = of(hash) ?: return; repeat(20) { if (!dir.exists() || dir.deleteRecursively()) return; delay(150) } }

    /** While the server isn't running: only some of what was streamed last stays, for when you go on with it. */
    fun trim(most: Long = if (free() < SPARE) 0 else KEPT) {
        val films = folder.listFiles { f -> f.isDirectory && HASH.matches(f.name) }.orEmpty().map { it to it.walkBottomUp().filter { f -> f.isFile }.toList() }
        var sum = 0L
        for ((dir, files) in films.sortedByDescending { (_, files) -> files.maxOfOrNull { it.lastModified() } ?: 0 }) {
            val size = files.sumOf { it.length() }
            if (sum + size > most) dir.deleteRecursively() else sum += size
        }
    }

    companion object {
        private val HASH = Regex("[0-9a-f]{40}")
        private const val GB = 1L shl 30
        /** Always left free: Windows itself gets into trouble with less. */
        const val SPARE = 10 * GB
        /** What the server keeps by itself of what was streamed. */
        const val KEPT = 2 * GB
        /** A film nobody says the size of. */
        const val USUAL = 8 * GB
        const val LOW = 2 * GB
        const val LOOK_MS = 10_000L
        const val AFTER_MS = 3 * 60_000L
    }
}

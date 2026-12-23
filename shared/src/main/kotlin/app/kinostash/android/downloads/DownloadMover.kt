package app.kinostash.android.downloads

import app.kinostash.android.Core
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Takes downloads from one place to another, one after the other: from the phone to its memory card, say. Each stays
 * where it was, and can be watched there, until all of it is in the new place. Ones that aren't finished carry on there.
 */
class DownloadMover internal constructor(private val scope: CoroutineScope, /** Stops the transfer of one, and keeps others away meanwhile. */ private val alone: suspend (id: String, move: suspend () -> Unit) -> Unit) {
    /** The one that's on its way to [to], and how many come after it. */
    data class Now(val id: String, val to: Place, val done: Long, val total: Long, val left: Int) {
        val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        val percent: Int get() = (progress * 100).toInt()
    }

    /** Why one stays where it is. */
    private enum class Stays { TOO_BIG, NO_ROOM, AWAY, TROUBLE }
    private class CantMove(val why: Stays) : IOException()
    /** You've changed your mind (or deleted it). */
    private class NotAnyMore : IOException()

    private val store get() = OfflineDownloads.store
    private var job: Job? = null
    private var moved = 0
    private val stayed = ArrayList<Stays>()
    private var last: Place? = null

    /** Goes on with the next one (called about once a second). False: there's nothing to move. */
    fun goOn(): Boolean {
        if (job?.isActive == true) return true
        val all = store.items.value.filter { it.moveTo != null }
        if (all.isEmpty()) { report(); return false }
        // First those that can go on downloading there. One that's being watched stays put until it's closed.
        val next = all.sortedBy { !it.status.isActive }.firstOrNull { !OfflineDownloads.isWatched(it.id) } ?: return true
        val to = Place.of(File(next.moveTo!!)).also { last = it }
        job = scope.launch(Dispatchers.IO) {
            try { alone(next.id) { OfflineSubtitles.undisturbed(next.id) { move(next.id, to, all.size - 1) } }; moved++ }
            catch (e: CancellationException) { throw e }
            catch (_: NotAnyMore) {}
            catch (e: Exception) {
                if (e !is CantMove) System.err.println("DownloadMover: ${next.id}: $e")
                stayed += when { e is CantMove -> e.why; !Core.platform.isThere(to.dir) -> Stays.AWAY; StorageGuard.isDiskFull(e) -> Stays.NO_ROOM; else -> Stays.TROUBLE }
                store.update(next.id) { it.copy(moveTo = null) }
            } finally { OfflineDownloads.movingNow(null) }
        }
        return true
    }

    /** Stop for now; the one that was on its way starts over the next time. */
    suspend fun standDown() { job?.let { it.cancel(); withTimeoutOrNull(5_000) { it.join() } } }

    private suspend fun move(id: String, to: Place, left: Int) {
        val from = OfflineDownloads.itemDir(id); val target = File(to.dir, id)
        if (from == target) return store.update(id) { it.copy(moveTo = null) }
        if (!Core.platform.isThere(from) || !Core.platform.isThere(to.dir)) throw CantMove(Stays.AWAY)
        if (!from.exists()) { // Nothing of it is here yet: it just begins there. (Finished, but its file is gone: nothing to move.)
            if (!Core.platform.isThere(from)) throw CantMove(Stays.AWAY) // (taken out this very moment)
            return store.update(id) { it.copy(folder = if (it.status == DownloadStatus.COMPLETED) it.folder else to.dir.path, moveTo = null) }
        }
        // (The film last: with the small things there, nothing is missing once it is.)
        val files = from.walkTopDown().filter { it.isFile }.sortedBy { it.length() }.toList()
        val size = files.sumOf { it.length() }
        if (files.any { it.length() > to.mostPerFile }) throw CantMove(Stays.TOO_BIG)
        OfflineDownloads.movingNow(Now(id, to, 0, size, left))
        Leftovers.keep(target)
        to.dir.mkdirs()
        // On the same drive it's only another name.
        if (target.exists() || !from.renameTo(target)) {
            if (to.free - size < StorageGuard.RESERVE) throw CantMove(Stays.NO_ROOM)
            target.deleteRecursively() // (what was left of an earlier try)
            try { copy(files, from, target, { store.get(id)?.moveTo == to.dir.path }) { OfflineDownloads.movingNow(Now(id, to, it, size, left)) } }
            catch (e: Throwable) { target.deleteRecursively(); throw e }
        }
        // From here on it's the new one that counts, and only then the old one goes.
        Leftovers.expect(from)
        store.update(id) { d -> d.copy(folder = to.dir.path, moveTo = null, filePath = d.filePath?.let { p -> File(target, File(p).toRelativeString(from)).path }) }
        if (store.get(id) == null) Leftovers.remove(target) // deleted meanwhile
        Leftovers.remove(from)
    }

    private suspend fun copy(files: List<File>, from: File, target: File, wanted: () -> Boolean, onBytes: (Long) -> Unit) {
        val me = kotlin.coroutines.coroutineContext.job
        val buf = ByteArray(1 shl 20); var done = 0L; var told = 0L
        for (f in files) {
            val to = File(target, f.toRelativeString(from)).apply { parentFile?.mkdirs() }
            f.inputStream().use { i ->
                FileOutputStream(to).use { o ->
                    while (true) {
                        me.ensureActive(); if (!wanted()) throw NotAnyMore()
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        val now = System.currentTimeMillis(); if (now - told > 300) { told = now; onBytes(done) }
                    }
                    o.flush(); o.fd.sync() // on the card itself, not just on its way there
                }
            }
            if (to.length() != f.length()) throw IOException("${f.name} didn't get there whole")
        }
    }

    /** Says how it went, once all are done. */
    private fun report() {
        val to = last ?: return; val n = moved; val not = stayed.toList()
        last = null; moved = 0; stayed.clear()
        val done = if (n > 0) "$n download${if (n == 1) " is" else "s are"} in the new place now: ${to.name}." else null
        val rest = not.groupBy { it }.maxByOrNull { it.value.size }?.key?.let { why ->
            (if (not.size == 1) "One stays" else "${not.size} stay") + " where " + (if (not.size == 1) "it is" else "they are") + ": " + when (why) {
                Stays.TOO_BIG -> "${to.name} takes files up to 4 GB."
                Stays.NO_ROOM -> "there isn't enough room."
                Stays.AWAY -> "the card or drive isn't there any more."
                Stays.TROUBLE -> "copying ${if (not.size == 1) "it" else "them"} didn't work."
            }
        }
        listOfNotNull(done, rest).joinToString(" ").takeIf { it.isNotEmpty() }?.let { Core.platform.toast(it, long = true) }
    }
}

package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.ProblemLog
import app.kinostash.android.downloads.Segments.Companion.onTheDisk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Puts finished downloads right that turn out to be damaged, one after the other: all of it is compared with the torrent's checksums, and
 * only what's wrong is fetched again, in its place in the file. (Up to 1.32.0 downloads weren't compared with anything; see [Mending].)
 * They can be watched meanwhile, and wait for Wi-Fi like any other download.
 */
class DownloadRepairs internal constructor(
    private val scope: CoroutineScope, private val mayLoad: () -> Boolean,
    /** Keeps others away from its files meanwhile. */
    private val alone: suspend (id: String, repair: suspend () -> Unit) -> Unit,
    private val mending: suspend (DownloadItem, File) -> Mending?,
    /** Its torrent isn't needed any more. */
    private val over: (DownloadItem) -> Unit,
) {
    private val store get() = OfflineDownloads.store
    @Volatile private var job: Job? = null
    @Volatile private var at: String? = null
    private val later = ConcurrentHashMap<String, Long>(); private val tries = ConcurrentHashMap<String, Int>()
    /** To be compared without a word, unless something's wrong with them. */
    private val quietly = ConcurrentHashMap.newKeySet<String>()

    /** Goes on with the next one (called about once a second). False: there's nothing to repair. */
    fun goOn(): Boolean {
        val may = mayLoad() && !OfflineDownloads.streaming.value
        if (job?.isActive == true) { if (!may) job?.cancel(); return true }
        if (!may) quietly.clear() // (nobody waits for that: the next time it's played, then)
        val all = store.items.value.filter { (it.repair || it.id in quietly) && it.status == DownloadStatus.COMPLETED }.ifEmpty { return false }
        val next = all.takeIf { may }?.firstOrNull { it.moveTo == null && !OfflineDownloads.isAway(it) && (later[it.id] ?: 0) <= System.currentTimeMillis() } ?: return true
        at = next.id
        job = scope.launch(Dispatchers.IO) {
            try { alone(next.id) { repair(next) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                System.err.println("DownloadRepairs: ${next.id}: $e")
                ProblemLog.record("Downloads", "Couldn't compare \"${next.title}\" with its checksums${if (store.get(next.id)?.repair == true) " to repair it" else ""}: ${e.message ?: e}", e)
                if (store.get(next.id)?.repair != true) return@launch
                val n = tries.merge(next.id, 1, Int::plus)!!
                if (n >= TRIES) { tries.remove(next.id); done(next.id, maxOf(1, next.damaged)); Core.platform.toast("\"${next.title}\" couldn't be repaired: nobody who shares it can be reached. Another copy may be the better choice.", long = true) }
                else later[next.id] = System.currentTimeMillis() + n * 60_000L
            } finally { quietly -= next.id; store.update(next.id, persist = false) { if (it.repair) it.copy(error = null) else it } }
        }
        return true
    }

    /** Its files are about to go, or to be moved. */
    fun stop(id: String) { if (at == id) job?.cancel() }

    suspend fun standDown() { job?.let { it.cancel(); withTimeoutOrNull(5_000) { it.join() } } }

    /** Compares [id] in the background, and only says something when that was worth it. */
    fun compare(id: String) { quietly += id }

    /** It was asked for again: at once, then. */
    fun tryNow(id: String) { later.remove(id); tries.remove(id) }

    private fun done(id: String, damaged: Int) = store.update(id) { it.copy(repair = false, damaged = damaged, error = null) }

    private suspend fun repair(d: DownloadItem) {
        val file = d.filePath?.let(::File)?.takeIf { it.isFile } ?: return done(d.id, d.damaged)
        fun say(note: String) = store.update(d.id, persist = false) { if (it.repair) it.copy(error = note) else it }
        say(DownloadEngine.CHECKING_NOTE)
        try {
            val m = mending(d, file) ?: throw IOException("Nobody says what's in it")
            m.gently = !d.repair
            coroutineScope {
                val tell = launch { while (true) { delay(500); say(m.left.let { if (it == 0) DownloadEngine.CHECKING_NOTE else DownloadEngine.repairing(it) }) } }
                try { m.everything() } finally { tell.cancel() }
            }
            file.onTheDisk()
            say(d, m)
        } finally { over(d) }
    }

    private fun say(d: DownloadItem, m: Mending) {
        val asked = store.get(d.id)?.repair == true
        tries.remove(d.id)
        done(d.id, if (m.hopeless > 0) m.hopeless else AS_SHARED)
        if (asked || m.mended > 0) Core.platform.toast(when {
            m.hopeless > 0 -> "\"${d.title}\": ${parts(m.hopeless)} couldn't be repaired${if (m.mended > 0) ", ${m.mended} could" else ""}. What came in again was damaged, too."
            m.mended > 0 -> "\"${d.title}\" is repaired: ${parts(m.mended)} fetched again."
            else -> "\"${d.title}\" is exactly what's being shared. If something's wrong with it, it's the release itself: another copy may be better."
        }, long = true)
    }

    private fun parts(n: Int) = if (n == 1) "1 damaged part" else "$n damaged parts"

    companion object {
        /** [DownloadItem.damaged]: it was compared, and is what the others have. */
        const val AS_SHARED = -1
        private const val TRIES = 4
        /** The one that's being worked on. */
        fun now(): DownloadItem? = OfflineDownloads.store.items.value.firstOrNull { it.repair && it.error != null }
    }
}

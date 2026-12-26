package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.Notice
import app.kinostash.android.data.ProblemLog
import app.kinostash.android.downloads.Segments.Companion.onTheDisk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap

/**
 * Checks finished downloads and puts them right, one after the other: all of it is compared with the torrent's checksums, and only what's
 * wrong is fetched again, in its place in the file. That's when a player comes across a damaged place, and when you ask for it. (Up to
 * 1.32.0 downloads weren't compared with anything; see [Mending].) They can be watched meanwhile. What has to be fetched waits for Wi-Fi
 * like any other download; comparing needs nobody, as long as the checksums are here.
 */
class DownloadRepairs internal constructor(
    private val scope: CoroutineScope, private val mayLoad: () -> Boolean,
    /** Keeps others away from its files meanwhile. */
    private val alone: suspend (id: String, repair: suspend () -> Unit) -> Unit,
    /** What its file is compared with, given the pieces that are known to be right. */
    private val mending: suspend (DownloadItem, File, BitSet) -> Mending?,
    /** Gets its torrent going. */
    private val join: suspend (DownloadItem) -> Unit,
    /** Whatever is being fetched for it: no more of that. (A connection that waits for others doesn't notice by itself that it isn't needed any more.) */
    private val hangUp: (id: String) -> Unit,
    /** Its torrent isn't needed any more. */
    private val over: (DownloadItem) -> Unit,
) {
    private val store get() = OfflineDownloads.store
    @Volatile private var job: Job? = null
    @Volatile private var at: String? = null
    /** What it's at needs others. */
    @Volatile private var loads = false
    private val later = ConcurrentHashMap<String, Long>(); private val tries = ConcurrentHashMap<String, Int>()

    /** One that was compared, and has to wait for what's wrong with it: that needn't be found out again (unless the [file] has [changed] since). */
    private class Known(val right: BitSet, file: File) { private val was = mark(file); fun changed(file: File) = was != mark(file); private fun mark(f: File) = f.length() to f.lastModified() }
    private val known = ConcurrentHashMap<String, Known>()

    /** Only what others send helps now, and that has to wait. */
    private class Waits : IOException()

    private fun may() = mayLoad() && !OfflineDownloads.streaming.value

    /** Goes on with the next one (called about once a second). False: there's nothing to do. */
    fun goOn(): Boolean {
        val may = may(); val busy = job?.isCompleted == false
        if (busy && (job?.isCancelled == true || !may && loads)) cancel()
        if (!busy && !may) quietly.clear() // (nobody waits for that: the next time it's played, then)
        val all = store.items.value.filter { (it.repair || it.id in quietly) && it.status == DownloadStatus.COMPLETED }.ifEmpty { return busy }
        val now = System.currentTimeMillis()
        val next = if (busy) null else all.firstOrNull { it.moveTo == null && !OfflineDownloads.isAway(it) && (later[it.id] ?: 0) <= now && (may || !known.containsKey(it.id) && DownloadEngine.hasChecksums(it.id)) }
        for (d in all) if (d.repair && d.id != next?.id && !(busy && d.id == at)) { val why = why(d, busy || next != null, may, now); if (d.error != why) store.update(d.id, persist = false) { it.copy(error = why) } }
        if (next == null) return true
        at = next.id
        job = scope.launch(Dispatchers.IO) {
            try { alone(next.id) { repair(next) } }
            catch (e: CancellationException) { throw e }
            catch (_: Waits) {}
            catch (e: Exception) { ensureActive(); failed(next, e) } // (told to stop, it was hung up on)
            finally { loads = false; quietly -= next.id; store.update(next.id, persist = false) { it.copy(mending = null) } }
        }
        return true
    }

    /** Why nothing is done about [d] at the moment. */
    private fun why(d: DownloadItem, others: Boolean, may: Boolean, now: Long): String {
        val what = if (d.damaged > 0) "Will be repaired" else "Will be checked"
        return when {
            (later[d.id] ?: 0) > now -> "Nobody who shares it can be reached. Next try in ${((later[d.id]!! - now) / 60_000 + 1).let { if (it == 1L) "a minute" else "$it minutes" }}"
            others -> if (d.damaged > 0) "Queued for repair" else "Queued for checking"
            may -> "$what in a moment"
            !Core.platform.isOnline() -> "$what once you're online"
            OfflineDownloads.streaming.value -> "$what after you've finished streaming"
            else -> "$what once you're on Wi‑Fi"
        }
    }

    /** It isn't to go on: its files are about to go or to be moved, or you've changed your mind. */
    fun stop(id: String) { if (at == id) cancel() }

    private fun cancel() { job?.takeIf { !it.isCompleted }?.let { it.cancel(); at?.let(hangUp) } }

    suspend fun standDown() { cancel(); job?.let { withTimeoutOrNull(5_000) { it.join() } } }

    /** It was asked for again: at once, then. */
    fun tryNow(id: String) { later.remove(id); tries.remove(id); known.remove(id) }

    private suspend fun repair(d: DownloadItem) {
        val file = d.filePath?.let(::File)?.takeIf { it.isFile } ?: return store.update(d.id) { it.copy(repair = false, error = null) }
        fun say(m: Mend) = store.update(d.id, persist = false) { if (it.repair) it.copy(mending = m, error = null) else it }
        val right = known.remove(d.id)?.takeUnless { it.changed(file) }?.right ?: BitSet()
        var compared = false; var joined = !DownloadEngine.hasChecksums(d.id)
        say(if (joined) Mend.ASKING else Mend(comparing = true, percent = 0)); loads = joined
        try {
            val m = mending(d, file, right) ?: throw IOException("Nobody says what's in it")
            loads = false
            // The disk isn't kept busy while somebody watches something, or as long as nobody has asked for any of this.
            fun gently() = OfflineDownloads.streaming.value || store.items.value.none { it.repair && it.status == DownloadStatus.COMPLETED }
            m.gently = gently()
            // Of the two pieces it shares with the files next to it, only others can tell whether they're right. If nobody is there, and all
            // the rest is right, that will do.
            fun fine() = m.left == 0 && d.damaged <= 0
            coroutineScope {
                val tell = launch {
                    var told = false
                    while (true) {
                        val now = m.now(); say(now); if (!told) told = tellWatcher(d, now)
                        delay(1_000); m.gently = gently(); if (fine() && m.isAlone()) hangUp(d.id)
                    }
                }
                try {
                    m.compare(); compared = true
                    if (m.open && !(fine() && !may())) {
                        // (Nobody has asked, but now there's something to be done about it. Unless somebody did, and has changed their mind.)
                        if (m.left > 0) store.update(d.id) { if (it.repair || !d.repair) it.copy(damaged = m.left, repair = true) else it }
                        if (!may()) throw Waits()
                        loads = true; joined = true; join(d)
                        try { m.putRight() } catch (e: IOException) { if (!fine()) throw e }
                    }
                } finally { tell.cancel() }
            }
            file.onTheDisk()
            done(d, m)
        } finally {
            if (compared && store.get(d.id)?.repair == true) known[d.id] = Known(right, file)
            // (Not when something begins to stream just now: that may be from the same torrent.)
            if (joined && !OfflineDownloads.streaming.value) over(d)
        }
    }

    /** Somebody watches [d], and it plays on over what's damaged: how long that will be so. True: that's said (or not worth a word). */
    private fun tellWatcher(d: DownloadItem, now: Mend): Boolean {
        if (now.comparing || now.left == null || !OfflineDownloads.isWatched(d.id) || d.id in OfflineDownloads.awaited) return false
        // (When a player came across it, it has said that much.)
        if (now.left >= WORTH_A_WORD) Core.platform.toast((if (d.repair) "" else "This download is damaged in places. ") + "It's being repaired while you watch: ${DownloadStatusText.eta(now.left) ?: "that takes a while"}.", long = true)
        return true
    }

    private fun done(d: DownloadItem, m: Mending) {
        val asked = store.get(d.id)?.repair == true
        tries.remove(d.id)
        store.update(d.id) {
            it.copy(
                repair = false, error = null, mending = null, damaged = if (m.hopeless > 0) m.hopeless else if (m.open) minOf(d.damaged, 0) else AS_SHARED,
                checkedAt = if (asked || m.mended > 0) System.currentTimeMillis() else it.checkedAt, mended = if (asked || m.mended > 0) m.mended else it.mended,
            )
        }
        if (asked || m.mended > 0) when {
            m.hopeless > 0 -> "${parts(m.hopeless)} couldn't be repaired${if (m.mended > 0) ", ${m.mended} could" else ""}. What came in again was damaged, too.".let { report(d, "\"${d.title}\": $it", "Still damaged", it) }
            m.mended > 0 -> report(d, "\"${d.title}\" is repaired: ${parts(m.mended)} fetched again.", "Repaired", "${parts(m.mended)} fetched again")
            else -> "If something looks wrong all the same, it's the release itself: another copy may be better.".let { report(d, "No damage found in \"${d.title}\". $it", "No damage found", it) }
        }
    }

    private fun failed(d: DownloadItem, e: Exception) {
        System.err.println("DownloadRepairs: ${d.id}: $e")
        val now = store.get(d.id)
        ProblemLog.record("Downloads", "Couldn't compare \"${d.title}\" with its checksums${if (now?.repair == true) " to repair it" else ""}: ${e.message ?: e}", e)
        if (now?.repair != true) return
        val n = tries.merge(d.id, 1, Int::plus)!!
        if (n < TRIES) { later[d.id] = System.currentTimeMillis() + n * pauseMs; return }
        tries.remove(d.id); known.remove(d.id)
        store.update(d.id) { it.copy(repair = false, error = null, checkedAt = System.currentTimeMillis(), mended = NOBODY) }
        if (now.damaged > 0) report(d, "\"${d.title}\" couldn't be repaired: nobody who shares it can be reached. Another copy may be the better choice.", "Couldn't be repaired", "Nobody who shares it can be reached. Another copy may be the better choice.")
        else report(d, "\"${d.title}\" couldn't be checked: nobody who shares it can be reached, and only they know what's right.", "Couldn't be checked", "Nobody who shares it can be reached, and only they know what's right.")
    }

    /** You've asked for it: how it turned out is said in the app, or by a notification if you aren't there. */
    private fun report(d: DownloadItem, said: String, title: String, text: String) = Core.platform.report(said, Notice.checked(d, title, text))

    private fun parts(n: Int) = if (n == 1) "1 damaged part" else "$n damaged parts"

    companion object {
        /** [DownloadItem.damaged]: it was compared, and is what the others have. */
        const val AS_SHARED = -1
        /** [DownloadItem.mended]: there was nobody to say what's right. */
        const val NOBODY = -1
        private const val TRIES = 4
        /** (Seconds. Before that's read, it's done.) */
        private const val WORTH_A_WORD = 15
        /** From one try to the next, and longer each time. (Shorter in tests.) */
        internal var pauseMs = 60_000L
        /** To be compared without a word, unless something's wrong with them. (Here, as the downloader may only just be starting.) */
        internal val quietly: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** The one that's being worked on. */
        fun now(): DownloadItem? = OfflineDownloads.store.items.value.firstOrNull { it.repair && it.mending != null && it.status == DownloadStatus.COMPLETED }
    }
}

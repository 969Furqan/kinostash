package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.writeAtomic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** One entry per video watched: powers resume and the "Continue watching" row. Stored locally only. */
data class WatchEntry(
    val videoId: String,
    val metaId: String,
    val type: String,
    val name: String,
    val poster: String?,
    val label: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    /** Watched to the end before, and opened again since. */
    val seen: Boolean = false,
    /** Marked as watched by hand: that says nothing about where you are. */
    val byHand: Boolean = false,
) {
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    /** Enough of it has been seen to go on with. */
    val begun: Boolean get() = !finished && positionMs > 30_000
    // The last 3 minutes (credits) count as done; for a short video (an extra, a short film), its last quarter.
    val finished: Boolean get() = durationMs > 0 && (durationMs - positionMs < minOf(3 * 60_000L, durationMs / 4) || positionMs >= durationMs)
    /** Watched at some time, also while you're in the middle of it once more. */
    val watched: Boolean get() = finished || seen
    /** Nothing of it has been seen: it's the next one, after what was watched on another device. */
    val upNext: Boolean get() = !finished && positionMs in 1 until 1_000
    /** It says where you are in a title. (Something that was only opened for a moment doesn't.) */
    val counts: Boolean get() = begun || upNext || finished && !byHand
    /** Watched, and you're not in the middle of it once more. */
    val over: Boolean get() = watched && !begun
    /** Marked as watched by hand or on another device, rather than played here. */
    val markOnly: Boolean get() = durationMs <= 1

    fun asMark(at: Long = updatedAt, byHand: Boolean = false) = copy(positionMs = 1, durationMs = 1, updatedAt = at, seen = false, byHand = byHand)
}

/** Of a title's entries: the one you're in the middle of. */
fun List<WatchEntry>.current(): WatchEntry? = filter { it.counts }.maxByOrNull { it.updatedAt }?.takeIf { it.begun }

/**
 * Of a show's entries: which of its episodes comes next ([order]: those that are out, in order). It's the first one you haven't
 * watched after the one you watched last, wherever that is; what's only marked by hand doesn't say where you are. Null when
 * you haven't begun, or nothing comes after it.
 */
fun List<WatchEntry>.nextIn(order: List<String>): String? {
    val watched = filter { it.watched }.mapTo(HashSet()) { it.videoId }
    val place = order.withIndex().associate { (i, v) -> v to i }
    val said = filter { it.counts && !it.begun && it.videoId in place }
    val last = said.maxByOrNull { it.updatedAt }
    if (last?.upNext == true && last.videoId !in watched) return last.videoId
    // (Many at the same moment, that's a list that was marked at once: the furthest of them.)
    val at = said.filter { it.updatedAt > last!!.updatedAt - 1_000 }.maxByOrNull { place.getValue(it.videoId) }
    if (at?.upNext == true && at.videoId !in watched) return at.videoId
    val from = at?.let { place.getValue(it.videoId) } ?: order.indexOfLast { it in watched }
    return if (from < 0) null else order.drop(from + 1).firstOrNull { it !in watched }
}

/** [writer]: writes it to the disk. (That of a long list takes a slow device a second, which nobody should have to wait for.) */
class WatchHistory(platform: Platform, private val clock: () -> Long = System::currentTimeMillis, private val writer: Executor = Executor(Runnable::run)) {
    /** What you did with a title here, for your other devices (see [WatchSync]). */
    class Change(
        /** These videos are watched now, or not any more. */
        val marks: Map<String, Boolean> = emptyMap(),
        /** Where you are in it: somewhere else, taken off "Continue watching", or put back there. */
        val place: Place? = null,
    )
    enum class Place { MOVED, PUT_AWAY, BACK }

    var onChange: ((metaId: String, what: Change) -> Unit)? = null
    /** Called once when a video is watched to the end in the player (not when marked by hand). */
    var onFinished: ((WatchEntry) -> Unit)? = null
    private val file = SavedFile(File(platform.profileDir, FILE))
    /** Where you are in what's playing: only this is written every few seconds, and the whole list when something else changes. */
    private val playing = File(platform.profileDir, PLAYING)
    /** Counted up with every change to the list. */
    private val changes = AtomicLong()
    /** (Read when it's needed for the first time, or [ahead] of that by another thread: a long one takes a while.) */
    private val _entries by lazy { MutableStateFlow(load()) }
    val entries: StateFlow<List<WatchEntry>> get() = _entries

    private val _watchedIds by lazy { MutableStateFlow(watchedIn(_entries.value)) }
    /**
     * Video ids marked watched: [isWatched] is a lookup instead of a scan (it runs once per poster).
     * Changes only when something becomes watched or unwatched, not on every resume-point save.
     */
    val watchedIds: StateFlow<Set<String>> get() = _watchedIds

    /** Has it read by the [writer] now, while the rest of the app starts: whoever needs it first waits only for what's left of that. */
    fun ahead() = writer.execute { _watchedIds.value }

    private fun watchedIn(list: List<WatchEntry>) = list.asSequence().filter { it.watched }.map { it.videoId }.toHashSet()

    private fun publish(list: List<WatchEntry>, sameMarks: Boolean = false) {
        _entries.value = list
        if (!sameMarks) _watchedIds.value = watchedIn(list) // (StateFlow skips equal sets)
    }
    private var lastSave = 0L
    /** What's playing, as far as the list on the disk has it. */
    private var ticking: String? = null

    private fun load(): List<WatchEntry> {
        val all = file.load { text -> SavedFile.list(text) { arr, i -> read(arr.getJSONObject(i)) } }.orEmpty()
        // The app didn't get to write the rest of it (it was killed, or the battery ran out).
        val last = if (playing.isFile) runCatching { read(JSONObject(playing.readText())) }.getOrNull() ?: return all else return all
        if (all.any { it.videoId == last.videoId && it.updatedAt > last.updatedAt }) return all // (of the same moment: this one was written after the list)
        changes.incrementAndGet()
        return listOf(last) + all.filterNot { it.videoId == last.videoId }
    }

    private fun read(o: JSONObject) = WatchEntry(
        o.getString("videoId"), o.getString("metaId"), o.getString("type"), o.getString("name"),
        o.optStr("poster"), o.optStr("label"), o.optLong("positionMs"), o.optLong("durationMs"), o.optLong("updatedAt"), o.optBoolean("seen"), o.optBoolean("byHand"),
    )
    private fun json(e: WatchEntry) = JSONObject().put("videoId", e.videoId).put("metaId", e.metaId).put("type", e.type).put("name", e.name)
        .put("poster", e.poster).put("label", e.label).put("positionMs", e.positionMs)
        .put("durationMs", e.durationMs).put("updatedAt", e.updatedAt).apply { if (e.seen) put("seen", true); if (e.byHand) put("byHand", true) }

    fun positionFor(videoId: String): Long = _entries.value.find { it.videoId == videoId }?.takeIf { !it.finished }?.positionMs ?: 0L

    /**
     * What's asked of the history again and again (by every row of Home, say), worked out once for each state of it, and
     * only when somebody asks: on a TV going through some thousand entries takes a while.
     */
    class View(val entries: List<WatchEntry>) {
        private val titles by lazy { entries.groupBy { it.metaId }.values }
        /** What you're in the middle of, the latest first. */
        val going: List<WatchEntry> by lazy { titles.mapNotNull { it.current() }.sortedByDescending { it.updatedAt } }
        /** Of each title what you've last opened of it, the latest first. */
        val latest: List<WatchEntry> by lazy { titles.map { t -> t.maxBy { it.updatedAt } }.sortedByDescending { it.updatedAt } }
        /** Series you've watched an episode of, the latest first, but for those you're in the middle of. */
        val watchedShows: List<String> by lazy {
            val going = going.mapTo(HashSet()) { it.metaId }
            titles.mapNotNull { t -> t.filter { it.type == "series" && it.watched && it.metaId !in going }.maxByOrNull { it.updatedAt } }.sortedByDescending { it.updatedAt }.map { it.metaId }
        }
        /** Changes whenever an episode is watched here or on another device: how many there are, and which ones come next. */
        val episodes: Pair<Int, Set<String>> by lazy { entries.count { it.type == "series" && it.watched } to entries.filter { it.upNext }.mapTo(HashSet()) { it.videoId } }
    }
    @Volatile private var view: View? = null
    fun view(): View {
        val now = _entries.value
        return view?.takeIf { it.entries === now } ?: View(now).also { view = it }
    }

    /** What you're in the middle of, the latest first. */
    fun continueWatching(): List<WatchEntry> = view().going

    /** You're there in it now. (Opening something you've watched doesn't make it unwatched.) */
    @Synchronized
    fun update(entry: WatchEntry, force: Boolean = false) {
        val before = _entries.value.firstOrNull { it.videoId == entry.videoId }
        // A look at something you've watched, or at the next one, changes nothing about where you are.
        if (before != null && (before.upNext || before.finished) && !entry.begun && !entry.finished) return
        val e = entry.copy(seen = !entry.finished && (entry.seen || before?.watched == true))
        publish(trim(listOf(e) + _entries.value.filterNot { it.videoId == e.videoId }), sameMarks = e.watched == (before?.watched ?: false))
        val now = clock()
        val done = e.finished && before?.finished != true
        if (force || done || e.videoId != ticking) { ticking = e.videoId; lastSave = now; save() }
        else { tick.set(e); if (now - lastSave > 10_000) { lastSave = now; writer.execute { flush() } } }
        // Sync on player exit (force) and when an episode becomes watched, not on every progress tick.
        // (Watched to its end once more counts, too: it may have been marked as unwatched on another device meanwhile.)
        if (done || force && e.counts) onChange?.invoke(e.metaId, Change(if (done) mapOf(e.videoId to true) else emptyMap(), Place.MOVED))
        if (done) runCatching { onFinished?.invoke(e) }
    }

    /**
     * Keep every watched mark (long series can have 1000+ episodes), and only cap the in-progress
     * entries used for resume positions.
     */
    private fun trim(list: List<WatchEntry>): List<WatchEntry> {
        if (list.count { !it.watched } <= 500) return list
        val sorted = list.sortedByDescending { it.updatedAt }
        val unfinished = sorted.filterNot { it.watched }.take(500).toSet()
        return sorted.filter { it.watched || it in unfinished }
    }

    fun isWatched(videoId: String) = videoId in _watchedIds.value

    /** What you've opened, the latest first. */
    fun opened(): List<WatchEntry> = _entries.value.filterNot { it.upNext }.sortedByDescending { it.updatedAt }

    /** Mark videos as watched (a finished history entry) or not watched (entry removed). */
    @Synchronized
    fun setWatched(items: List<WatchEntry>, watched: Boolean) {
        val ids = items.map { it.videoId }.toSet()
        val now = clock()
        val rest = _entries.value.filterNot { it.videoId in ids }
        val had = _entries.value.filter { it.videoId in ids }.associateBy { it.videoId }
        // The one you're in the middle of is as good as watched to its end; the others say nothing about where you are.
        val at = items.map { it.metaId }.distinct().mapNotNullTo(HashSet()) { of(it).current()?.videoId }
        publish(if (watched) (rest + items.mapIndexed { i, e ->
            val old = had[e.videoId]
            if (old != null && old.over) old else if (old != null && old.videoId in at) old.copy(positionMs = old.durationMs, updatedAt = now - i, seen = false) else e.asMark(now - i, byHand = true)
        }).sortedByDescending { it.updatedAt } else rest)
        save()
        items.groupBy { it.metaId }.forEach { (id, l) -> onChange?.invoke(id, Change(l.associate { it.videoId to watched })) }
    }

    /** Take a title off "Continue watching": drops its resume points, keeps what's marked watched. */
    @Synchronized
    fun dismissContinue(metaId: String): List<WatchEntry> {
        val (gone, kept) = _entries.value.partition { it.metaId == metaId && !it.finished && !it.upNext }
        if (gone.isEmpty()) return gone
        // (The episode you were at is still the one that comes next, from its beginning.)
        val at = of(metaId).current()?.takeIf { it.type != "movie" && !it.seen }?.copy(positionMs = 1)
        publish(kept.filterNot { it.videoId == at?.videoId } + gone.filter { it.seen }.map { it.asMark() } + listOfNotNull(at))
        save()
        onChange?.invoke(metaId, Change(place = Place.PUT_AWAY))
        return gone
    }

    /** Put back entries [dismissContinue] took off (undo); newer entries for the same videos win. */
    @Synchronized
    fun restore(entries: List<WatchEntry>) {
        if (entries.isEmpty()) return
        val newer = _entries.value.filter { have -> entries.any { it.videoId == have.videoId && !((have.markOnly || have.upNext) && have.updatedAt <= it.updatedAt) } }.map { it.videoId }.toSet()
        // (One may have been marked as watched on another device meanwhile.)
        val back = entries.filterNot { it.videoId in newer }.map { if (isWatched(it.videoId) && !it.finished) it.copy(seen = true) else it }; val ids = back.map { it.videoId }.toSet()
        publish(trim(_entries.value.filterNot { it.videoId in ids } + back))
        save()
        back.map { it.metaId }.distinct().forEach { onChange?.invoke(it, Change(place = Place.BACK)) }
    }

    /**
     * What you did with a title on your other devices: [watched] (as marks, with their time), [unwatched] (as of [asOf]), where
     * you are in it ([place]), and that nothing of it is left to go on with from up to [putAway] on. Returns whether that was any news.
     */
    @Synchronized
    fun fromElsewhere(metaId: String, watched: List<WatchEntry>, unwatched: Set<String>, place: WatchEntry?, putAway: Long?, asOf: Long = Long.MAX_VALUE): Boolean {
        val mine = _entries.value.filter { it.metaId == metaId }.associateByTo(LinkedHashMap()) { it.videoId }
        val before = mine.values.toList()
        for (m in watched) {
            val e = mine[m.videoId]
            // (You've gone on with it here since then: it's watched, and you're in the middle of it once more.)
            mine[m.videoId] = if (e != null && !e.finished && e.updatedAt > m.updatedAt) e.copy(seen = true)
                else if (e?.finished == true && !(e.markOnly && m.updatedAt < e.updatedAt)) e else m
        }
        for (v in unwatched) mine[v]?.let { e -> if (e.begun && e.updatedAt > asOf) mine[v] = e.copy(seen = false) else mine.remove(v) }
        if (putAway != null) mine.values.filter { !it.finished && it.updatedAt <= putAway }.forEach { e -> if (e.seen) mine[e.videoId] = e.asMark() else mine.remove(e.videoId) }
        if (place != null) mine[place.videoId].let { e ->
            if (e != null && e.counts && e.updatedAt >= place.updatedAt) return@let
            // (The next one there, and you had begun with it here: that's where it goes on.)
            mine[place.videoId] = if (place.upNext && e?.begun == true) e.copy(updatedAt = place.updatedAt)
                else place.copy(seen = !place.finished && e?.watched == true, label = e?.label ?: place.label)
        }
        val after = mine.values.toList()
        if (after.toSet() == before.toSet()) return false
        publish(trim(_entries.value.filterNot { it.metaId == metaId } + after))
        if (holding > 0) unsaved = true else save()
        return true
    }

    fun of(metaId: String): List<WatchEntry> = _entries.value.filter { it.metaId == metaId }
    fun has(metaId: String): Boolean = _entries.value.any { it.metaId == metaId }

    private var holding = 0
    private var unsaved = false

    /** Many titles at once ([fromElsewhere]): the file is written when they're all in, and not for each of them. (What you do here meanwhile is written at once.) */
    suspend fun <T> together(block: suspend () -> T): T {
        synchronized(this) { holding++ }
        try { return block() } finally { synchronized(this) { if (--holding == 0 && unsaved) save() }; flush() }
    }

    private fun save() {
        unsaved = false
        changes.incrementAndGet()
        writer.execute { flush() }
    }

    private val disk = Any()
    private var saved = 0L
    private val tick = AtomicReference<WatchEntry?>()

    /** Everything that's new is on the disk once this returns. (Several changes in a row are written once.) [whole]: all of it in the list, nothing next to it. */
    fun flush(whole: Boolean = false) = synchronized(disk) {
        val upTo = changes.get(); val place = tick.getAndSet(null)
        if (saved != upTo || whole && (place != null || playing.isFile)) {
            file.save(_entries.value, ::json); saved = upTo
            playing.delete()
        } else if (place != null) runCatching { playing.writeAtomic(json(place).toString()) }
        Unit
    }

    companion object {
        const val FILE = "watch_history.json"
        const val PLAYING = "watching.json"
    }
}

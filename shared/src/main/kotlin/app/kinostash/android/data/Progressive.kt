package app.kinostash.android.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Results so far from several addons; [complete] once every addon has answered or timed out.
 * [failed]: the sources (by name) that gave up or broke, so a screen can say which are missing.
 */
data class Partial<T>(val items: List<T>, val complete: Boolean, val failed: List<String> = emptyList())

/**
 * Ask every source at once and emit the merged results after each answer, so the first addon to
 * reply shows on screen instead of everyone waiting for the slowest. Results keep source order
 * (so sections don't jump around), and a source that takes longer than [timeoutMs] (or
 * [timeoutFor] it, when given: slow addons get longer) is skipped. Sources that fail or time out
 * are listed in [Partial.failed] by [name], when given.
 */
fun <S, R, T> fanOut(
    sources: List<S>,
    timeoutMs: Long,
    fetch: suspend (S) -> R?,
    merge: (List<R>) -> List<T>,
    name: ((S) -> String)? = null,
    timeoutFor: ((S) -> Long)? = null,
): Flow<Partial<T>> = channelFlow {
    if (sources.isEmpty()) { send(Partial(emptyList(), true)); return@channelFlow }
    val results = arrayOfNulls<Any?>(sources.size)
    val failed = BooleanArray(sources.size)
    val lock = Mutex()
    var left = sources.size
    sources.forEachIndexed { i, s ->
        launch {
            val r = withTimeoutOrNull(timeoutFor?.invoke(s) ?: timeoutMs) { runCatching { fetch(s) }.map { Answered(it) }.getOrNull() }
            lock.withLock {
                results[i] = r?.value
                failed[i] = r == null
                left--
                @Suppress("UNCHECKED_CAST")
                val failedNames = if (name == null) emptyList() else sources.filterIndexed { j, _ -> failed[j] }.map(name).distinct()
                send(Partial(merge(results.filterNotNull() as List<R>), left == 0, failedNames))
            }
        }
    }
}

/**
 * The first non-null answer in source order, for things only one source needs to give (a title's
 * details). Starts with the first source and brings in the next one when the one before fails,
 * has nothing, or hasn't answered within [hedgeMs]. An earlier source's answer is preferred: a
 * later answer is used once every source before it is done, or once it has waited [hedgeMs] more
 * for them. Whatever is still running is cancelled once there's an answer.
 */
suspend fun <S, R : Any> firstInOrder(sources: List<S>, hedgeMs: Long, fetch: suspend (S) -> R?): R? = coroutineScope {
    val n = sources.size
    if (n == 0) return@coroutineScope null
    val results = arrayOfNulls<Any?>(n)
    val done = BooleanArray(n)
    val doneAt = LongArray(n)
    val finished = Channel<Int>(Channel.UNLIMITED)
    val jobs = ArrayList<Job>()
    var lastStart = 0L
    fun now() = System.currentTimeMillis()
    fun startNext() {
        val i = jobs.size
        lastStart = now()
        jobs += launch { results[i] = runCatching { fetch(sources[i]) }.getOrNull(); finished.send(i) }
    }
    startNext()
    while (true) {
        val pick = (0 until jobs.size).firstOrNull { done[it] && results[it] != null }
        if (pick != null && ((0 until pick).all { done[it] } || now() - doneAt[pick] >= hedgeMs)) {
            jobs.forEach { it.cancel() }
            @Suppress("UNCHECKED_CAST")
            return@coroutineScope results[pick] as R
        }
        if (jobs.size == n && done.all { it }) return@coroutineScope null
        // Everything started so far has finished with nothing: ask the next one straight away.
        if (jobs.size < n && (0 until jobs.size).all { done[it] }) { startNext(); continue }
        // Wait for an answer, the moment to bring in the next source, or the end of a later answer's wait.
        val wakeAt = listOfNotNull(if (jobs.size < n) lastStart + hedgeMs else null, pick?.let { doneAt[it] + hedgeMs }).minOrNull()
        val i = if (wakeAt == null) finished.receive() else finished.within(wakeAt - now())
        if (i != null) { done[i] = true; doneAt[i] = now() }
        else if (jobs.size < n && now() >= lastStart + hedgeMs) startNext()
    }
    @Suppress("UNREACHABLE_CODE")
    null
}

/**
 * The results to act on now: all of them, or, while some sources are still at it, those that are in
 * once the rest have had a fair wait, so one that hangs doesn't hold everything up. [waitMs] says how
 * long that is for the results so far, counted from [since] (when the sources were asked): null when
 * there's nothing to act on yet, 0 when there's no need to wait. Answers often come in together, so
 * after the first ones there's always [moreMs] for others.
 */
suspend fun <T> Flow<Partial<T>>.settle(since: Long, moreMs: Long = 500, waitMs: (List<T>) -> Long?): Partial<T> = coroutineScope {
    val updates = Channel<Partial<T>>(Channel.CONFLATED)
    val asking = launch { try { collect { updates.send(it) } } finally { updates.close() } }
    var got = Partial<T>(emptyList(), complete = false)
    var firstAt = 0L
    try {
        while (!got.complete) {
            val wait = waitMs(got.items)
            val next = if (wait == null) updates.receiveCatching() else {
                val now = System.currentTimeMillis()
                if (wait <= 0) break
                if (firstAt == 0L) firstAt = now
                withTimeoutOrNull((maxOf(since + wait, firstAt + moreMs) - now).coerceAtLeast(0)) { updates.receiveCatching() }
            }
            got = next?.getOrNull() ?: break // waited long enough, or nothing more is coming
        }
    } finally { asking.cancel() }
    got
}

/**
 * The next thing that comes in, or null if nothing does for [ms]. A receive() inside withTimeoutOrNull isn't the same: what comes in at the very
 * moment the time is up is taken out of the channel, and then nobody gets it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T> ReceiveChannel<T>.within(ms: Long): T? = select { onReceive { it }; onTimeout(ms.coerceAtLeast(0)) { null } }

/** A source answered (possibly with nothing), as opposed to failing or timing out. */
private class Answered<R>(val value: R?)

/**
 * Recent result sets by key. A request already running is shared rather than started again (a
 * prefetch and the screen asking for the same streams), and finished results are reused for
 * [ttlMs]. Empty results are never reused, so a failed lookup is retried next time.
 */
class ProgressiveCache<T>(
    private val scope: CoroutineScope,
    private val max: Int,
    private val ttlMs: Long,
    /** How long results that are missing a failed source are reused: shorter, so it's asked again soon. */
    private val partialTtlMs: Long = minOf(ttlMs, 2 * 60_000L),
) {
    private class Run<T>(val at: Long, val flow: StateFlow<Partial<T>>)
    private val runs = object : LinkedHashMap<String, Run<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Run<T>>?) = size > max
    }

    private fun usable(r: Run<T>?, now: Long): Boolean {
        if (r == null) return false
        val v = r.flow.value
        if (v.complete && v.items.isEmpty()) return false
        return now - r.at < (if (v.complete && v.failed.isNotEmpty()) partialTtlMs else ttlMs)
    }

    /**
     * Results for [key]: the cached ones at once, or [start]'s as they arrive. Ends when complete.
     * [fresh]: ask again even if there are recent results ("Try again"), unless a run is still going.
     */
    fun get(key: String, fresh: Boolean = false, start: () -> Flow<Partial<T>>): Flow<Partial<T>> {
        val run = synchronized(runs) {
            val now = System.currentTimeMillis()
            runs[key]?.takeIf { usable(it, now) && !(fresh && it.flow.value.complete) }
                ?: Run(now, start().stateIn(scope, SharingStarted.Eagerly, Partial(emptyList(), false))).also { runs[key] = it }
        }
        return run.flow.transformWhile { emit(it); !it.complete }
    }

    /** How asking for [key] ended, if it has: what came in, and who's missing. */
    fun ended(key: String): Partial<T>? = synchronized(runs) { runs[key] }?.flow?.value?.takeIf { it.complete }

    /** More came in for [key] after it had [ended] with [before]: that's what there is from now on (unless it was asked for afresh meanwhile). */
    fun add(key: String, before: Partial<T>, now: Partial<T>) = synchronized(runs) {
        if (runs[key]?.flow?.value === before) runs[key] = Run(System.currentTimeMillis(), MutableStateFlow(now))
    }

    /** When the sources were asked for [key]'s results, if they were. */
    fun askedAt(key: String): Long? = synchronized(runs) { runs[key]?.at }

    /** Finished results for [key], if there are fresh ones. */
    fun peek(key: String): List<T>? = synchronized(runs) {
        runs[key]?.takeIf { usable(it, System.currentTimeMillis()) && it.flow.value.complete }?.flow?.value?.items
    }

    /** What there is for [key] at this moment, however old or unfinished, if anything: to show until [get] has more. */
    fun latest(key: String): Partial<T>? = synchronized(runs) { runs[key] }?.flow?.value?.takeIf { it.items.isNotEmpty() }

    /** Forget every result, those still coming in too: the next request asks again. */
    fun clear() = synchronized(runs) { runs.clear() }

    /** Start fetching [key] in the background if it isn't cached or running. */
    fun prefetch(key: String, start: () -> Flow<Partial<T>>) { scope.launch { get(key, start = start).collect {} } }
}

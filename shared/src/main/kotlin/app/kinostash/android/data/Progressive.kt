package app.kinostash.android.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Results so far from several addons; [complete] once every addon has answered or timed out. */
data class Partial<T>(val items: List<T>, val complete: Boolean)

/**
 * Ask every source at once and emit the merged results after each answer, so the first addon to
 * reply shows on screen instead of everyone waiting for the slowest. Results keep source order
 * (so sections don't jump around), and a source that takes longer than [timeoutMs] is skipped.
 */
fun <S, R, T> fanOut(sources: List<S>, timeoutMs: Long, fetch: suspend (S) -> R?, merge: (List<R>) -> List<T>): Flow<Partial<T>> = channelFlow {
    if (sources.isEmpty()) { send(Partial(emptyList(), true)); return@channelFlow }
    val results = arrayOfNulls<Any?>(sources.size)
    val lock = Mutex()
    var left = sources.size
    sources.forEachIndexed { i, s ->
        launch {
            val r = withTimeoutOrNull(timeoutMs) { runCatching { fetch(s) }.getOrNull() }
            lock.withLock {
                results[i] = r
                left--
                @Suppress("UNCHECKED_CAST")
                send(Partial(merge(results.filterNotNull() as List<R>), left == 0))
            }
        }
    }
}

/**
 * Recent result sets by key. A request already running is shared rather than started again (a
 * prefetch and the screen asking for the same streams), and finished results are reused for
 * [ttlMs]. Empty results are never reused, so a failed lookup is retried next time.
 */
class ProgressiveCache<T>(private val scope: CoroutineScope, private val max: Int, private val ttlMs: Long) {
    private class Run<T>(val at: Long, val flow: StateFlow<Partial<T>>)
    private val runs = object : LinkedHashMap<String, Run<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Run<T>>?) = size > max
    }

    private fun usable(r: Run<T>?, now: Long) = r != null && now - r.at < ttlMs && !(r.flow.value.complete && r.flow.value.items.isEmpty())

    /** Results for [key]: the cached ones at once, or [start]'s as they arrive. Ends when complete. */
    fun get(key: String, start: () -> Flow<Partial<T>>): Flow<Partial<T>> {
        val run = synchronized(runs) {
            val now = System.currentTimeMillis()
            runs[key]?.takeIf { usable(it, now) }
                ?: Run(now, start().stateIn(scope, SharingStarted.Eagerly, Partial(emptyList(), false))).also { runs[key] = it }
        }
        return run.flow.transformWhile { emit(it); !it.complete }
    }

    /** Finished results for [key], if there are fresh ones. */
    fun peek(key: String): List<T>? = synchronized(runs) {
        runs[key]?.takeIf { usable(it, System.currentTimeMillis()) && it.flow.value.complete }?.flow?.value?.items
    }

    /** Start fetching [key] in the background if it isn't cached or running. */
    fun prefetch(key: String, start: () -> Flow<Partial<T>>) { scope.launch { get(key, start).collect {} } }
}

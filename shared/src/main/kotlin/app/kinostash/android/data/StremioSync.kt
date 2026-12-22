package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.platform.Platform
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps this device and your Stremio account in step, reliably and cheaply:
 *  - Changes made here (library adds and removals, watched marks, resume points) go into an outbox
 *    that's kept until Stremio has them, so nothing is lost while offline, and a title removed
 *    offline doesn't come back from the account.
 *  - Each sync asks Stremio only when each title last changed, and fetches just the changed ones.
 *  - It runs at start, when the app comes back to the front, and every few minutes while open.
 */
class StremioSync(platform: Platform, private val account: StremioAccount, private val library: Library, private val watch: WatchSync) {
    private val prefs = platform.prefs("stremio_sync")
    private val mutex = Mutex()

    data class Status(val lastSync: Long = 0, val syncing: Boolean = false, val pending: Int = 0, val error: String? = null, val changed: Int = 0)
    private val _status = MutableStateFlow(Status(lastSync = prefs.getLong("last_sync", 0)))
    val status: StateFlow<Status> = _status

    // --- Outbox ------------------------------------------------------------------------------

    /** Library changes not yet on Stremio: id -> (item, added). */
    private val libOut: MutableMap<String, Pair<LibraryItem, Boolean>> = loadLib()
    /** Titles whose watched state / resume point still has to be sent. */
    private val watchOut: MutableSet<String> = loadWatch()

    private fun loadLib(): MutableMap<String, Pair<LibraryItem, Boolean>> = runCatching {
        val o = JSONObject(prefs.getString("out_lib", null) ?: "{}")
        o.keys().asSequence().associateWith { k ->
            val e = o.getJSONObject(k)
            LibraryItem(k, e.getString("type"), e.optString("name"), e.optString("poster").takeIf { it.isNotBlank() }, e.optLong("addedAt")) to e.getBoolean("added")
        }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun loadWatch(): MutableSet<String> = runCatching {
        val a = JSONArray(prefs.getString("out_watch", null) ?: "[]")
        (0 until a.length()).map { a.getString(it) }.toMutableSet()
    }.getOrDefault(mutableSetOf())

    private fun saveOutbox() {
        val o = JSONObject()
        synchronized(libOut) {
            libOut.forEach { (k, v) ->
                o.put(k, JSONObject().put("type", v.first.type).put("name", v.first.name).put("poster", v.first.poster ?: "").put("addedAt", v.first.addedAt).put("added", v.second))
            }
        }
        val w = synchronized(watchOut) { JSONArray(watchOut.toList()) }
        prefs.edit().putString("out_lib", o.toString()).putString("out_watch", w.toString()).apply()
        _status.value = _status.value.copy(pending = pendingCount())
    }

    private fun pendingCount() = synchronized(libOut) { libOut.size } + synchronized(watchOut) { watchOut.size }

    /** A title added to or removed from the library here: send it now, or with the next sync. */
    fun libraryChanged(item: LibraryItem, added: Boolean) {
        if (!account.isSignedIn) return
        synchronized(libOut) { libOut[item.id] = item to added }
        saveOutbox()
        // Under the sync's lock: a sync running now can't apply an older copy over this change.
        Core.appScope.launch { mutex.withLock { runCatching { flush() } } }
    }

    /** Watched state of [metaId] still has to be sent: with the next sync, unless it's [sentWatch] before. */
    fun queueWatch(metaId: String) {
        if (!account.isSignedIn) return
        synchronized(watchOut) { watchOut += metaId }
        saveOutbox()
    }

    fun sentWatch(metaId: String) {
        if (synchronized(watchOut) { watchOut.remove(metaId) }) saveOutbox()
    }

    /**
     * Send what's waiting. One that fails stays queued and the rest still go (one bad title mustn't
     * stop the whole sync). Returns the first error, if any.
     */
    private suspend fun flush(): Throwable? {
        var firstError: Throwable? = null
        val lib = synchronized(libOut) { libOut.toMap() }
        for ((id, v) in lib) {
            runCatching { account.pushLibrary(v.first, removed = !v.second) }
                .onSuccess { synchronized(libOut) { if (libOut[id] == v) libOut.remove(id) } } // unless it changed again meanwhile
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; firstError = firstError ?: it }
            saveOutbox()
        }
        val w = synchronized(watchOut) { watchOut.toList() }
        for (id in w) {
            runCatching { watch.push(id) }
                .onSuccess { synchronized(watchOut) { watchOut.remove(id) } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; firstError = firstError ?: it }
            saveOutbox()
        }
        return firstError
    }

    // --- Sync --------------------------------------------------------------------------------

    /** When each item last changed on Stremio, as of the last sync. */
    private fun knownTimes(): MutableMap<String, Long> = runCatching {
        val o = JSONObject(prefs.getString("mtimes", null) ?: "{}")
        o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun saveTimes(m: Map<String, Long>) = prefs.edit().putString("mtimes", JSONObject(m as Map<*, *>).toString()).apply()

    /** Sync both ways now. [full]: fetch every title, not just the changed ones. Returns titles changed here. */
    suspend fun syncNow(full: Boolean = false): Int {
        if (!account.isSignedIn) return 0
        return mutex.withLock {
            _status.value = _status.value.copy(syncing = true, error = null)
            try {
                val sendError = flush() // what couldn't be sent stays queued; still bring in what changed there
                val known = if (full) mutableMapOf() else knownTimes()
                val meta = runCatching { account.libraryMeta() }.getOrNull()
                val objs = if (meta == null) account.allLibraryItems() // older API: everything
                    else account.libraryItems(changedIds(meta, known))
                // Local changes still waiting win over what the account says.
                val waiting = synchronized(libOut) { libOut.keys.toSet() }
                val (items, removed) = account.snapshotOf(objs.filter { it.optString("_id") !in waiting })
                var changed = library.applyRemote(items, removed)
                val (watchChanged, failed) = watch.pullDetailed(objs)
                changed += watchChanged
                // Titles that couldn't be applied keep their old time, so the next sync looks at them again.
                if (meta != null) saveTimes(meta.filterKeys { it !in failed } + known.filterKeys { it in failed })
                val now = System.currentTimeMillis()
                prefs.edit().putLong("last_sync", now).apply()
                _status.value = Status(lastSync = now, pending = pendingCount(), changed = changed, error = sendError?.let { "Some changes are waiting to be sent: ${it.message}" })
                changed
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _status.value = _status.value.copy(syncing = false, pending = pendingCount(), error = t.message ?: "Couldn't reach Stremio")
                throw t
            }
        }
    }

    private var lastRequest = 0L

    /** Sync soon, unless one ran in the last minute (app back in front, network back…). */
    fun request() {
        if (!account.isSignedIn) return
        val now = System.currentTimeMillis()
        if (now - lastRequest < MIN_GAP_MS || mutex.isLocked) return
        lastRequest = now
        Core.appScope.launch { runCatching { syncNow() } }
    }

    private var loop: Job? = null

    /** Sync now and then every few minutes while the app runs. */
    fun start() {
        if (loop?.isActive == true) return
        loop = Core.appScope.launch {
            while (isActive) {
                if (account.isSignedIn) { lastRequest = System.currentTimeMillis(); runCatching { syncNow() } }
                delay(INTERVAL_MS)
            }
        }
    }

    /** Signed out: forget what's waiting and what was synced. */
    fun reset() {
        synchronized(libOut) { libOut.clear() }
        synchronized(watchOut) { watchOut.clear() }
        prefs.edit().clear().apply()
        _status.value = Status()
    }

    companion object {
        const val INTERVAL_MS = 10 * 60_000L
        const val MIN_GAP_MS = 60_000L

        /** Items changed (or new) since [known]. */
        fun changedIds(meta: Map<String, Long>, known: Map<String, Long>): List<String> =
            meta.filter { (id, t) -> known[id] != t }.keys.toList()
    }
}

package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps this device and your Stremio account in step, reliably and cheaply:
 *  - What's done here (titles added to the library and taken out, and what [WatchSync] notes) waits until the account has
 *    it, so nothing is lost while offline, and a title removed offline doesn't come back from the account.
 *  - Each sync asks only when each title last changed there, and fetches just the changed ones.
 *  - A title is always asked for before it's written, and written once for everything that's new about it.
 *  - It runs at start, when the app comes back to the front, and every few minutes while open. A page that's opened asks
 *    for its title ([look]).
 */
class StremioSync(
    platform: Platform, private val account: StremioAccount, private val library: Library, private val watch: WatchSync, private val history: WatchHistory,
    private val scope: CoroutineScope, private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = platform.prefs("stremio_sync")
    private val mutex = Mutex()

    data class Status(val lastSync: Long = 0, val syncing: Boolean = false, val pending: Int = 0, val error: String? = null, val changed: Int = 0)
    private val _status = MutableStateFlow(Status(lastSync = prefs.getLong("last_sync", 0)))
    val status: StateFlow<Status> = _status

    // --- What's done here ---------------------------------------------------------------------------

    /** Library changes the account doesn't have yet: id -> (item, added). */
    private val libOut: MutableMap<String, Pair<LibraryItem, Boolean>> = loadLib()

    private fun loadLib(): MutableMap<String, Pair<LibraryItem, Boolean>> = runCatching {
        val o = JSONObject(prefs.getString("out_lib", null) ?: "{}")
        o.keys().asSequence().associateWith { k ->
            val e = o.getJSONObject(k)
            LibraryItem(k, e.getString("type"), e.optString("name"), e.optString("poster").takeIf { it.isNotBlank() }, e.optLong("addedAt")) to e.getBoolean("added")
        }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun saveOutbox() {
        val o = JSONObject()
        synchronized(libOut) {
            libOut.forEach { (k, v) ->
                o.put(k, JSONObject().put("type", v.first.type).put("name", v.first.name).put("poster", v.first.poster ?: "").put("addedAt", v.first.addedAt).put("added", v.second))
            }
        }
        prefs.edit().putString("out_lib", o.toString()).apply()
        tellPending()
    }

    /** Titles with something the account doesn't have yet. */
    val waiting: Set<String> get() = synchronized(libOut) { libOut.keys.toSet() } + watch.waiting
    private fun tellPending() { _status.value = _status.value.copy(pending = waiting.size) }

    /** A title added to or removed from the library here: sent now, or with the next sync. */
    fun libraryChanged(item: LibraryItem, added: Boolean) {
        if (!account.isSignedIn || OwnLinks.onlyHere(item.id)) return
        synchronized(libOut) { libOut[item.id] = item to added }
        saveOutbox()
        scope.launch { trySend(item.id) }
    }

    private val soon = mutableMapOf<String, Job>()

    /** Something was watched or marked here: sent in a moment, in case more comes. */
    fun watched(id: String, what: WatchHistory.Change) {
        if (!watch.note(id, what)) return
        tellPending()
        synchronized(soon) {
            soon.remove(id)?.cancel()
            soon[id] = scope.launch {
                delay(3_000)
                synchronized(soon) { if (soon[id] === coroutineContext[Job]) soon.remove(id) }
                trySend(id)
            }
        }
    }

    /** The app is closing: what waits for its moment goes now. Comes back once it's sent, or after [withinMs]. */
    fun sendNow(withinMs: Long = 3_000) {
        val all = synchronized(soon) { soon.keys.toList().also { soon.values.forEach(Job::cancel); soon.clear() } }
        // (Not a part of what waits here: a request that hangs couldn't be given up on.)
        val sending = all.map { scope.launch { trySend(it) } }
        runBlocking { withTimeoutOrNull(withinMs) { sending.joinAll() } }
    }

    private suspend fun trySend(id: String) { runCatching { send(id) }.onFailure { if (it is CancellationException) throw it } }

    /** What's new about this title here goes to the account, and the other way round. */
    suspend fun send(id: String) { val began = era; if (account.isSignedIn) bringTogether(id, account.libraryItem(id), began) }

    // --- One title ------------------------------------------------------------------------------------

    /** Counted up when somebody signs in or out: what was begun with the account before must not go to this one. */
    @Volatile private var era = 0
    private class AccountChanged : java.io.IOException("Somebody else signed in meanwhile")
    private fun still(began: Int) { if (began != era) throw AccountChanged() }

    private val locks = ConcurrentHashMap<String, Mutex>()
    /** The version of a title this device sent last, and what it says. */
    private val wrote = ConcurrentHashMap<String, Long>()
    private val said = ConcurrentHashMap<String, Int>()
    private fun gist(o: JSONObject) = listOf("removed", "temp").map(o::optBoolean).hashCode() * 31 + o.optJSONObject("state").let { s -> listOf("watched", "timesWatched", "video_id", "timeOffset", "lastWatched").map { s?.optString(it) } }.hashCode()
    private class LibSent(val item: LibraryItem, val added: Boolean, val version: Long, val times: Int)
    private val libSent = ConcurrentHashMap<String, LibSent>()

    private fun version(o: JSONObject?) = o?.let { StremioAccount.timeIn(it, "_mtime") } ?: 0L

    /**
     * Returns whether anything of it was new here, and whether all of it could be told. That it's done is noted in the end,
     * or with [after]: only what's been saved here is done, in case the app is killed.
     */
    private suspend fun bringTogether(id: String, asked: JSONObject?, began: Int, thorough: Boolean = false, after: MutableCollection<() -> Unit>? = null): Pair<Boolean, Boolean> = locks.getOrPut(id) { Mutex() }.withLock {
        still(began)
        // (Sent from here since it was asked for.)
        val there = if ((wrote[id] ?: 0) > version(asked)) account.libraryItem(id) else asked
        val lost = lost(id, there)
        val wish = synchronized(libOut) { libOut[id] }
        val lib = wish ?: lost?.let { it.item to it.added }
        // (In a sync the whole library has come in at once already.)
        still(began)
        if (there != null && lib == null && (after == null || there !== asked)) bringLibrary(listOf(there))
        val o = if (watch.concerns(id, there)) watch.settle(id, there, lib?.first, thorough) else null
        var out = o?.send
        if (lib != null) {
            val (item, added) = lib
            val now = out ?: there
            if (now == null && added || now != null && (now.optBoolean("removed") == added || added && now.optBoolean("temp"))) {
                out = (now?.let { JSONObject(it.toString()) } ?: account.newLibraryItem(item)).put("removed", !added)
                // (Taken out of the library, but still being watched: Stremio keeps it for that.)
                if (added || !out.optBoolean("temp")) out.put("temp", false)
            }
        }
        still(began)
        if (out != null) {
            val stamp = account.stamp(version(there))
            account.putLibraryItem(out.put("_mtime", java.time.Instant.ofEpochMilli(stamp).toString()))
            still(began)
            wrote[id] = stamp; said[id] = gist(out); remember(id, stamp); check(id)
            if (lib != null) libSent[id] = LibSent(lib.first, lib.second, stamp, 1 + (if (wish == null) lost?.times ?: 0 else 0))
        }
        val now = if (out != null) wrote.getValue(id) else version(there)
        val done = { o?.done?.invoke(now); Unit }
        if (after != null) after += done else { if (o?.news == true) history.flush(); done() }
        if (wish != null) { synchronized(libOut) { if (libOut[id] == wish) libOut.remove(id) }; saveOutbox() } else tellPending() // unless it changed again meanwhile
        (o?.news ?: false) to !(o?.again ?: false)
    }

    /** Another device wrote at the same moment as this one, without knowing: what was sent goes once more. */
    private fun lost(id: String, there: JSONObject?): LibSent? = libSent[id]?.takeIf { there != null && version(there) != it.version && kotlin.math.abs(version(there) - it.version) < 30_000 && it.times < 5 }

    private val unsure = ConcurrentHashMap.newKeySet<String>()
    private var checking: Job? = null

    /**
     * Two devices that write at the same moment (both online again, say) don't know of each other, and the second one's
     * version is all that's left. So a moment later it's looked at once more.
     */
    private fun check(id: String) {
        unsure += id
        synchronized(unsure) {
            if (checking?.isActive == true) return
            checking = scope.launch {
                var rounds = 0; val began = era
                while (unsure.isNotEmpty()) {
                    delay(CHECK_MS + account.dice.nextLong(4_000L shl minOf(rounds++, 2))) // (not all at the same moment again)
                    val now = unsure.toList().filter { account.toThere(clock()) - (wrote[it] ?: 0) >= CHECK_MS - 1_000 }
                    if (now.isEmpty()) continue
                    runCatching {
                        for (o in account.libraryItems(now)) {
                            val one = o.optString("_id")
                            // (In the same millisecond, even: then it's only what it says that tells them apart.)
                            if (version(o) != wrote[one]) bringTogether(one, o, began) else if (gist(o) != said[one]) { watch.notOurs(one, version(o)); libSent.computeIfPresent(one) { _, l -> LibSent(l.item, l.added, l.version - 1, l.times) }; bringTogether(one, o, began) }
                        }
                        unsure -= now.toSet()
                    }.onFailure { if (it is CancellationException) throw it; unsure.clear() }
                }
            }
        }
    }

    /** The library as the account has it: its titles come in, the removed ones go. What's changed here meanwhile stays. */
    private fun bringLibrary(objs: List<JSONObject>): Int {
        val here = synchronized(libOut) { libOut.keys.toSet() }
        val (items, removed) = account.snapshotOf(objs.filter { o -> o.optString("_id").let { it !in here && lost(it, o) == null } })
        return library.applyRemote(items, removed)
    }

    // --- All of them ----------------------------------------------------------------------------------

    /** When each title last changed there, as of when it was last looked at here. */
    private val times: MutableMap<String, Long> = runCatching {
        val o = JSONObject(prefs.getString("mtimes", null) ?: "{}")
        o.keys().asSequence().associateWithTo(mutableMapOf()) { o.getLong(it) }
    }.getOrDefault(mutableMapOf())
    private fun remember(id: String, version: Long) = synchronized(times) { times[id] = version }
    private fun saveTimes() = prefs.edit().putString("mtimes", synchronized(times) { JSONObject(times as Map<*, *>).toString() }).apply()

    /** Titles that couldn't be told (an addon that's gone, say), and when to try again. */
    private val later = ConcurrentHashMap<String, Long>()

    /** Sync both ways now. [full]: look at every title, not just the changed ones. Returns titles changed here. */
    suspend fun syncNow(full: Boolean = false): Int = sync(full).let { it.added + it.watched }

    /** What a sync did: titles that came into the library here, titles sent from it, and titles watched on another device. */
    class Done(val added: Int = 0, val sent: Int = 0, val watched: Int = 0)

    suspend fun sync(full: Boolean = false): Done {
        if (!account.isSignedIn) return Done()
        return mutex.withLock {
            _status.value = _status.value.copy(syncing = true, error = null)
            val began = era
            try {
                val known = synchronized(times) { times.toMap() }
                // The first time with this account, and once after an update that sees more: everything. (Also when this device's own list is gone.)
                val all = full || prefs.getInt("met", 0) < MEETING || known.isNotEmpty() && history.entries.value.isEmpty() && library.items.value.isEmpty()
                val meta = if (all) null else runCatching { account.libraryMeta() }.getOrElse { if (it is CancellationException) throw it; null }
                val mine = waiting + watch.movedSince(prefs.getLong("last_sync", 0)) + watch.strangers().filter { (later[it] ?: 0) < clock() }
                val objs = if (meta == null) account.allLibraryItems() // (or an older API)
                    else account.libraryItems((changedIds(meta, known) + mine.filter { it in meta }).distinct().filter { (later[it] ?: 0) < clock() || it in mine })
                still(began)
                if (all) meetLibrary(objs)
                val byId = objs.associateBy { it.optString("_id") }
                val toSend = synchronized(libOut) { libOut.keys.toSet() }
                val added = bringLibrary(objs)
                val failed = ConcurrentHashMap<String, Throwable>()
                val gate = Semaphore(4); var watched = 0
                // (Only what was asked for. Something that's just been done here goes by itself, or with the next sync.)
                val todo = (byId.keys + mine).filterNot { it.isBlank() || OwnLinks.onlyHere(it) }
                    .filter { id -> !all || full || id in mine || known[id] != version(byId[id]) || watch.concerns(id, byId[id]) && !watch.looked(id) }
                // In portions: what's done is done, however soon the app is closed.
                for (some in todo.chunked(24)) {
                    val after = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
                    watched += history.together {
                        coroutineScope {
                            some.map { id ->
                                async {
                                    gate.withPermit {
                                        runCatching { bringTogether(id, byId[id], began, thorough = full, after = after) }.fold({ (news, told) ->
                                            if (told) later.remove(id) else later[id] = clock() + TRY_AGAIN_MS
                                            byId[id]?.let { o -> if (told && (wrote[id] ?: 0) < version(o)) after += { remember(id, version(o)) } }
                                            news
                                        }, { e ->
                                            if (e is CancellationException || e is AccountChanged) throw e
                                            failed[id] = e; later[id] = clock() + TRY_AGAIN_MS; false
                                        })
                                    }
                                }
                            }.awaitAll().count { it }
                        }
                    }
                    still(began)
                    after.forEach { it() }; saveTimes()
                }
                still(began)
                junk(objs)
                synchronized(times) { if (meta != null) times.keys.retainAll(meta.keys) }
                saveTimes()
                val now = clock()
                prefs.edit().putLong("last_sync", now).apply { if (all) putInt("met", MEETING) }.apply()
                val stuck = failed.filterKeys { it in waiting }.values.firstOrNull()
                _status.value = Status(lastSync = now, pending = waiting.size, changed = added + watched, error = stuck?.let { "Some changes are waiting to be sent: ${it.message}" })
                Done(added, toSend.count { id -> synchronized(libOut) { id !in libOut } }, watched)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (t is AccountChanged) { _status.value = _status.value.copy(syncing = false); return@withLock Done() }
                _status.value = _status.value.copy(syncing = false, pending = waiting.size, error = t.message ?: "Couldn't reach Stremio")
                throw t
            }
        }
    }

    /** The first time with this account: titles that are only in the library here go to the account, unless they were taken out there later. */
    private fun meetLibrary(objs: List<JSONObject>) {
        val there = objs.associateBy { it.optString("_id") }
        synchronized(libOut) {
            for (item in library.items.value) {
                if (item.id in libOut || OwnLinks.onlyHere(item.id)) continue
                val o = there[item.id]
                val takenOut = o != null && o.optBoolean("removed") && !o.optBoolean("temp") && account.toHere(version(o)) > item.addedAt
                if (!takenOut && (o == null || o.optBoolean("removed") || o.optBoolean("temp"))) libOut[item.id] = item to true
            }
        }
        saveOutbox()
    }

    /** Files and addresses opened on a computer aren't anybody else's business: older versions sent them to the account, where no other device could play them. */
    private suspend fun junk(objs: List<JSONObject>) {
        for (o in objs) if (OwnLinks.onlyHere(o.optString("_id")) && !(o.optBoolean("removed") && !o.optBoolean("temp") && o.optString("name") == "")) runCatching {
            val stamp = account.stamp(version(o))
            account.putLibraryItem(account.newLibraryItem(LibraryItem(o.optString("_id"), "other", "", null, 0)).put("removed", true).put("_mtime", java.time.Instant.ofEpochMilli(stamp).toString()))
            remember(o.optString("_id"), stamp)
        }.onFailure { if (it is CancellationException) throw it }
    }

    private var lastRequest = 0L

    /** Sync soon, unless one ran in the last minute (app back in front, network back…). */
    fun request() {
        if (!account.isSignedIn) return
        val now = clock()
        if (now - lastRequest < MIN_GAP_MS || mutex.isLocked) return
        lastRequest = now
        scope.launch { runCatching { syncNow() } }
    }

    private val looked = ConcurrentHashMap<String, Long>()

    /** Its page is open: you may have watched on somewhere else a moment ago, and the next sync can be minutes away. */
    fun look(id: String) {
        val now = clock()
        if (!account.isSignedIn || OwnLinks.onlyHere(id) || now - (looked[id] ?: 0) < MIN_GAP_MS || mutex.isLocked) return
        looked[id] = now
        val began = era
        scope.launch {
            runCatching {
                val there = account.libraryItem(id) ?: return@launch
                if (version(there) == synchronized(times) { times[id] }) return@launch
                if (bringTogether(id, there, began).second) { if ((wrote[id] ?: 0) < version(there)) remember(id, version(there)); saveTimes() }
            }
        }
    }

    init {
        // (Older versions kept only which titles were to be sent.)
        prefs.getString("out_watch", null)?.let { old ->
            runCatching { JSONArray(old).let { a -> (0 until a.length()).map(a::getString) } }.getOrDefault(emptyList()).filterNot(OwnLinks::onlyHere).forEach(watch::noteAll)
            prefs.edit().remove("out_watch").apply()
        }
    }

    private var loop: Job? = null

    /** Sync now and then every few minutes while the app runs. */
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                if (account.isSignedIn) { lastRequest = clock(); runCatching { syncNow() } }
                delay(INTERVAL_MS)
            }
        }
    }

    /** Signed in or out: forget what's waiting and what was synced. */
    fun reset() {
        era++
        synchronized(libOut) { libOut.clear() }
        synchronized(soon) { soon.values.forEach(Job::cancel); soon.clear() }
        synchronized(times) { times.clear() }
        wrote.clear(); said.clear(); unsure.clear(); libSent.clear(); later.clear(); looked.clear()
        watch.reset()
        prefs.edit().clear().apply()
        _status.value = Status()
    }

    companion object {
        const val INTERVAL_MS = 10 * 60_000L
        const val MIN_GAP_MS = 60_000L
        private const val CHECK_MS = 7_000L
        private const val TRY_AGAIN_MS = 60 * 60_000L
        /** Raised when a sync sees more than those of older versions did. */
        private const val MEETING = 1

        /** Items changed (or new) since [known]. */
        fun changedIds(meta: Map<String, Long>, known: Map<String, Long>): List<String> =
            meta.filter { (id, t) -> known[id] != t }.keys.toList()
    }
}

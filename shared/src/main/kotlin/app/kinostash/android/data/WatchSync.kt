package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import app.kinostash.android.Core
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Instant

/**
 * Two-way sync of watched episodes/movies and resume points with your Stremio account, using the
 * same library-item fields Stremio itself uses (state.watched bitfield, timesWatched, video_id,
 * timeOffset). Per title, whichever side changed last wins; titles never synced before are merged
 * (nothing is unmarked) so existing marks on either side are kept.
 */
class WatchSync(platform: Platform, private val history: WatchHistory, private val account: StremioAccount) {
    private val prefs = platform.prefs("watch_sync")
    private val pending = mutableMapOf<String, Job>()

    /** When watched state of a title last changed here (0 = never synced). */
    private fun localChange(metaId: String) = prefs.getLong(metaId, 0)
    private fun setLocalChange(metaId: String, t: Long) = prefs.edit().putLong(metaId, t).apply()
    /** Synced with Stremio at least once (before that, both sides are merged instead of overwritten). */
    private fun synced(metaId: String) = prefs.getBoolean("synced:$metaId", false)
    private fun setSynced(metaId: String) = prefs.edit().putBoolean("synced:$metaId", true).apply()

    /** Called by WatchHistory after a local change: push it (debounced per title). */
    fun onLocalChange(metaId: String) {
        setLocalChange(metaId, System.currentTimeMillis())
        if (!account.isSignedIn) return
        // On the list until it's sent: when that fails, or the app is closed before, it goes with the next sync.
        runCatching { Core.stremioSync.queueWatch(metaId) }
        synchronized(pending) {
            pending.remove(metaId)?.cancel()
            pending[metaId] = Core.appScope.launch {
                delay(3_000)
                send(metaId)
                synchronized(pending) { if (pending[metaId] === coroutineContext[Job]) pending.remove(metaId) }
            }
        }
    }

    private suspend fun send(metaId: String) { if (runCatching { push(metaId) }.isSuccess) Core.stremioSync.sentWatch(metaId) }

    /** The app is closing: what waits for its moment goes now. Comes back once it's sent, or after [withinMs]. */
    fun sendNow(withinMs: Long = 3_000) {
        val all = synchronized(pending) { pending.keys.toList().also { pending.values.forEach(Job::cancel); pending.clear() } }
        // (Not a part of what waits here: a request that hangs couldn't be given up on.)
        val sending = all.map { Core.appScope.launch { send(it) } }
        runBlocking { withTimeoutOrNull(withinMs) { sending.joinAll() } }
    }

    private suspend fun videosOf(type: String, id: String): List<Video>? =
        if (type == "movie") emptyList() else Core.addons.meta(type, id)?.videos

    private fun parseTime(s: String?): Long = s?.takeIf { it.isNotBlank() && it != "null" }
        ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

    /** Bring Stremio's watched state in. Returns how many titles changed here. */
    suspend fun pull(): Int {
        if (!account.isSignedIn) return 0
        return pullFrom(account.allLibraryItems())
    }

    /** Bring in the watched state of these Stremio library items. Returns how many titles changed here. */
    suspend fun pullFrom(all: List<JSONObject>): Int = pullDetailed(all).first

    /** As [pullFrom], plus the titles that couldn't be applied (to look at again next time). */
    suspend fun pullDetailed(all: List<JSONObject>): Pair<Int, Set<String>> {
        val localTitles = history.entries.value.mapTo(HashSet()) { it.metaId }
        val items = all.filter { o ->
            val type = o.optString("type")
            val st = o.optJSONObject("state") ?: return@filter false
            (type == "series" && st.optString("watched").let { it.isNotBlank() && it != "null" }) ||
                (type == "movie" && (st.optInt("timesWatched") > 0 || st.optInt("flaggedWatched") > 0)) ||
                st.optLong("timeOffset") > 0 ||
                // Nothing watched there now, but there was before or is here: it may have been unmarked.
                synced(o.optString("_id")) || o.optString("_id") in localTitles
        }
        val limit = Semaphore(4)
        val failed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val changed = coroutineScope {
            items.map { o -> async { limit.withPermit { runCatching { applyRemote(o) }.getOrElse { failed += o.optString("_id"); false } } } }.awaitAll().count { it }
        }
        return changed to failed.toSet()
    }

    /** Signed in or out: forget what was synced with the previous account. */
    fun reset() = prefs.edit().clear().apply()

    private suspend fun applyRemote(o: JSONObject): Boolean {
        val id = o.optString("_id"); val type = o.optString("type")
        val st = o.optJSONObject("state") ?: return false
        val remoteTime = parseTime(o.optString("_mtime"))
        val local = localChange(id)
        val firstSync = !synced(id)
        if (!firstSync && local > remoteTime) { onLocalChange(id); return false } // ours is newer: send it instead
        val name = o.optString("name"); val poster = o.optString("poster").takeIf { it.isNotBlank() && it != "null" }
        val known = history.entries.value.filter { it.metaId == id }
        val localWatched = known.filter { it.finished }.map { it.videoId }.toSet()
        fun entry(videoId: String, label: String?) = WatchEntry(videoId, id, type, name, poster, label, 1, 1, System.currentTimeMillis())
        var changed = false

        if (type == "movie") {
            val remoteWatched = st.optInt("timesWatched") > 0 || st.optInt("flaggedWatched") > 0
            if (remoteWatched && id !in localWatched) { history.setWatched(listOf(entry(id, null)), true, notify = false); changed = true }
            if (!remoteWatched && id in localWatched && !firstSync) { history.setWatched(listOf(entry(id, null)), false, notify = false); changed = true }
            if (firstSync && !remoteWatched && id in localWatched) onLocalChange(id) // send a mark only we have
        } else {
            // (No episode list now, e.g. the addon is down: fail, so it's looked at again next sync.)
            val videos = videosOf(type, id) ?: throw java.io.IOException("Couldn't load the episodes of $id")
            val ids = WatchedBitfield.stremioOrder(videos)
            val remote = st.optString("watched").takeIf { it.isNotBlank() && it != "null" }?.let { WatchedBitfield.decode(it, ids) } ?: emptySet()
            val byId = videos.associateBy { it.id }
            fun label(v: String) = byId[v]?.let { listOfNotNull(it.season?.let { s -> it.episode?.let { e -> "S${s}E$e" } }, it.title).joinToString(" · ") }
            val add = remote - localWatched
            if (add.isNotEmpty()) { history.setWatched(add.map { entry(it, label(it)) }, true, notify = false); changed = true }
            if (!firstSync) {
                val remove = localWatched - remote
                if (remove.isNotEmpty()) { history.setWatched(remove.map { entry(it, label(it)) }, false, notify = false); changed = true }
            }
            if (firstSync && (localWatched - remote).isNotEmpty()) onLocalChange(id) // send marks only we have
        }

        // Resume point from Stremio, if it's more recent than ours.
        val videoId = st.optString("video_id").takeIf { it.isNotBlank() && it != "null" }
        val offset = st.optLong("timeOffset"); val duration = st.optLong("duration")
        val lastWatched = parseTime(st.optString("lastWatched"))
        if (videoId != null && offset > 0 && duration > 0) {
            val mine = history.entries.value.firstOrNull { it.videoId == videoId }
            if (mine == null || (mine.updatedAt < lastWatched && !mine.finished)) {
                history.update(WatchEntry(videoId, id, type, name, poster, mine?.label, offset, duration, lastWatched.takeIf { it > 0 } ?: System.currentTimeMillis()), force = true, notify = false)
                changed = true
            }
        }
        if (firstSync || changed) setLocalChange(id, maxOf(remoteTime, 1))
        setSynced(id)
        return changed
    }

    /** Send this title's watched state and resume point to Stremio. */
    suspend fun push(metaId: String) {
        val mine = history.entries.value.filter { it.metaId == metaId }
        val ref = mine.maxByOrNull { it.updatedAt }
        val libItem = Core.library.items.value.firstOrNull { it.id == metaId }
        val existing = account.libraryItem(metaId)
        // Nothing left here (e.g. a movie unmarked) still has to reach an item the account has.
        val type = ref?.type ?: libItem?.type ?: existing?.optString("type")?.takeIf { it.isNotBlank() } ?: return
        val nowIso = Instant.now().toString()
        val obj = existing ?: account.newLibraryItemJson(
            LibraryItem(metaId, type, ref?.name ?: libItem?.name ?: "", ref?.poster ?: libItem?.poster, System.currentTimeMillis()), nowIso,
        ).apply { put("removed", true); put("temp", true) } // like Stremio: watched but not in your library
        val st = obj.optJSONObject("state") ?: JSONObject().also { obj.put("state", it) }
        // Never synced: keep marks that only Stremio has (merge rather than overwrite).
        if (!synced(metaId) && existing != null) applyRemote(existing)
        val watched = history.entries.value.filter { it.metaId == metaId && it.finished }.map { it.videoId }.toSet()
        if (type == "movie") {
            val w = metaId in watched
            st.put("timesWatched", if (w) maxOf(1, st.optInt("timesWatched")) else 0)
            st.put("flaggedWatched", if (w) 1 else 0)
        } else {
            // No episode list (the addon is down): fail, so it stays queued instead of being dropped.
            val videos = videosOf(type, metaId) ?: throw java.io.IOException("Couldn't load the episodes of $metaId")
            st.put("watched", WatchedBitfield.encode(watched, WatchedBitfield.stremioOrder(videos)))
        }
        if (ref != null) {
            st.put("lastWatched", Instant.ofEpochMilli(ref.updatedAt).toString())
            st.put("video_id", ref.videoId)
            st.put("timeOffset", if (ref.finished) 0 else ref.positionMs)
            st.put("duration", if (ref.durationMs > 1) ref.durationMs else st.optLong("duration"))
        }
        obj.put("_mtime", nowIso)
        account.putLibraryItem(obj)
        setLocalChange(metaId, Instant.parse(nowIso).toEpochMilli())
        setSynced(metaId)
    }
}

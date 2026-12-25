package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.platform.Platform
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.last
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Films and episodes there are no copies of yet, about which you want to be told once there are: one that isn't out, or that your addons
 * don't know. They're looked for in the background along with new episodes, and go from the list when they've been told about.
 */
class WaitingList(platform: Platform) {
    /** [label]: which episode ("S1E1 · Episode 1"); null for a film. [there]: it can be watched, and only you don't know yet (the system doesn't let the app say so). */
    data class Entry(val type: String, val metaId: String, val videoId: String, val name: String, val label: String?, val since: Long, val lookedAt: Long = 0, val there: Boolean = false)

    private val file = SavedFile(File(platform.profileDir, "waiting_for.json"))
    private val _entries = MutableStateFlow(file.load { text -> SavedFile.list(text) { a, i -> read(a.getJSONObject(i)) } }.orEmpty())
    val entries: StateFlow<List<Entry>> get() = _entries

    fun add(meta: MetaDetail, video: Video?, now: Long = System.currentTimeMillis()) {
        val id = video?.id ?: meta.id
        change { l -> (l.filterNot { it.videoId == id } + Entry(meta.type, meta.id, id, meta.name, video?.let { TitleActions.label(it) }, now, lookedAt = now)).takeLast(MOST) }
    }

    fun remove(videoId: String) { if (_entries.value.any { it.videoId == videoId }) change { l -> l.filterNot { it.videoId == videoId } } }

    @Synchronized private fun change(how: (List<Entry>) -> List<Entry>) { _entries.value = how(_entries.value); file.save(JSONArray(_entries.value.map(::write)).toString()) }

    /** Looks for what's due, those that weren't looked for longest first. What can be watched now is told about, each show once. */
    suspend fun look(now: Long = System.currentTimeMillis()): List<Notice> {
        val here = ArrayList<Entry>()
        for (e in _entries.value.filter { !it.there && (now - it.lookedAt >= AGAIN_MS || it.lookedAt > now) }.sortedBy { it.lookedAt }.take(AT_ONCE)) {
            // (Not any more: you have it, or have seen it elsewhere. Or it has been too long.)
            if (TitleActions.downloaded(e.videoId) != null || Core.history.isWatched(e.videoId) || now - e.since > GIVE_UP_MS) { remove(e.videoId); continue }
            val copies = try { Core.addons.streamsFlow(e.type, e.videoId, fresh = true).last() } catch (x: CancellationException) { throw x } catch (_: Exception) { continue }
            if (copies.items.any { it.isPlayable }) { if (Core.platform.mayNotify()) { remove(e.videoId); here += e } else set(e) { it.copy(there = true) } }
            // (No answer isn't an answer: it's looked for the next time.)
            else if (copies.failed.isEmpty()) set(e) { it.copy(lookedAt = now) }
        }
        return here.groupBy { it.metaId }.values.map(Notice::available)
    }

    private fun set(e: Entry, how: (Entry) -> Entry) = change { l -> l.map { if (it.videoId == e.videoId) how(it) else it } }

    /** What there is to say in the app itself, once: the next show (or film) that's [Entry.there]. */
    @Synchronized fun untold(): Notice? {
        val all = _entries.value.filter { it.there }.ifEmpty { return null }; val of = all.filter { it.metaId == all[0].metaId }
        change { l -> l - of.toSet() }
        return Notice.available(of)
    }

    private fun write(e: Entry) = JSONObject().put("type", e.type).put("title", e.metaId).put("video", e.videoId).put("name", e.name).put("label", e.label).put("since", e.since).put("looked", e.lookedAt).put("there", e.there)
    private fun read(o: JSONObject) = Entry(o.getString("type"), o.getString("title"), o.getString("video"), o.getString("name"), o.optString("label").ifEmpty { null }, o.optLong("since"), o.optLong("looked"), o.optBoolean("there"))

    private companion object {
        const val MOST = 60
        /** So many are looked for at a time, and each no more often than this: they're all questions to your addons. */
        const val AT_ONCE = 12
        const val AGAIN_MS = 5 * 3600_000L
        const val GIVE_UP_MS = 200 * 24 * 3600_000L
    }
}

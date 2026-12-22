package app.kinostash.android.downloads

import app.kinostash.android.data.SavedFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The shows whose next episodes download by themselves and where you are in each, for
 * [SmartDownloads]. Kept for this device and profile only (not in backups): another device
 * downloads its own.
 */
class FollowedShows(dir: File) {
    data class Show(
        val metaId: String,
        /** "series", or what an anime addon calls it. */
        val type: String,
        val name: String,
        /** The last episode you finished: the ones after it are next (empty: from the first one on). */
        val lastVideoId: String,
        val finishedAt: Long,
        /** When you asked for its new episodes on the show's page; 0: it's here because you watch it from downloads. */
        val since: Long = 0,
        /** Episodes that downloaded by themselves already: one you deleted isn't fetched again. */
        val got: List<String> = emptyList(),
        /** When to look for the next one. */
        val checkAt: Long = 0,
        /** How many times in a row nothing (good) was found for an episode that's out. */
        val misses: Int = 0,
        /** The episode waited for ("S2E6") and when it's out (or was, while there's no good copy of it yet). */
        val next: String? = null,
        val nextAt: Long = 0,
        /** Turned off for this show. */
        val off: Boolean = false,
    )

    private val saved = SavedFile(File(dir, FILE))
    /** Nothing was ever followed here (a new version, or a new device). */
    var isNew = !File(dir, FILE).isFile
        private set
    private val _shows = MutableStateFlow(saved.load(::read).orEmpty())
    val shows: StateFlow<List<Show>> = _shows

    operator fun get(metaId: String): Show? = _shows.value.firstOrNull { it.metaId == metaId }

    /** You finished an episode: look for the ones after it from now on. */
    @Synchronized fun finished(metaId: String, type: String, name: String, videoId: String, at: Long) {
        val s = get(metaId)
        put(s?.copy(name = name, lastVideoId = videoId, finishedAt = at, checkAt = 0, misses = 0) ?: Show(metaId, type, name, videoId, at))
    }

    /** You asked for its new episodes: the ones after [lastVideoId]. */
    @Synchronized fun follow(metaId: String, type: String, name: String, lastVideoId: String, at: Long) =
        put((get(metaId) ?: Show(metaId, type, name, lastVideoId, at)).copy(name = name, lastVideoId = lastVideoId, since = at, checkAt = 0, misses = 0, off = false))

    @Synchronized fun update(metaId: String, change: (Show) -> Show) { get(metaId)?.let { put(change(it)) } }

    @Synchronized fun remove(metaId: String) = set(_shows.value.filter { it.metaId != metaId })

    /** Look for all of them again now (Smart downloads were turned on, or more of them asked for). */
    @Synchronized fun checkAllNow() = set(_shows.value.map { it.copy(checkAt = 0) })

    private fun put(s: Show) = set(if (get(s.metaId) == null) _shows.value + s else _shows.value.map { if (it.metaId == s.metaId) s else it })

    private fun set(list: List<Show>) {
        _shows.value = list
        isNew = false
        saved.save(JSONArray(list.map { s ->
            JSONObject().put("id", s.metaId).put("type", s.type).put("name", s.name).put("last", s.lastVideoId).put("finishedAt", s.finishedAt).put("since", s.since).put("got", JSONArray(s.got))
                .put("checkAt", s.checkAt).put("misses", s.misses).put("next", s.next).put("nextAt", s.nextAt).put("off", s.off)
        }).toString())
    }

    private fun read(text: String): List<Show> = SavedFile.list(text) { a, i ->
        val o = a.getJSONObject(i)
        val got = o.optJSONArray("got") ?: JSONArray()
        Show(
            o.getString("id"), o.optString("type", "series"), o.getString("name"), o.getString("last"), o.optLong("finishedAt"), o.optLong("since"), (0 until got.length()).map { got.getString(it) },
            o.optLong("checkAt"), o.optInt("misses"), if (o.isNull("next")) null else o.getString("next"), o.optLong("nextAt"), o.optBoolean("off"),
        )
    }

    private companion object { const val FILE = "followed_shows.json" }
}

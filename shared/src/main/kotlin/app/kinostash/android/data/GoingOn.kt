package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.ui.HomeRows
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Something you could go on watching right now: a film or episode you left off in, or the next episode of a show. */
data class GoOn(
    val type: String, val metaId: String, val videoId: String, val name: String, val poster: String?,
    /** For an episode: its numbers and its title. */
    val season: Int? = null, val episode: Int? = null, val part: String? = null,
    /** Where you left off (0: it's the next episode), and how long it is. */
    val positionMs: Long = 0, val durationMs: Long = 0,
    /** When you last watched it (for a next episode: the one before). */
    val at: Long = 0,
) {
    val isNext get() = positionMs == 0L
    /** "S1E3"; null for a film. */
    val number get() = if (season != null && episode != null) "S${season}E$episode" else null
    /** What the app is opened with to go on with it. */
    val link get() = "$type|$metaId|$videoId"

    companion object {
        /** [link], read back. */
        fun read(link: String): Triple<String, String, String>? =
            link.split('|', limit = 3).takeIf { it.size == 3 && it.none(String::isBlank) }?.let { Triple(it[0], it[1], it[2]) }
    }
}

/**
 * What you could go on watching, for places outside the app: a long press on the phone's icon, the TV's own
 * home screen, a right click on Kinostash in Windows' taskbar ([app.kinostash.android.platform.Platform.goingOn]).
 */
object GoingOn {
    /** More than any of these places shows. */
    const val MOST = 8
    private val EPISODE = Regex("""^S(\d+)E(\d+)(?:\s*·\s*(.*))?$""")

    /** Something about it has been switched (Settings). */
    private val turned = MutableStateFlow(0)
    var on: Boolean
        get() = Core.settings.goingOnOutside
        set(v) { Core.settings.goingOnOutside = v; turned.value++ }

    /** From the app's start on: whenever what you could go on with changes. */
    fun start() = Core.appScope.launch {
        delay(4_000) // the app's own start comes first
        combine(Core.history.entries.map(::shape).distinctUntilChanged(), turned) { a, b -> a to b }
            .collectLatest {
                delay(2_000)
                runCatching { now() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; ProblemLog.record("Going on", "What you could go on watching couldn't be shown outside the app", it) }
            }
    }

    /** What matters about the history here. (It's written every few seconds while a film plays.) */
    private fun shape(l: List<WatchEntry>) = l.sortedByDescending { it.updatedAt }.take(40).map { listOf(it.videoId, it.finished, it.begun, it.positionMs / 60_000) }

    suspend fun now() = Core.platform.goingOn(if (on) list() else emptyList())

    /** The latest first. */
    suspend fun list(): List<GoOn> {
        val watched = Core.history.entries.value
        val left = Core.history.continueWatching().take(MOST).map(::left)
        val before = kept()
        val next = HomeRows.nextEpisodes(HomeRows.upNextShows().take(MOST)).mapNotNull { n ->
            val at = watched.filter { it.metaId == n.show && it.finished }.maxOfOrNull { it.updatedAt } ?: return@mapNotNull null
            val v = n.video
            when {
                v != null && n.meta != null -> GoOn("series", n.show, v.id, n.meta.name, n.meta.poster, v.season, v.episode, v.title.ifBlank { null }, at = at)
                // Its page can't be loaded right now (no internet, say): what it was the last time, unless you've watched that since.
                n.meta == null -> before.firstOrNull { it.metaId == n.show && !Core.history.isWatched(it.videoId) }?.copy(at = at)
                else -> null
            }
        }
        keep(next)
        return (left + next).sortedByDescending { it.at }.distinctBy { it.metaId }.take(MOST)
    }

    private fun left(e: WatchEntry): GoOn {
        val m = e.label?.let { EPISODE.find(it.trim()) }?.groupValues
        return GoOn(e.type, e.metaId, e.videoId, e.name, e.poster, m?.get(1)?.toIntOrNull(), m?.get(2)?.toIntOrNull(), m?.get(3)?.ifBlank { null }, e.positionMs, e.durationMs, e.updatedAt)
    }

    // --- the next episodes, kept for when there's no internet ----------------------------------------

    private val file get() = SavedFile(java.io.File(Core.platform.profileDir, "going_on.json"))

    private fun keep(l: List<GoOn>) {
        file.save(JSONArray(l.map { JSONObject().put("id", it.metaId).put("video", it.videoId).put("name", it.name).put("poster", it.poster).put("s", it.season).put("e", it.episode).put("part", it.part) }).toString())
    }

    private fun kept(): List<GoOn> = file.load { text ->
        SavedFile.list(text) { a, i ->
            a.getJSONObject(i).let { o ->
                fun text(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
                GoOn("series", o.getString("id"), o.getString("video"), o.getString("name"), text("poster"), o.optInt("s", -1).takeIf { it >= 0 }, o.optInt("e", -1).takeIf { it >= 0 }, text("part"))
            }
        }
    }.orEmpty()
}

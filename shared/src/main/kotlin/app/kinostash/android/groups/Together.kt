package app.kinostash.android.groups

import app.kinostash.android.data.Video

/** An episode as a place in a show: season and episode (for ordering), and its video id. */
data class Ep(val videoId: String, val season: Int, val episode: Int, val at: Long = 0) : Comparable<Ep> {
    override fun compareTo(other: Ep) = compareValuesBy(this, other, { it.season }, { it.episode })
    val label get() = "S${season}E$episode"

    companion object {
        /** From an episode id like "tt0903747:2:5" (season 2, episode 5) or "kitsu:123:5" (episode 5). */
        fun of(videoId: String, at: Long = 0): Ep? {
            val p = videoId.split(':')
            val e = p.lastOrNull()?.toIntOrNull() ?: return null
            val s = p.getOrNull(p.size - 2)?.toIntOrNull()?.takeIf { p.size >= 3 && !p[0].equals("kitsu", true) } ?: 1
            return Ep(videoId, s, e, at)
        }

        fun of(v: Video): Ep? = v.episode?.let { Ep(v.id, v.season ?: 1, it) } ?: of(v.id)
    }
}

/**
 * A show a group watches together. [point] is the last episode watched together (in a watch party);
 * [members] is how far each person has got, together or on their own.
 */
data class TogetherShow(
    val metaType: String, val metaId: String, val name: String, val poster: String?, val by: String,
    val point: Ep?, val members: Map<String, Ep>,
) {
    /** The next episode to watch together: the first one after [point] (the first episode when not started). */
    fun nextTogether(episodes: List<Video>): Video? {
        val ordered = episodes.filter { (it.season ?: 1) > 0 }.mapNotNull { v -> Ep.of(v)?.let { v to it } }.sortedBy { it.second }
        return ordered.firstOrNull { point == null || it.second > point }?.first
    }

    /**
     * Episodes [me] still has to watch to reach the group: those after my own furthest one, up to
     * and including the last one watched together. Empty when I'm caught up or ahead.
     */
    fun catchUp(episodes: List<Video>, me: String): List<Video> {
        val p = point ?: return emptyList()
        val mine = members[me]
        return episodes.filter { (it.season ?: 1) > 0 }.mapNotNull { v -> Ep.of(v)?.let { v to it } }
            .filter { (_, e) -> e <= p && (mine == null || e > mine) }
            .sortedBy { it.second }.map { it.first }
    }

    /** "S1E3", "S1E3–S1E5" or "S1E9–S2E2" for a run of episodes. */
    fun rangeLabel(eps: List<Video>): String? {
        val first = eps.firstOrNull()?.let { Ep.of(it) } ?: return null
        val last = eps.lastOrNull()?.let { Ep.of(it) } ?: return null
        return if (first == last || eps.size == 1) first.label else "${first.label}–${last.label}"
    }

    /** "You're 3 ahead", "You're caught up", "You're 1 behind" relative to the together point. */
    fun yourPosition(me: String): String? {
        val mine = members[me] ?: return if (point == null) null else "You haven't watched any yet"
        val p = point ?: return "You're at ${mine.label} on your own"
        return when {
            mine > p -> "You're ahead on your own, at ${mine.label}"
            mine < p -> "You're behind, at ${mine.label}"
            else -> "You're caught up"
        }
    }
}

/** The Home row "Watch together": one entry per show per group, with what's next for the group. */
object TogetherRow {
    data class Entry(val groupId: String, val show: TogetherShow, val subtitle: String)

    /** [episodesOf] gives a show's episodes when known (the exact next one); otherwise "after S1E4". */
    fun entries(live: Map<String, GroupLive>, groupNames: Map<String, String>, episodesOf: (TogetherShow) -> List<Video>?): List<Entry> =
        live.flatMap { (gid, l) ->
            val group = l.name ?: groupNames[gid] ?: "your group"
            l.together.map { t ->
                val next = episodesOf(t)?.let { t.nextTogether(it) }?.let { v -> Ep.of(v)?.label }
                val what = when {
                    next != null -> "Next: $next"
                    t.point != null -> "After ${t.point.label}"
                    else -> "Not started"
                }
                Entry(gid, t, "$what · with $group")
            }
        }.sortedByDescending { e -> e.show.members.values.maxOfOrNull { it.at } ?: 0 }
}

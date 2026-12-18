package app.kinostash.android.data

/** How far you are through a library title, for its poster label, badge and the Watched filter. */
data class WatchState(
    /** Movie finished, or every aired episode of a series watched. */
    val watched: Boolean,
    /** Something has been watched (an episode, or part of the movie). */
    val started: Boolean,
    /** Short label for the poster ("Watched", "3 new", "40% watched"), or null. */
    val label: String?,
    /** For the bar under the poster: movie position, or share of aired episodes watched. */
    val progress: Float?,
)

object LibraryWatch {
    /**
     * [releases] are the known episodes (with air times) of library series, from Upcoming;
     * [watchedIds] the finished video ids; [inProgress] resume points per title (0..1).
     */
    fun states(
        items: List<LibraryItem>,
        releases: List<EpisodeRelease>,
        watchedIds: Set<String>,
        inProgress: Map<String, Float>,
        now: Long = System.currentTimeMillis(),
    ): Map<String, WatchState> {
        val aired = releases.asSequence().filter { it.releasedAt <= now }.groupBy { it.metaId }
        // Series with any episode watched ("tt0944947:1:1" -> "tt0944947"), worked out once rather than
        // scanning every watched id for each series (thousands of each in a big library).
        // (Series ids can have a colon of their own, "kitsu:1234", so every prefix ending at a colon counts.)
        val seriesTouched = HashSet<String>().also { set ->
            for (id in watchedIds) { var i = id.indexOf(':'); while (i > 0) { set += id.substring(0, i); i = id.indexOf(':', i + 1) } }
        }
        return items.associate { item ->
            item.id to if (item.type == "series") {
                val eps = aired[item.id].orEmpty().distinctBy { it.videoId }
                val seen = eps.count { it.videoId in watchedIds }
                val anyWatched = seen > 0 || item.id in seriesTouched || item.id in inProgress
                when {
                    eps.isNotEmpty() && seen == eps.size -> WatchState(true, true, "Watched", null)
                    eps.isNotEmpty() && seen > 0 -> WatchState(false, true, "${eps.size - seen} unwatched", seen.toFloat() / eps.size)
                    else -> WatchState(false, anyWatched, null, null)
                }
            } else {
                val p = inProgress[item.id]
                when {
                    item.id in watchedIds -> WatchState(true, true, "Watched", null)
                    p != null && p > 0.01f -> WatchState(false, true, "${(p * 100).toInt()}% watched", p)
                    else -> WatchState(false, false, null, null)
                }
            }
        }
    }
}

/** "Surprise me": a random title you haven't finished, from what's shown, never the same one twice in a row. */
object LibraryPick {
    fun pick(shown: List<LibraryItem>, watch: Map<String, WatchState>, last: String?, random: kotlin.random.Random = kotlin.random.Random): LibraryItem? {
        val open = shown.filter { watch[it.id]?.watched != true }
        val pool = open.filter { it.id != last }.ifEmpty { open }
        return pool.randomOrNull(random)
    }
}

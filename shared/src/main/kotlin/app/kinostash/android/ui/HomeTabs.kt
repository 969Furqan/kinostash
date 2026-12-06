package app.kinostash.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kinostash.android.Core
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.WatchEntry

/**
 * Home's All / Movies / Series tabs, shared by Android and desktop. The tab is a type filter:
 * "" shows everything, "movie" or "series" only catalogs, continue-watching and search of that type.
 */
object HomeTabs {
    val TABS = listOf("" to "All", "movie" to "Movies", "series" to "Series")

    private var _current by mutableStateOf(Core.settings.homeTab.takeIf { t -> TABS.any { it.first == t } } ?: "")
    /** The selected tab ("" = all). Remembered across restarts. */
    var current: String
        get() = _current
        set(v) { _current = v; Core.settings.homeTab = v }

    fun searchHint(type: String) = when (type) {
        "movie" -> "Search movies"
        "series" -> "Search series"
        else -> "Search movies and series"
    }

    fun catalogs(all: List<Pair<Addon, CatalogDef>>, type: String) =
        if (type.isEmpty()) all else all.filter { it.second.type == type }

    /** Row title: on a type tab the type suffix is redundant. */
    fun catalogTitle(c: CatalogDef, type: String) =
        if (type.isEmpty()) "${c.name} · ${c.type.replaceFirstChar { it.uppercase() }}" else c.name

    fun continueWatching(entries: List<WatchEntry>, type: String) =
        if (type.isEmpty()) entries else entries.filter { it.type == type }

    /** The catalog whose genre filter the genre chips use: the first catalog of [type] that has one. */
    fun genreCatalog(addons: List<Addon>, type: String): Pair<Addon, CatalogDef>? {
        if (type.isEmpty()) return null
        val withGenres = addons.flatMap { a -> a.catalogs.filter { it.type == type && it.genres.isNotEmpty() }.map { a to it } }
        // Prefer a catalog that works without a genre too (e.g. "Popular"), over one that requires it.
        return withGenres.firstOrNull { !it.second.requiresExtra } ?: withGenres.firstOrNull()
    }

    /** Latest unwatched episode per show in your library that aired in the last two weeks. */
    fun newEpisodes(releases: List<EpisodeRelease>, now: Long = System.currentTimeMillis()): List<EpisodeRelease> =
        releases.filter { it.releasedAt in (now - 14 * DAY)..now && !Core.history.isWatched(it.videoId) }
            .sortedByDescending { it.releasedAt }
            .distinctBy { it.metaId }

    /** "S2E5 · Today", "S2E4 · 3 days ago". */
    fun episodeLabel(r: EpisodeRelease, now: Long = System.currentTimeMillis()): String {
        val days = ((startOfDay(now) - startOfDay(r.releasedAt)) / DAY).toInt()
        val ago = when {
            days <= 0 -> "Today"
            days == 1 -> "Yesterday"
            else -> "$days days ago"
        }
        return listOf(r.code, ago).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    fun rowKey(a: Addon, c: CatalogDef) = "${a.transportUrl}|${c.type}|${c.id}"

    // Catalog rows, kept for a while so switching tabs or coming back from a title doesn't reload them.
    private val rows = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<MetaPreview>>>()
    fun cachedRow(a: Addon, c: CatalogDef): List<MetaPreview>? = rows[rowKey(a, c)]?.second

    suspend fun loadRow(a: Addon, c: CatalogDef): List<MetaPreview> {
        val key = rowKey(a, c)
        val now = System.currentTimeMillis()
        rows[key]?.let { (at, list) -> if (now - at < 15 * 60_000) return list }
        val list = runCatching { AddonClient.catalog(a, c).distinctBy { it.type + it.id } }.getOrNull()
            ?: return rows[key]?.second ?: emptyList()
        if (list.isNotEmpty()) rows[key] = now to list
        return list
    }

    private fun startOfDay(ms: Long): Long {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private const val DAY = 24L * 60 * 60 * 1000
}

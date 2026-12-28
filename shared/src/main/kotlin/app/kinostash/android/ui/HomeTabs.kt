package app.kinostash.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kinostash.android.Core
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AnimeCatalogs
import app.kinostash.android.data.AnimeIds
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.WatchEntry

/**
 * Home's tabs, shared by Android and desktop. "" shows everything; "movie" and "series" only that
 * type, without anime; "anime" only anime (both types); "upcoming" movies that aren't out yet.
 */
object HomeTabs {
    val TABS = listOf("" to "All", "movie" to "Movies", "series" to "Series", "anime" to "Anime", "upcoming" to "Upcoming")
    const val ANIME = "anime"
    const val UPCOMING = "upcoming"

    private var _current by appState { mutableStateOf(Core.settings.homeTab.takeIf { t -> TABS.any { it.first == t } } ?: "") }
    /** The selected tab ("" = all). Remembered across restarts. */
    var current: String
        get() = _current
        set(v) { _current = v; Core.settings.homeTab = v }

    fun searchHint(type: String) = when (type) {
        "movie" -> "Search movies"
        "series" -> "Search series"
        ANIME -> "Search anime"
        else -> "Search movies and series"
    }

    /** The type search uses on a tab (null = everything). */
    fun searchType(tab: String) = tab.takeIf { it.isNotEmpty() && it != UPCOMING }

    /** Whether a title belongs on [tab]: Movies and Series leave anime to the Anime tab. */
    fun accepts(tab: String, type: String, id: String): Boolean = when (tab) {
        "" -> true
        ANIME -> AnimeIds.isAnime(id)
        else -> type == tab && !AnimeIds.isAnime(id)
    }

    fun catalogs(all: List<Pair<Addon, CatalogDef>>, type: String) =
        if (type.isEmpty()) all else all.filter { HomeRows.effectiveType(it.second) == type }

    fun continueWatching(entries: List<WatchEntry>, type: String) =
        if (type.isEmpty()) entries else entries.filter { accepts(type, it.type, it.metaId) }

    /** A catalog's genres minus adult ones (Kitsu lists them), for chips and settings. */
    fun visibleGenres(c: CatalogDef) = c.genres.filter { it !in HIDDEN_GENRES }
    private val HIDDEN_GENRES = setOf("Hentai")

    /** What the banner on [tab] shows. For anime it's what's new this season, which no addon has. */
    fun featured(addons: List<Addon>, tab: String): Pair<Addon, CatalogDef>? =
        if (tab == ANIME && AnimeCatalogs.usable(addons)) AnimeCatalogs.run { addon to seasons }
        else catalogs(Core.addons.homeCatalogs().distinctBy { (a, c) -> rowKey(a, c) }, tab).firstOrNull()

    /** The genre chips' catalog: [genreCatalog], or for anime without an addon for it the app's own. */
    fun chipCatalog(addons: List<Addon>, tab: String): Pair<Addon, CatalogDef>? =
        genreCatalog(addons, tab) ?: if (tab == ANIME && AnimeCatalogs.usable(addons)) AnimeCatalogs.run { addon to popular } else null

    /** Whether any installed addon has anime catalogs (Kitsu etc.). */
    fun hasAnimeCatalogs(addons: List<Addon>) = addons.any { a -> a.catalogs.any { it.type == ANIME && !it.requiresExtra } }

    /**
     * The catalog whose genre filter the genre chips use: a catalog of [type] that has one, preferably
     * a "popular" one that also works without a genre.
     */
    fun genreCatalog(addons: List<Addon>, type: String): Pair<Addon, CatalogDef>? {
        if (type.isEmpty() || type == UPCOMING) return null
        val withGenres = addons.flatMap { a -> a.catalogs.filter { it.type == type && it.genres.isNotEmpty() }.map { a to it } }
        val optional = withGenres.filter { !it.second.requiresExtra }
        return optional.firstOrNull { (_, c) -> Regex("popular", RegexOption.IGNORE_CASE).containsMatchIn(c.id + " " + c.name) }
            ?: optional.firstOrNull() ?: withGenres.firstOrNull()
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

    /** Pull to refresh: keep showing what's cached, but load everything again on next use. */
    fun markStale() { rows.replaceAll { _, v -> 0L to v.second } }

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

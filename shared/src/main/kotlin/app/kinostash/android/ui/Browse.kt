package app.kinostash.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AnimeCatalogs
import app.kinostash.android.data.AnimeIds
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.MetaPreview

/** What "See all" and Discover can show, and by what it's narrowed down (phone and Windows). */
object Browse {
    /** One list. [filter]: "anime" leaves only anime in, "movie" and "series" leave it out. [fixed]: always this genre, so there's none to pick. */
    data class Source(val addon: Addon, val catalog: CatalogDef, val name: String, val filter: String = "", val fixed: String? = null) {
        val key get() = "${HomeTabs.rowKey(addon, catalog)}#$filter"
        /** Null: all of it. Lists that need one picked don't have that. */
        val options: List<String?> get() = when {
            fixed != null || catalog.genres.isEmpty() -> emptyList()
            catalog.requiresExtra -> HomeTabs.visibleGenres(catalog)
            else -> listOf<String?>(null) + HomeTabs.visibleGenres(catalog)
        }
        val first: String? get() = when {
            fixed != null -> fixed
            AnimeCatalogs.isOurs(addon) && catalog.id == "seasons" -> AnimeCatalogs.newest
            else -> options.firstOrNull()
        }
        val byYear get() = catalog.genres.isNotEmpty() && catalog.genres.all { it.length == 4 && it.all(Char::isDigit) }
        /** What no option is called. */
        val everything get() = if (byYear) "All years" else "All genres"
        fun label(option: String?) = option ?: everything
        /** [wanted] if this list has it, or else what it begins with. */
        fun valid(wanted: String?): String? = if (fixed != null) fixed else wanted.takeIf { it in options } ?: first
    }

    /** "movie", "series" and "anime", then whatever else the addons have. */
    fun kinds(addons: List<Addon>): List<String> {
        val there = lists(addons).map { HomeRows.effectiveType(it.second) }.distinct()
        return listOf("movie", "series").filter { it in there } + (if (HomeTabs.ANIME in there || AnimeCatalogs.usable(addons)) listOf(HomeTabs.ANIME) else emptyList()) + there.filter { it !in setOf("movie", "series", HomeTabs.ANIME) }
    }

    private fun lists(addons: List<Addon>) = addons.flatMap { a -> a.catalogs.filter { !it.requiresExtra || it.genres.isNotEmpty() }.map { a to it } }.distinctBy { (a, c) -> HomeTabs.rowKey(a, c) }

    /** The lists of a [kind]. [strict]: movies and series without anime, as on their tabs. */
    fun sources(addons: List<Addon>, kind: String, strict: Boolean = false): List<Source> {
        if (addons.isEmpty()) return emptyList()
        val own = lists(addons).filter { HomeRows.effectiveType(it.second) == kind }
        if (kind != HomeTabs.ANIME) {
            val names = own.groupingBy { it.second.name }.eachCount()
            // (The addon's name only where it tells two apart, or more than one addon has any.)
            val several = own.map { it.first.transportUrl }.distinct().size > 1
            return own.map { (a, c) -> Source(a, c, if (several || names[c.name]!! > 1) "${c.name} · ${a.name}" else c.name, if (strict) kind else "") }
        }
        val ours = listOfNotNull(AnimeCatalogs.seasons, AnimeCatalogs.popular.takeIf { own.isEmpty() }).filter { AnimeCatalogs.usable(addons) }.map { Source(AnimeCatalogs.addon, it, it.name) }
        val drawn = listOf("series" to "Anime series", "movie" to "Anime movies").mapNotNull { (t, name) ->
            HomeTabs.genreCatalog(addons, t)?.takeIf { "Animation" in it.second.genres }?.let { (a, c) -> Source(a, c, "$name · ${a.name}", HomeTabs.ANIME, "Animation") }
        }
        return ours + own.map { (a, c) -> Source(a, c, if (c.id == "kitsu-anime-airing") "Still airing" else c.name) } + drawn
    }

    /** Where a link of Home's ([catalogLink]) leads: the kind, whether without anime, and the list there. */
    class Start(val kind: String, val strict: Boolean, val key: String?)
    fun start(addons: List<Addon>, link: String): Start {
        val row = link.substringBefore('#'); val filter = link.substringAfter('#', "")
        if (!row.contains('|')) return Start(kinds(addons).firstOrNull() ?: "movie", false, null)
        val c = (addons + AnimeCatalogs.addon).firstNotNullOfOrNull { a -> a.catalogs.firstOrNull { HomeTabs.rowKey(a, it) == row } }
        val kind = if (filter == HomeTabs.ANIME) filter else c?.let { HomeRows.effectiveType(it) } ?: row.split('|').getOrNull(1) ?: "movie"
        return Start(kind, filter == "movie" || filter == "series", "$row#$filter")
    }

    /** Loads a list page by page. What's loaded is kept for a while: coming back, it's there at once. */
    class Pager(val source: Source, val option: String?) {
        private val key = "${source.key}|${option.orEmpty()}"
        private val kept = CatalogPages.get(key)
        var items by mutableStateOf(kept?.items ?: emptyList<MetaPreview>()); private set
        /** Also goes up when a page had nothing that belongs here: then it's the next one's turn. */
        var fetched by mutableStateOf(kept?.fetched ?: 0); private set
        var loading by mutableStateOf(false); private set
        var end by mutableStateOf(kept?.end ?: false); private set
        var failed by mutableStateOf(false); private set
        private var nothing = 0

        suspend fun more() {
            if (loading || end) return
            loading = true; failed = false
            try {
                if (source.filter.isNotEmpty()) runCatching { AnimeIds.ensure() }
                val page = AddonClient.catalog(source.addon, source.catalog, skip = fetched, genre = option)
                val have = items.mapTo(HashSet()) { it.type + it.id }
                // Anime addons list each season separately; with IMDb ids several seasons become one title.
                val fresh = page.distinctBy { it.type + it.id }.filter { it.type + it.id !in have }
                val fits = fresh.filter { source.filter.isEmpty() || HomeTabs.accepts(source.filter, it.type, it.id) || (source.filter == HomeTabs.ANIME && it.anime) }
                nothing = if (fits.isEmpty()) nothing + 1 else 0
                items = items + fits; fetched += page.size
                // (A page of titles that are all there already can be followed by others, but not for ever.)
                if (page.isEmpty() || nothing >= if (fresh.isEmpty()) 2 else 12) end = true
                CatalogPages.put(key, CatalogPages.Page(items, fetched, end))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (_: Exception) { failed = true
            } finally { loading = false }
        }
    }
}

package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.kinostash.android.Core
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AnimeCatalogs
import app.kinostash.android.data.AnimeIds
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.nextIn
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The rows on Home (shared by Android and desktop): addon catalogs plus rows Kinostash builds itself
 * (up next, new episodes, because you watched, new this year, genre rows, library, downloads).
 * Which rows show and in what order is set in Settings → Home rows.
 */
object HomeRows {
    enum class Kind { UP_NEXT, NEW_EPISODES, BECAUSE, LATEST, CATALOG, GENRE, ANIME, LIBRARY, DOWNLOADED }

    /**
     * One row. [type] is "movie", "series", another addon type (e.g. "anime"), or "" for rows that
     * mix types (filtered by the Home tab instead).
     */
    data class Row(
        val key: String,
        val kind: Kind,
        val type: String,
        val name: String,
        val source: String,
        val addon: Addon? = null,
        val catalog: CatalogDef? = null,
        val genre: String? = null,
    ) {
        /** Title on a Home tab ("" = All). */
        fun title(tab: String): String = when {
            kind == Kind.GENRE -> if (tab.isEmpty()) "$name ${typePlural(type).lowercase()}" else name
            // On All, add the type unless the name already says it ("Trending movies · Trakt").
            kind == Kind.CATALOG && tab.isEmpty() && type.isNotEmpty() && !Regex("movie|series|anime", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "$name · ${typeLabel(type)}"
            kind == Kind.LATEST && tab.isEmpty() -> "$name · ${typeLabel(type)}"
            kind == Kind.LIBRARY && tab.isEmpty() -> "$name · ${typeLabel(type)}"
            else -> name
        }

        /** Row with a full catalog behind it ("See all"). */
        val browsable get() = addon != null && catalog != null

        /** Whether the row belongs on a Home tab. Up next and new episodes cover anime series too. */
        fun showsOn(tab: String): Boolean = when {
            tab == HomeTabs.UPCOMING -> false
            tab.isEmpty() || type.isEmpty() -> true
            kind == Kind.UP_NEXT || kind == Kind.NEW_EPISODES -> tab == "series" || tab == HomeTabs.ANIME
            else -> type == tab
        }

        /**
         * What "See all" filters the full catalog by: anime only for anime rows built from a general
         * catalog, no anime on the Movies and Series tabs.
         */
        fun seeAllFilter(tab: String): String = when {
            kind == Kind.ANIME -> HomeTabs.ANIME
            type == HomeTabs.ANIME || tab.isEmpty() -> ""
            else -> tab
        }
    }

    /** A poster in a row. */
    data class Item(
        val type: String, val id: String, val name: String, val poster: String?,
        val subtitle: String? = null, val rating: String? = null, val progress: Float? = null,
    ) {
        fun preview() = MetaPreview(id, type, name, poster, subtitle, rating)
    }

    /** A row's contents: [title] replaces the row's own title (e.g. "Because you watched Dune"). */
    data class Loaded(val items: List<Item>, val title: String? = null)

    val DEFAULT_GENRES = mapOf(
        "movie" to listOf("Action", "Comedy", "Horror", "Sci-Fi", "Thriller", "Animation"),
        "series" to listOf("Drama", "Comedy", "Crime", "Sci-Fi", "Animation", "Reality-TV"),
        "anime" to listOf("Action", "Fantasy", "Romance", "Comedy", "Slice of Life", "Sports"),
    )
    /** Addon catalogs that are off until switched on (they repeat other rows or need a filter to be useful). */
    private val DEFAULT_OFF = setOf("tmdb.top", "tmdb.year", "tmdb.language", "kitsu-anime-airing") // (that one: whatever still runs, One Piece first)
    /** Catalogs that go near the top by default, with the "new" rows. */
    private val FRESH = Regex("trending|latest|new|airing|recent", RegexOption.IGNORE_CASE)

    /** Bumped when the row settings change, so Home and Settings recompose. */
    var version by appState { mutableIntStateOf(0) }
        private set

    fun typeLabel(type: String) = when (type) {
        "movie" -> "Movies"; "series" -> "Series"; "" -> "All"
        else -> type.replaceFirstChar { it.uppercase() }
    }
    private fun typePlural(type: String) = when (type) { "movie" -> "Movies"; "series" -> "Series"; else -> typeLabel(type) }

    /**
     * The type a catalog really holds. Some addons use their own type (Trakt uses "trakt" for both
     * movies and series), so fall back to the catalog's id and name.
     */
    fun effectiveType(c: CatalogDef): String {
        if (c.type == "movie" || c.type == "series") return c.type
        val text = c.id + " " + c.name
        return when {
            Regex("movie|film", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "movie"
            Regex("series|show|\\btv\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "series"
            else -> c.type
        }
    }

    fun genres(type: String): List<String> = Core.settings.homeGenres(type) ?: DEFAULT_GENRES[type].orEmpty()

    fun setGenre(type: String, genre: String, on: Boolean) {
        val now = genres(type)
        Core.settings.setHomeGenres(type, if (on) (now + genre).distinct() else now - genre)
        version++
    }

    private fun defaultOn(key: String) = DEFAULT_OFF.none { key.endsWith("|$it") }

    fun isOn(row: Row): Boolean {
        val s = Core.settings
        return row.key in s.homeRowsOn || (row.key !in s.homeRowsOff && defaultOn(row.key))
    }

    fun setOn(row: Row, on: Boolean) {
        val s = Core.settings
        if (on) { s.homeRowsOn = s.homeRowsOn + row.key; s.homeRowsOff = s.homeRowsOff - row.key }
        else { s.homeRowsOff = s.homeRowsOff + row.key; s.homeRowsOn = s.homeRowsOn - row.key }
        version++
    }

    /** Move a row up or down in [rows] (the list Settings shows) and keep that order. */
    fun move(rows: List<Row>, row: Row, up: Boolean) {
        val keys = rows.map { it.key }.toMutableList()
        val i = keys.indexOf(row.key)
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in keys.indices) return
        keys[i] = keys[j].also { keys[j] = keys[i] }
        Core.settings.homeRowOrder = keys
        version++
    }

    fun reset() { Core.settings.resetHomeRows(); version++ }

    fun rowKey(a: Addon, c: CatalogDef) = HomeTabs.rowKey(a, c)

    /** Every row that can be shown, in the user's order (switched-off rows included). */
    fun all(addons: List<Addon>): List<Row> {
        val catalogs = addons.flatMap { a -> a.catalogs.map { a to it } }.distinctBy { (a, c) -> rowKey(a, c) }
        val year = java.time.Year.now().value.toString()

        val personal = listOf(
            Row("up_next", Kind.UP_NEXT, "series", "Up next", "Your watch history"),
            Row("new_episodes", Kind.NEW_EPISODES, "series", "New episodes", "Series in your library"),
            Row("because:movie", Kind.BECAUSE, "movie", "Because you watched…", "Your watch history"),
            Row("because:series", Kind.BECAUSE, "series", "Because you watched…", "Your watch history"),
            Row("because:anime", Kind.BECAUSE, "anime", "Because you watched…", "Your watch history"),
        )
        // "New" catalogs that need a year picked (Cinemeta's "New"): show this year's.
        val latest = catalogs.filter { (_, c) -> c.requiresExtra && year in c.genres }.map { (a, c) ->
            Row("latest:${rowKey(a, c)}", Kind.LATEST, effectiveType(c), "New in $year", a.name, a, c, year)
        }
        val plain = catalogs.filter { (_, c) -> !c.requiresExtra }.map { (a, c) ->
            Row("cat:${rowKey(a, c)}", Kind.CATALOG, effectiveType(c), cleanName(c.name, a.name), a.name, a, c)
        }
        val (fresh, other) = plain.partition { FRESH.containsMatchIn(it.catalog!!.id + " " + it.name) }
        // Anime picked out of a general catalog's Animation genre (Cinemeta has no anime catalog of its own).
        val anime = listOf("series" to "Popular anime series", "movie" to "Popular anime movies").mapNotNull { (t, name) ->
            val (a, c) = HomeTabs.genreCatalog(addons, t)?.takeIf { "Animation" in it.second.genres } ?: return@mapNotNull null
            Row("anime:$t", Kind.ANIME, HomeTabs.ANIME, name, "${c.name} ${typeLabel(t).lowercase()} · ${a.name}, anime only", a, c, "Animation")
        }
        val genreRows = listOf("movie", "series", HomeTabs.ANIME).flatMap { t ->
            val src = HomeTabs.genreCatalog(addons, t) ?: return@flatMap emptyList()
            genres(t).filter { it in src.second.genres }.map { g ->
                Row("genre:$t:$g", Kind.GENRE, t, g, "${src.second.name} · ${src.first.name}", src.first, src.second, g)
            }
        }
        val mine = listOf(
            Row("library:movie", Kind.LIBRARY, "movie", "Unwatched in your library", "Your library"),
            Row("library:series", Kind.LIBRARY, "series", "Unwatched in your library", "Your library"),
            Row("library:anime", Kind.LIBRARY, HomeTabs.ANIME, "Unwatched in your library", "Your library"),
            Row("downloaded", Kind.DOWNLOADED, "", "Downloaded", "Your downloads"),
        )
        // Anime catalogs (Kitsu) sit with the anime rows rather than among the movie and series ones.
        val (animeFresh, fresh2) = fresh.partition { it.type == HomeTabs.ANIME }
        val (animeOther, other2) = other.partition { it.type == HomeTabs.ANIME }
        val animeNew = if (!AnimeCatalogs.usable(addons)) emptyList() else AnimeCatalogs.seasons.let { c ->
            listOf(Row("anime:season", Kind.LATEST, HomeTabs.ANIME, "New this season", "Kitsu", AnimeCatalogs.addon, c, AnimeCatalogs.newest))
        }
        val defaults = personal + latest + fresh2 + other2 + animeNew + animeFresh + anime + animeOther + genreRows + mine
        return applyOrder(defaults, Core.settings.homeRowOrder)
    }

    /** "trakt - Trending movies" → "Trending movies · Trakt" (addon name first reads oddly as a row title). */
    private fun cleanName(name: String, addonName: String): String {
        val m = Regex("^(.+?)\\s+-\\s+(.+)$").find(name) ?: return name
        val (prefix, rest) = m.destructured
        if (!addonName.startsWith(prefix, ignoreCase = true)) return name
        return rest.replaceFirstChar { it.uppercase() } + " · " + prefix.replaceFirstChar { it.uppercase() }
    }

    /** The user's order, with rows they haven't placed yet (e.g. a new addon's) at their default spot. */
    private fun applyOrder(defaults: List<Row>, order: List<String>): List<Row> {
        if (order.isEmpty()) return defaults
        val byKey = defaults.associateBy { it.key }
        val result = order.mapNotNull { byKey[it] }.toMutableList()
        defaults.forEachIndexed { i, row ->
            if (result.any { it.key == row.key }) return@forEachIndexed
            val before = defaults.subList(0, i).lastOrNull { d -> result.any { it.key == d.key } }
            val at = before?.let { b -> result.indexOfFirst { it.key == b.key } + 1 } ?: 0
            result.add(at, row)
        }
        return result
    }

    /** The rows to show on a Home tab ("" = All). */
    fun forTab(addons: List<Addon>, tab: String): List<Row> =
        all(addons).filter { isOn(it) && it.showsOn(tab) }

    // --- Loading -------------------------------------------------------------------------------

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Loaded>>()
    private const val FRESH_MS = 15 * 60_000L

    fun cached(key: String): Loaded? = cache[key]?.second

    /** Bumped by pull to refresh: rows reload (showing their old items until the new ones arrive). */
    var refreshTick by appState { mutableIntStateOf(0) }
        private set

    /**
     * Rows that came back empty (or failed) on a tab, with when. Home leaves them out for a while:
     * otherwise each one, scrolled back into view, shows a full-height placeholder, asks its addon
     * again and collapses, which eats the scroll ("stuck" scrolling back up with many addons).
     */
    private val emptyRows = appState { androidx.compose.runtime.mutableStateMapOf<String, Empty>() }
    internal const val EMPTY_RETRY_MS = 10 * 60_000L

    /** Since when a row is empty, and what it was made from then (see [madeFrom]). */
    private class Empty(val at: Long, val from: Any?)

    /** Rows of your own things: when what they're made from changes, an empty one may have something. */
    private fun madeFrom(row: Row): Any? = when (row.kind) {
        Kind.UP_NEXT -> upNextKey()
        Kind.BECAUSE -> becauseSeed(row.type)?.metaId
        Kind.LIBRARY -> Core.library.items.value.size
        Kind.NEW_EPISODES -> Core.upcoming.releases.value.hashCode()
        Kind.DOWNLOADED -> OfflineDownloads.store.items.value.count { it.status == DownloadStatus.COMPLETED }
        else -> null
    }

    fun markEmpty(tab: String, row: Row, now: Long = System.currentTimeMillis()) {
        val from = madeFrom(row)
        val e = emptyRows["$tab|${row.key}"]
        if (e == null || e.from != from || now - e.at >= EMPTY_RETRY_MS) emptyRows["$tab|${row.key}"] = Empty(now, from)
    }
    fun markFilled(tab: String, row: Row) { emptyRows.remove("$tab|${row.key}") }

    /** The rows worth showing on [tab]: those not known to be empty (tried again after [EMPTY_RETRY_MS]). */
    fun shown(rows: List<Row>, tab: String, now: Long = System.currentTimeMillis()): List<Row> =
        rows.filter { r -> emptyRows["$tab|${r.key}"]?.let { now - it.at >= EMPTY_RETRY_MS || it.from != madeFrom(r) } ?: true }

    fun refresh() {
        // Answers kept on disk before now aren't reused either: everything really reloads.
        AddonClient.refreshAll()
        emptyRows.clear()
        cache.replaceAll { _, v -> 0L to v.second }
        HomeTabs.markStale()
        refreshTick++
    }

    /** [keepEmpty]: an empty result is a real answer (e.g. nothing up next), not a failed request. */
    private suspend fun cachedLoad(key: String, maxAge: Long = FRESH_MS, keepEmpty: Boolean = false, block: suspend () -> Loaded?): Loaded {
        val now = System.currentTimeMillis()
        cache[key]?.let { (at, v) -> if (now - at < maxAge) return v }
        val v = runCatching { block() }.getOrNull() ?: return cache[key]?.second ?: Loaded(emptyList())
        if (keepEmpty || v.items.isNotEmpty()) cache[key] = now to v
        return v
    }

    /** What [lastKnown] found on disk, until the row has loaded. */
    private val known = java.util.concurrent.ConcurrentHashMap<String, Loaded>()

    /**
     * What a row shows the moment it appears, without waiting: the last result, or nothing when it's
     * certain to be empty. Null means "still loading". Rows scroll in and out of the list all the
     * time; showing a loading block that then turns into nothing made the list jump.
     */
    fun initial(row: Row): Loaded? = when (row.kind) {
        Kind.CATALOG -> HomeTabs.cachedRow(row.addon!!, row.catalog!!)?.let { l -> Loaded(l.map { it.item() }) }
        Kind.GENRE, Kind.LATEST -> cached("${rowKey(row.addon!!, row.catalog!!)}|${row.genre}")
        Kind.ANIME -> cached("anime:${rowKey(row.addon!!, row.catalog!!)}")
        Kind.BECAUSE -> {
            val seed = becauseSeed(row.type)
            if (seed == null || HomeTabs.genreCatalog(Core.addons.addons.value, row.type) == null) Loaded(emptyList())
            else cached("because:${row.type}:${seed.metaId}")
        }
        Kind.UP_NEXT -> if (upNextShows().isEmpty()) Loaded(emptyList()) else cached(upNextKey())
        else -> null
    } ?: known[row.key]

    /**
     * What a catalog row held the last time it loaded (kept on disk, any age), shown while it
     * loads again: on opening the app, rows from a slow addon (Kitsu) show their last posters at
     * once instead of a placeholder. Null for rows Kinostash builds itself.
     */
    suspend fun lastKnown(row: Row): Loaded? = known[row.key] ?: when (row.kind) {
        Kind.CATALOG, Kind.GENRE, Kind.LATEST ->
            AddonClient.cachedCatalog(row.addon!!, row.catalog!!, genre = row.genre)
                ?.distinctBy { it.type + it.id }?.takeIf { it.isNotEmpty() }?.let { l -> Loaded(l.map { it.item() }) }
                ?.also { known[row.key] = it }
        else -> null
    }

    private fun MetaPreview.item() = Item(type, id, name, poster, releaseInfo, imdbRating)

    private suspend fun meta(type: String, id: String): MetaDetail? =
        MetaCache.load(type, id)

    /**
     * Contents of a row that comes from the network (catalogs, because-you-watched, up next). When its
     * addon fails or is down, that's what it had the last time rather than nothing.
     */
    suspend fun load(row: Row): Loaded {
        val fresh = loadNow(row)
        currentCoroutineContext().ensureActive() // (called off half way, by a refresh: then this isn't an answer)
        if (fresh.items.isEmpty()) return known[row.key] ?: fresh
        known.remove(row.key)
        return fresh
    }

    private val fetching = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Fetches a [row] before it's needed: [initial] has it from then on. Null when there's nothing to fetch, or it's being fetched. */
    suspend fun ahead(row: Row): Loaded? {
        if (row.kind == Kind.NEW_EPISODES || row.kind == Kind.LIBRARY || row.kind == Kind.DOWNLOADED || initial(row) != null || !fetching.add(row.key)) return null
        return try { lastKnown(row); load(row) } finally { fetching -= row.key }
    }

    private suspend fun loadNow(row: Row): Loaded = when (row.kind) {
        Kind.CATALOG -> Loaded(HomeTabs.loadRow(row.addon!!, row.catalog!!).map { it.item() })
        Kind.GENRE, Kind.LATEST -> cachedLoad("${rowKey(row.addon!!, row.catalog!!)}|${row.genre}") {
            Loaded(AddonClient.catalog(row.addon, row.catalog, genre = row.genre).distinctBy { it.type + it.id }.map { it.item() })
        }
        Kind.ANIME -> cachedLoad("anime:${rowKey(row.addon!!, row.catalog!!)}", 6 * 60 * 60_000L) { animeFrom(row.addon, row.catalog) }
        Kind.BECAUSE -> because(row.type) ?: Loaded(emptyList())
        Kind.UP_NEXT -> upNext()
        else -> Loaded(emptyList())
    }

    /**
     * The anime in a general catalog's Animation genre. Most of it isn't anime, so this reads six
     * pages, all at once after the first (which tells the page size).
     */
    private suspend fun animeFrom(a: Addon, c: CatalogDef): Loaded = coroutineScope {
        val list = async { AnimeIds.ensure() }
        val first = AddonClient.catalog(a, c, genre = "Animation")
        val size = first.size
        val rest = if (size == 0) emptyList() else (1 until 6).map { i ->
            async { runCatching { AddonClient.catalog(a, c, genre = "Animation", skip = i * size) }.getOrDefault(emptyList()) }
        }.awaitAll().flatten()
        list.await()
        Loaded((first + rest).filter { AnimeIds.isAnime(it) }.distinctBy { it.id }.take(40).map { it.item() })
    }

    /**
     * The title "because you watched" is based on: the one you watched most recently. Anime counts
     * for the anime row only.
     */
    fun becauseSeed(type: String) = Core.history.view().latest
        .firstOrNull { if (type == HomeTabs.ANIME) AnimeIds.isAnime(it.metaId) else it.type == type && !AnimeIds.isAnime(it.metaId) }

    /**
     * Popular titles sharing the genres of what you watched last: titles in both of its main genres
     * first. Skips what you've already watched.
     */
    private suspend fun because(type: String): Loaded? {
        val seed = becauseSeed(type) ?: return null
        return cachedLoad("because:$type:${seed.metaId}", keepEmpty = true) {
            val m = meta(seed.type, seed.metaId) ?: return@cachedLoad null
            // Anime recommendations come from an anime catalog (Kitsu); "Animation" says nothing there.
            val (a, c) = HomeTabs.genreCatalog(Core.addons.addons.value, type) ?: return@cachedLoad null
            val wanted = m.genres.filter { type != HomeTabs.ANIME || it !in setOf("Animation", "Anime") }
                .mapNotNull { g -> matchGenre(g, c.genres) }.distinct().take(2)
            if (wanted.isEmpty()) return@cachedLoad null
            val lists = coroutineScope { wanted.map { g -> async { runCatching { AddonClient.catalog(a, c, genre = g) }.getOrDefault(emptyList()) } }.awaitAll() }
            val seen = Core.history.entries.value.map { it.metaId }.toSet()
            val score = linkedMapOf<String, Pair<MetaPreview, Int>>()
            lists.forEach { l -> l.forEach { p -> score[p.id] = p to ((score[p.id]?.second ?: 0) + 1) } }
            val items = score.values.filter { (p, _) -> p.id != seed.metaId && p.id !in seen && !Core.history.isWatched(p.id) && (type == HomeTabs.ANIME || !AnimeIds.isAnime(p)) }
                .sortedByDescending { it.second } // stable: keeps popularity order within the same score
                .map { it.first.item() }.take(30)
            Loaded(items, "Because you watched ${m.name.ifBlank { seed.name }}")
        }
    }

    /** Map a title's genre to one the catalog filters by ("Science Fiction" → "Sci-Fi"). */
    private fun matchGenre(g: String, options: List<String>): String? {
        options.firstOrNull { it.equals(g, true) }?.let { return it }
        val alias = mapOf("science fiction" to "Sci-Fi", "sci-fi & fantasy" to "Sci-Fi", "action & adventure" to "Action", "war & politics" to "War", "kids" to "Family")
        return alias[g.lowercase()]?.takeIf { it in options }
    }

    /** Series you've finished an episode of lately (and aren't in the middle of an episode of). */
    internal fun upNextShows(): List<String> = Core.history.view().watchedShows.take(12)

    /** Changes whenever an episode is marked watched here or on another device, so up next is worked out again. */
    private fun upNextKey() = "up_next:" + Core.history.view().episodes.hashCode() + ":" + upNextShows().hashCode()

    /** The next unwatched, already released episode of each series you've finished an episode of lately. */
    private suspend fun upNext(): Loaded = cachedLoad(upNextKey(), keepEmpty = true) { upNextNow(upNextShows()) }

    private suspend fun upNextNow(shows: List<String>): Loaded = Loaded(nextEpisodes(shows).mapNotNull { n ->
        val next = n.video ?: return@mapNotNull null; val m = n.meta ?: return@mapNotNull null
        Item("series", n.show, m.name, m.poster, "S${next.season}E${next.episode}" + next.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty())
    })

    /** What comes next in a [show]: no [video] when there's nothing (yet), no [meta] when its page can't be loaded. */
    internal class Next(val show: String, val meta: MetaDetail?, val video: app.kinostash.android.data.Video?)

    /** The next unwatched episode that's out, for each of [shows]. */
    internal suspend fun nextEpisodes(shows: List<String>): List<Next> {
        val now = System.currentTimeMillis()
        val gate = Semaphore(4)
        return coroutineScope {
            shows.map { id ->
                async {
                    gate.withPermit {
                        val m = runCatching { meta("series", id) }.getOrNull() ?: return@withPermit Next(id, null, null)
                        val eps = m.videos.filter { (it.season ?: 0) > 0 && (it.releasedAt ?: Long.MAX_VALUE) <= now }.sortedWith(compareBy({ it.season }, { it.episode }))
                        val next = Core.history.of(id).nextIn(eps.map { it.id })
                        Next(id, m, eps.firstOrNull { it.id == next })
                    }
                }
            }.awaitAll()
        }
    }
}

/** [HomeRows.shown], looked at again when something of yours changes that an empty row might be made from. */
@Composable
fun rememberShownRows(rows: List<HomeRows.Row>, tab: String): List<HomeRows.Row> {
    val watched by Core.history.watchedIds.collectAsState()
    val library by Core.library.items.collectDerived { it.size }
    val releases by Core.upcoming.releases.collectAsState()
    val downloaded by OfflineDownloads.store.items.collectDerived { all -> all.count { it.status == DownloadStatus.COMPLETED } }
    return remember(rows, tab, watched, library, releases, downloaded) { derivedStateOf { HomeRows.shown(rows, tab) } }.value
}

/**
 * The contents of a Home row for a tab, or null while loading. Rows built from data on this device
 * update straight away; the others load once and are cached for a while. On the Movies and Series
 * tabs anime is left out; on the Anime tab only anime is kept.
 */
@Composable
fun rememberRowContent(row: HomeRows.Row, tab: String): HomeRows.Loaded? {
    val loaded = rawRowContent(row, tab)
    if (row.addon != null && loaded?.items?.isNotEmpty() == true) app.kinostash.android.data.FirstSight()
    val animeVersion by AnimeIds.version.collectAsState()
    return remember(loaded, tab, animeVersion) {
        if (loaded == null || tab.isEmpty() || row.type == HomeTabs.ANIME) loaded
        else loaded.copy(items = loaded.items.filter { HomeTabs.accepts(tab, it.type, it.id) })
    }
}

@Composable
private fun rawRowContent(row: HomeRows.Row, tab: String): HomeRows.Loaded? {
    when (row.kind) {
        HomeRows.Kind.NEW_EPISODES -> {
            val releases by Core.upcoming.releases.collectAsState()
            val watched by Core.history.watchedIds.collectAsState()
            return remember(releases, watched) {
                HomeRows.Loaded(HomeTabs.newEpisodes(releases).map { HomeRows.Item("series", it.metaId, it.showName, it.poster, HomeTabs.episodeLabel(it)) })
            }
        }
        HomeRows.Kind.LIBRARY -> {
            val library by Core.library.items.collectAsState()
            val started by Core.history.entries.collectDerived { h -> h.mapTo(HashSet()) { it.metaId } }
            val watched by Core.history.watchedIds.collectAsState()
            val animeVersion by AnimeIds.version.collectAsState()
            return remember(library, started, watched, row.type, animeVersion) {
                HomeRows.Loaded(
                    library.filter { HomeTabs.accepts(row.type, it.type, it.id) && it.id !in started && !Core.history.isWatched(it.id) }
                        .sortedByDescending { it.addedAt }
                        .map { HomeRows.Item(it.type, it.id, it.name, it.poster) },
                )
            }
        }
        HomeRows.Kind.DOWNLOADED -> {
            val loaded by OfflineDownloads.store.items.collectDerived { downloads ->
                HomeRows.Loaded(
                    downloads.filter { it.status == DownloadStatus.COMPLETED && it.metaId != null }
                        .sortedByDescending { it.addedAt }.distinctBy { it.metaId }
                        .map { HomeRows.Item(it.metaType ?: "movie", it.metaId!!, it.showName ?: it.title, it.poster) },
                )
            }
            return loaded
        }
        else -> {
            // Because-you-watched and up-next depend on what you've watched; reload when that changes.
            // Addon catalog rows don't depend on history at all: they don't collect it.
            val dep: Any = when (row.kind) {
                HomeRows.Kind.BECAUSE -> Core.history.entries.collectDerived(row.type) { HomeRows.becauseSeed(row.type)?.metaId ?: "" }.value
                HomeRows.Kind.UP_NEXT -> Core.history.entries.collectDerived { Core.history.view().episodes }.value
                else -> Unit
            }
            var loaded by remember(row.key) { mutableStateOf(HomeRows.initial(row)) }
            LaunchedEffect(row.key, dep, HomeRows.refreshTick) {
                // Nothing in memory yet (just opened): show the last posters kept on disk while it loads.
                if (loaded == null) HomeRows.lastKnown(row)?.let { loaded = it }
                loaded = HomeRows.load(row)
            }
            return loaded
        }
    }
}

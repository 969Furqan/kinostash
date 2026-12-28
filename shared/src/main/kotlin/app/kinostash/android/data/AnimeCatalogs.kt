package app.kinostash.android.data

import app.kinostash.android.Core
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Anime by season (what's new), and the most popular by genre. No addon has the first, and the default ones don't know anime at all.
 * Kitsu says which titles, and its addon the IMDb number and the picture of each; they open and play with the addons you have.
 */
object AnimeCatalogs {
    private const val URL = "kinostash:anime"
    private const val KITSU = "https://kitsu.io/api/edge/anime"
    private const val NAMES = "https://anime-kitsu.strem.fun/catalog/anime/kitsu-anime-list"
    private const val PAGE = 20
    private const val SEASONS = 16
    private val GENRES = linkedMapOf(
        "Action" to "action", "Adventure" to "adventure", "Comedy" to "comedy", "Drama" to "drama", "Fantasy" to "fantasy", "Historical" to "historical",
        "Horror" to "horror", "Isekai" to "isekai", "Magic" to "magic", "Martial Arts" to "martial-arts", "Mecha" to "mecha", "Music" to "music",
        "Mystery" to "mystery", "Psychological" to "psychological", "Romance" to "romance", "School" to "school", "Sci-Fi" to "science-fiction",
        "Slice of Life" to "slice-of-life", "Sports" to "sports", "Supernatural" to "supernatural", "Thriller" to "thriller",
    )
    /** Stands in for today in tests. */
    internal var today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) }

    /** "Fall 2026" */
    fun season(d: LocalDate): String = listOf("Winter", "Spring", "Summer", "Fall")[(d.monthValue - 1) / 3] + " ${d.year}"

    /** The one to look at now. (In its first two weeks a season has next to nothing to watch yet.) */
    val newest: String get() = season(today().minusDays(14))

    val seasons: CatalogDef get() = CatalogDef("anime", "seasons", "New", supportsSearch = false, requiresExtra = true,
        genres = (0 until SEASONS).map { season(today().withDayOfMonth(1).minusMonths(3L * it)) })
    val popular = CatalogDef("anime", "popular", "Popular", supportsSearch = false, requiresExtra = false, genres = GENRES.keys.toList())
    val addon: Addon get() = Addon(URL, "kinostash.anime", "Kitsu", "", "", null, listOf("anime"), listOf(seasons, popular), emptyMap())

    /** Whether anything among [addons] can open what's in here. */
    fun usable(addons: List<Addon>) = addons.any { it.supports("meta", "series", "tt0000001") }

    fun isOurs(a: Addon) = a.transportUrl == URL

    internal fun question(c: CatalogDef, skip: Int, option: String?): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val what = if (c.id == "seasons") (option ?: newest).split(' ').let { (s, y) -> listOf("filter[season]" to s.lowercase(), "filter[seasonYear]" to y, "filter[status]" to "current,finished") }
            else listOfNotNull(GENRES[option]?.let { "filter[categories]" to it })
        val all = what + listOf("sort" to "-userCount", "page[limit]" to "$PAGE", "page[offset]" to "$skip", "fields[anime]" to "slug")
        return "$KITSU?" + all.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
    }

    /** [get] fetches a page of either; null when it doesn't have it (from what's kept). */
    internal suspend fun page(c: CatalogDef, skip: Int, option: String?, get: suspend (String) -> JSONObject?): List<MetaPreview>? {
        val ids = get(question(c, skip, option))?.optJSONArray("data")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) } } ?: return null
        if (ids.isEmpty()) return emptyList()
        val said = get("$NAMES/lastVideosIds=${ids.joinToString(",") { "kitsu:$it" }}.json") ?: return null
        val metas = said.optJSONArray("metasDetailed") ?: said.optJSONArray("metas") ?: return null
        return AddonClient.parseCatalog(c, JSONObject().put("metas", metas))
            // (One without an IMDb number only opens with an addon that knows Kitsu's.)
            .filter { m -> m.id.startsWith("tt") || Core.addons.addons.value.any { it.supports("meta", m.type, m.id) } }
            .distinctBy { it.id }
    }
}

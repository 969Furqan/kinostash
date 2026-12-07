package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.optStr
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Home's Upcoming tab: movies that aren't out yet, with their release dates. The list comes from the
 * relay (TMDB, when the relay has a TMDB key) plus any title in the installed movie catalogs whose
 * release date is still ahead.
 */
object UpcomingMovies {
    data class Result(val movies: List<MetaPreview>, val fromTmdb: Boolean)

    private const val MAX_AGE_MS = 60 * 60_000L
    @Volatile private var cached: Pair<Long, Result>? = null
    fun cached(): Result? = cached?.second

    suspend fun load(now: Long = System.currentTimeMillis()): Result {
        cached?.let { (at, r) -> if (now - at < MAX_AGE_MS) return r }
        val (tmdb, fromAddons) = coroutineScope {
            val t = async { runCatching { fromRelay() }.getOrNull() }
            val a = async { fromCatalogs() }
            t.await() to a.await()
        }
        val movies = (tmdb.orEmpty() + fromAddons)
            .filter { (it.releasedAt ?: 0) > now && it.poster != null }
            .distinctBy { it.id }
            .sortedBy { it.releasedAt }
        val r = Result(movies, tmdb != null)
        if (movies.isNotEmpty()) cached = now to r
        return r
    }

    private suspend fun fromRelay(): List<MetaPreview> {
        val arr = AddonClient.getJson(Core.settings.relayUrl.trimEnd('/') + "/upcoming/movie.json").optJSONArray("metas") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val m = arr.getJSONObject(i)
            MetaPreview(m.optStr("id") ?: return@mapNotNull null, "movie", m.optString("name"), m.optStr("poster"), m.optStr("releaseInfo"), released = m.optStr("released"))
        }
    }

    // Popular lists often carry a few films that are announced but not out yet, with their dates.
    private suspend fun fromCatalogs(): List<MetaPreview> = coroutineScope {
        val year = LocalDate.now().year
        val addons = Core.addons.addons.value
        val plain = addons.flatMap { a -> a.catalogs.filter { !it.requiresExtra && HomeRows.effectiveType(it) == "movie" }.map { a to it } }
        // Year catalogs (Cinemeta's "New"): this year's and next year's.
        val byYear = addons.flatMap { a ->
            a.catalogs.filter { it.type == "movie" && it.requiresExtra }.flatMap { c ->
                listOf(year, year + 1).map { it.toString() }.filter { it in c.genres }.map { y -> Triple(a, c, y) }
            }
        }
        (plain.map { (a, c) -> async { runCatching { HomeTabs.loadRow(a, c) }.getOrDefault(emptyList()) } } +
            byYear.map { (a, c, y) -> async { runCatching { AddonClient.catalog(a, c, genre = y) }.getOrDefault(emptyList()) } })
            .awaitAll().flatten().filter { it.type == "movie" }
    }

    /** "Dec 18". */
    fun shortDate(ms: Long): String = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).format(day(ms))

    /** "Fri, Dec 18, 2026". */
    fun longDate(ms: Long): String = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault()).format(day(ms))

    /**
     * Release dates are calendar days (TMDB and Cinemeta give midnight UTC), so read them in UTC;
     * otherwise a 18 December release would show as the 17th west of Greenwich.
     */
    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.of("UTC")).toLocalDate()

    /** Movies grouped by month ("December 2026"), each with its date as the poster's subtitle. */
    fun byMonth(movies: List<MetaPreview>): List<Pair<String, List<MetaPreview>>> =
        movies.groupBy { m -> day(m.releasedAt!!).withDayOfMonth(1) }.toSortedMap().map { (month, list) ->
            "${month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()).replaceFirstChar { it.uppercase() }} ${month.year}" to
                list.map { it.copy(releaseInfo = shortDate(it.releasedAt!!)) }
        }

    /** The next episode of each series in your library that hasn't aired yet. */
    fun libraryEpisodes(now: Long = System.currentTimeMillis()): List<HomeRows.Item> =
        Core.upcoming.upcoming(now).distinctBy { it.metaId }.map { r ->
            val date = Instant.ofEpochMilli(r.releasedAt).atZone(ZoneId.systemDefault()).toLocalDate()
            HomeRows.Item("series", r.metaId, r.showName, r.poster, listOf(r.code, DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).format(date)).filter { it.isNotEmpty() }.joinToString(" · "))
        }
}

/** The Upcoming tab's contents, or null while loading. */
@Composable
fun rememberUpcoming(): UpcomingMovies.Result? {
    val addons by Core.addons.addons.collectAsState()
    var result by remember { mutableStateOf(UpcomingMovies.cached()) }
    LaunchedEffect(addons) { if (addons.isNotEmpty()) result = UpcomingMovies.load() }
    return result
}

/** TMDB's terms ask apps that use its API to say so. */
const val TMDB_NOTICE = "Release dates from TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB."

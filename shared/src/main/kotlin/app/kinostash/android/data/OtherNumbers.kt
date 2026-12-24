package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.math.abs

/**
 * Anime go by two numberings. IMDb's has a whole show with its seasons ("tt2560140:2:1"); Kitsu's has each season as a show
 * of its own ("kitsu:8671:1"). Addons find other copies under the one than under the other, and of many a Chinese show
 * there's nothing at all under IMDb's. This tells what a video is called in the other one. And a catalog may name it by the
 * number of yet another site ("tmdb:107116:1:1"), which hardly any addon with copies knows: for those it tells both.
 *
 * Kitsu says it for the better known shows. For the rest the day tells: a season of one is a season of the other when it
 * began on the very same day. (Counting episodes doesn't do, as the two cut their seasons differently, and by the name alone
 * a drawn show would be taken for the one with actors.)
 */
class OtherNumbers(private val file: File?, scope: CoroutineScope, private val page: suspend (type: String, id: String) -> MetaDetail?) {

    /** The [count] episodes from [at] on ("2:1", as IMDb counts) are Kitsu's [show], from its [first]. */
    internal data class Part(val at: String, val show: String, val first: Int, val count: Int)

    private class Known(val day: Long, val parts: List<Part>)

    private val known: LinkedHashMap<String, Known> by lazy { load() }
    private val finding = AddonHttp.SingleFlight<String, List<Part>>(scope)

    /**
     * What a video is called elsewhere. [through]: it's counted through all the seasons, though the show with this number is only the
     * first of them. Files that say which season they're from have to be of [season] then (null: any), or of the first, for those who
     * make a single one of it.
     */
    data class Name(val id: String, val through: Boolean = false, val season: Int? = null) {
        /** Whether a file of this name, found under [id], can be the episode: "Season 3 Episode 41" isn't the show's 41st. */
        fun fits(file: String?): Boolean = !through || season == null || file == null || FileTitle.episode(file).let { it?.first == null || it.first == 1 || it.first == season }
    }

    /** What [videoId] is called in the other numbering, the likeliest first. Empty when it's no anime, or nobody knows. */
    suspend fun all(type: String, videoId: String): List<Name> = try {
        when {
            videoId.startsWith(KITSU) -> onImdb(type, videoId)?.let { listOf(Name(it)) + through(it) }.orEmpty()
            type != "series" -> emptyList()
            IMDB_EPISODE.matches(videoId) -> onKitsu(videoId.substringBefore(':'), videoId)
            ELSEWHERE.matches(videoId) -> {
                val show = videoId.split(':').take(2).joinToString(":")
                val there = if (AT_KITSU.any(show::startsWith)) exactly(show, videoId) else onKitsu(show, videoId)
                val imdb = there.firstOrNull()?.takeIf { !it.through }?.let { onImdb(type, it.id) }
                there + listOfNotNull(imdb?.let(::Name)) + (if (there.any { it.through } || imdb == null) emptyList() else through(imdb))
            }
            else -> emptyList()
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }

    suspend fun of(type: String, videoId: String): String? = all(type, videoId).firstOrNull()?.id

    /** [imdb]'s episode, counted through its seasons. */
    private suspend fun through(imdb: String): List<Name> = if (IMDB_EPISODE.matches(imdb)) onKitsu(imdb.substringBefore(':'), imdb).filter { it.through } else emptyList()

    /** Kitsu knows MyAnimeList's, AniList's and AniDB's numbers, which make a show of each season, too. */
    private suspend fun exactly(show: String, videoId: String): List<Name> {
        val n = videoId.substringAfterLast(':').toIntOrNull()
        return listOfNotNull(AddonClient.meta(TitleFinder.animeAddon ?: return emptyList(), "series", show)?.videos?.firstOrNull { it.id.startsWith(KITSU) && number(it) == n }?.let { Name(it.id) })
    }

    private suspend fun onImdb(type: String, videoId: String): String? {
        val show = videoId.split(':').take(2).joinToString(":")
        val m = AddonClient.meta(TitleFinder.animeAddon ?: return null, type, show) ?: return null
        return if (videoId == show) m.imdbId?.takeIf { type == "movie" && m.type == "movie" } else m.videos.firstOrNull { it.id == videoId }?.imdbId
    }

    private suspend fun onKitsu(show: String, videoId: String): List<Name> {
        val m = page("series", show)?.takeIf(::fromTheEast) ?: return emptyList()
        val order = inOrder(m)
        val i = order.indexOfFirst { it.id == videoId }
        if (i < 0) return emptyList()
        val had = synchronized(known) { known[show] }
        val names = placed(had?.parts.orEmpty(), order, i)
        if (had != null && (today() - had.day < AGAIN_DAYS || names.any { !it.through })) return names
        return try { placed(finding.run(show) { find(m, order).also { p -> keep(show, p) } }, order, i) } catch (e: CancellationException) { throw e } catch (e: Exception) { if (names.isEmpty()) throw e else names }
    }

    /**
     * Kitsu's names for the episode at [i], as the [parts] have it. Shows that go on and on are released with their episodes counted
     * through, and so addons list them, under the first part: "100" of that rather than "36" of the second. Only where the site
     * itself counts them through is it certain which one that is, though: elsewhere there may be a season that's missing here.
     */
    private fun placed(parts: List<Part>, order: List<Video>, i: Int): List<Name> {
        val at = parts.mapNotNull { p -> order.indexOfFirst { "${it.season}:${it.episode}" == p.at }.takeIf { it >= 0 }?.let { it to p } }.sortedBy { it.first }
        val own = at.lastOrNull { (from, p) -> i in from until from + p.count }
        val first = at.firstOrNull()?.takeIf { (from, p) -> from == 0 && p.first == 1 && order[0].episode == 1 }
        val through = if (first == null || own === first || order[i].season != order[0].season || order[i].episode != i + 1) null else {
            // (Which season it's in: the one after those before it, if they're all known. More than any season has: then it is counted through, whatever they call it.)
            val before = at.takeWhile { it !== own }
            val season = if (own != null && (before + own).zipWithNext().all { (a, b) -> a.first + a.second.count == b.first }) before.size + 1 else 1
            Name("${first.second.show}:${i + 1}", true, season.takeIf { i < at.maxOf { it.second.count } })
        }
        return listOfNotNull(own?.let { (from, p) -> Name("${p.show}:${p.first + i - from}") }, through)
    }

    // --- Finding them ---------------------------------------------------------------------------

    private class Hit(val id: String, val names: List<String>, val year: Int?)
    private class Show(val hit: Hit, val episodes: List<Video>)
    /** A [Part] by where in the row of all episodes it begins. */
    private class Place(val from: Int, val show: Show, val first: Int, var count: Int)

    /** Which of Kitsu's shows [m]'s episodes are. Throws when Kitsu can't be asked: then it isn't known. */
    internal suspend fun find(m: MetaDetail, order: List<Video> = inOrder(m)): List<Part> = coroutineScope {
        val kitsu = TitleFinder.animeAddon ?: return@coroutineScope emptyList()
        val days = order.map(::day)
        val years = days.mapNotNullTo(HashSet()) { d -> d?.let { LocalDate.ofEpochDay(it).year } }
        val hits = listOf(m.name, m.name.substringBefore(':').trim()).distinct().map { async { search(kitsu, it) } }.awaitAll().flatten()
            .distinctBy { it.id }.filter { it.year == null || it.year in years }.take(MOST)
        val shows = hits.map { h -> async { Show(h, AddonClient.meta(kitsu, "series", h.id)?.let(::inOrder).orEmpty()) } }.awaitAll().filter { it.episodes.isNotEmpty() }

        val at = HashMap<String, Int>().apply { order.forEachIndexed { i, v -> put(v.id, i) } }
        val places = ArrayList<Place>()
        // (Some have an older title's numbers there, or count the seasons differently. The day tells for those, too.)
        val (told, untold) = shows.partition { s -> s.episodes.any { it.imdbId in at } }
        for (s in told) {
            var run: Place? = null
            for (v in s.episodes) {
                val i = v.imdbId?.let(at::get); val n = number(v)
                val r = run
                if (i == null || n == null) run = null
                else if (r != null && i == r.from + r.count && n == r.first + r.count) r.count++
                else run = Place(i, s, n, 1).also { places += it }
            }
        }

        // Where a season begins, or where the show before has ended, or after a long pause (a site may count them all through).
        fun pause(i: Int) = i == 0 || order[i].season != order[i - 1].season || days[i]?.let { d -> days[i - 1]?.let { d - it > PAUSE_DAYS } } == true
        fun begins(i: Int) = pause(i) || places.any { it.from + it.count == i }
        fun until(i: Int): Int { var j = i + 1; while (j < order.size && !pause(j)) j++; return j }
        fun taken(i: Int) = places.any { i in it.from until it.from + it.count }
        val left = untold.filterTo(ArrayList()) { number(it.episodes[0]) != null && day(it.episodes[0]) != null }
        while (true) {
            val fitting = left.mapNotNull { s ->
                val day = day(s.episodes[0])!!
                val kin = places.any { related(it.show.hit.names[0], s.hit.names[0]) }
                if (!kin && !alike(m.name, s.hit.names)) return@mapNotNull null
                // (They may be a day apart: it's another time of day there. Or some more, when it's another part of it and just as long.)
                fun near(i: Int) = days[i]?.let { d -> abs(d - day).let { it <= 1 || kin && it <= 10 && pause(i) && until(i) - i == s.episodes.size } } == true
                val i = order.indices.filter { i -> near(i) && begins(i) && !taken(i) }.minByOrNull { abs(days[it]!! - day) } ?: return@mapNotNull null
                i to s
            }
            val first = fitting.minOfOrNull { it.first } ?: break
            val season = order.drop(first).takeWhile { it.season == order[first].season }.size
            // (An extra may have come out the same day.)
            val s = fitting.filter { it.first == first }.minBy { abs(it.second.episodes.size - season) }.second
            left -= s
            // It may go on into the next seasons, but then up to the end of one.
            val end = first + s.episodes.size
            val count = when {
                end >= order.size -> order.size - first
                s.episodes.size <= season || order[end].season != order[end - 1].season -> s.episodes.size
                else -> season
            }
            places += Place(first, s, number(s.episodes[0])!!, count)
        }
        places.sortedBy { it.from }.map { Part("${order[it.from].season}:${order[it.from].episode}", it.show.hit.id, it.first, it.count) }
    }

    private suspend fun search(kitsu: Addon, name: String): List<Hit> {
        val c = CatalogDef("anime", "kitsu-anime-list", "Kitsu", supportsSearch = true, requiresExtra = true)
        val metas = AddonClient.getJson(AddonClient.catalogUrl(kitsu, c, search = name)).optJSONArray("metas") ?: return emptyList()
        return (0 until metas.length()).mapNotNull { metas.optJSONObject(it) }.mapNotNull { m ->
            val id = m.optStr("id")?.takeIf { it.startsWith(KITSU) } ?: return@mapNotNull null
            if (m.optStr("type") == "movie" || m.optStr("animeType")?.uppercase() in NO_SHOWS) return@mapNotNull null
            Hit(id, (listOfNotNull(m.optStr("name")) + m.optJSONArray("aliases").strings()).ifEmpty { return@mapNotNull null }, m.optStr("releaseInfo")?.trim()?.take(4)?.toIntOrNull())
        }.take(PER_SEARCH)
    }

    // --- Remembering them -----------------------------------------------------------------------

    private fun load(): LinkedHashMap<String, Known> {
        val all = LinkedHashMap<String, Known>()
        runCatching {
            file?.takeIf { it.isFile }?.forEachLine { line ->
                val f = line.split(' ')
                all[f[0]] = Known(f[1].toLong(), f.drop(2).map { p -> PART.matchEntire(p)!!.destructured.let { (at, show, first, count) -> Part(at, show, first.toInt(), count.toInt()) } })
            }
        }
        return all
    }

    private suspend fun keep(show: String, parts: List<Part>) = withContext(Dispatchers.IO) {
        synchronized(known) {
            known.remove(show); known[show] = Known(today(), parts)
            while (known.size > SHOWS) known.remove(known.keys.first())
            runCatching { file?.writeAtomic(known.entries.joinToString("\n") { (s, k) -> (listOf(s, "${k.day}") + k.parts.map { "${it.at}=${it.show}:${it.first}+${it.count}" }).joinToString(" ") }) }
        }
        Unit
    }

    companion object {
        private const val KITSU = "kitsu:"
        private val IMDB_EPISODE = Regex("""tt\d+:\d+:\d+""")
        /** An episode by another site's number: "tmdb:107116:1:100", "tvdb:480594:1:1", "mal:62707:1". */
        private val ELSEWHERE = Regex("""[a-z]+:\d+(?::\d+){1,2}""")
        private val AT_KITSU = listOf("mal:", "anilist:", "anidb:")
        private val PART = Regex("""(\d+:\d+)=(kitsu:\d+):(\d+)\+(\d+)""")
        private val NO_SHOWS = setOf("MOVIE", "SPECIAL", "MUSIC")
        private val EAST = setOf("China", "CN", "Hong Kong", "HK", "Taiwan", "TW", "Japan", "JP", "South Korea", "KR", "Korea")
        /** Nothing for so long: what comes then is another season. */
        private const val PAUSE_DAYS = 21
        /** New seasons turn up now and then. */
        private const val AGAIN_DAYS = 4
        private const val PER_SEARCH = 20
        private const val MOST = 24
        private const val SHOWS = 400

        /** Ids of the kinds [videoId] may have elsewhere, to see who understands those. */
        fun kinds(videoId: String): List<String> = when {
            videoId.startsWith(KITSU) -> listOf("tt1", "${KITSU}1")
            videoId.startsWith("tt") -> listOf("${KITSU}1")
            ELSEWHERE.matches(videoId) -> listOf("${KITSU}1", "tt1")
            else -> emptyList()
        }

        /** Whether [videoId] is a number that hardly any addon with copies goes by. */
        fun isForeign(videoId: String): Boolean = !videoId.startsWith(KITSU) && ELSEWHERE.matches(videoId)

        private fun today() = System.currentTimeMillis() / 86_400_000
        private fun inOrder(m: MetaDetail) = m.videos.filter { (it.season ?: 1) > 0 && it.episode != null }
        private fun day(v: Video): Long? = v.releasedDate?.let { runCatching { LocalDate.parse(it).toEpochDay() }.getOrNull() }
        /** The episode's number as it is in its id. */
        private fun number(v: Video): Int? = v.id.substringAfterLast(':').toIntOrNull()

        private fun fromTheEast(m: MetaDetail) = AnimeIds.isAnime(m.id) || (m.genres.any { it == "Animation" || it == "Anime" } && (m.countries.isEmpty() || m.countries.any { it in EAST }))

        private val SMALL = setOf("the", "a", "an", "of", "and", "to", "in", "season", "part", "cour", "ii", "iii", "iv", "v", "vi", "vii", "viii")
        private val SEASON = Regex("""\b(?:season|part|cour|\d+(?:st|nd|rd|th)?)\b""")
        private val NUMBER = Regex("""\d+(?:st|nd|rd|th)?""")
        private fun words(s: String): Set<String> = s.lowercase().replace(Regex("""['’`]"""), "").split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.isNotEmpty() && it !in SMALL && !NUMBER.matches(it) }.mapTo(HashSet()) { if (it.length > 3) it.removeSuffix("s") else it }

        /** Whether one of the [names] may be another way of saying [title]: "A Mortal's Journey", "A Record of a Mortal's Journey to Immortality". */
        internal fun alike(title: String, names: List<String>): Boolean {
            fun ways(s: String) = listOf(s, s.substringBefore(':')).map(::words).filter { it.isNotEmpty() }.distinct()
            val mine = ways(title)
            return names.any { n -> ways(n).any { w -> mine.any { it.containsAll(w) || w.containsAll(it) } } }
        }

        /** Whether these are two seasons of a show: "Xing Chen Bian", "Xingchen Bian: Xichen Yao Hai". */
        internal fun related(a: String, b: String): Boolean {
            // (How the syllables are put together differs from one season to the next.)
            fun letters(s: String) = SEASON.replace(s.substringBefore(':').lowercase(), " ").filter { it.isLetter() }
            val x = letters(a); val y = letters(b)
            return x.commonPrefixWith(y).length >= maxOf(6, minOf(x.length, y.length) * 7 / 10)
        }
    }
}

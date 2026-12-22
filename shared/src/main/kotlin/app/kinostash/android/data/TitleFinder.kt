package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.data.AddonHttp.await
import app.kinostash.android.data.TitleLinks.Clue
import app.kinostash.android.data.TitleLinks.Named
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/**
 * Finds the title a link or message is about, from what [TitleLinks] read in it: by its id, by the
 * page the link leads to, or by its name and year. When all there is is a name, that's to be
 * searched for.
 */
object TitleFinder {
    sealed interface Found
    /** Exactly this one, at the episode [videoId] if the link was for one. */
    data class Title(val item: MetaPreview, val videoId: String? = null) : Found
    /** Only what it's called is known. */
    data class Words(val text: String) : Found
    /** No title. [name]: of the single episode it's about ([Why.ONE_EPISODE]). */
    data class None(val why: Why, val name: String? = null) : Found

    enum class Why {
        /** Nothing in it, or behind it, names a title. */
        NO_TITLE,
        /** It says which title it is, but no addon has that one. */
        UNKNOWN,
        /** An IMDb link to one episode, which doesn't say of which series. */
        ONE_EPISODE,
        /** Couldn't be looked up now. */
        NO_ANSWER,
        /** An addon's link. */
        ADDON,
    }

    /** What links led to, for coming back to one: only what's certain. */
    private val found = object : LinkedHashMap<Clue, Found>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Clue, Found>?) = size > 32
    }

    fun known(clue: Clue): Found? = synchronized(found) { found[clue] }

    /** Look [clue] up. Takes as long as the addons and the page do, up to about half a minute when they don't answer. */
    suspend fun find(clue: Clue): Found {
        known(clue)?.let { return it }
        val lookup = Lookup(clue)
        val f = lookup.run()
        // Something didn't answer, and all there is is a name: the next try may find the title itself.
        if (f is Title || (f is Words && lookup.sure)) synchronized(found) { found[clue] = f }
        return f
    }

    private class Lookup(private val clue: Clue) {
        /** Whatever was asked has answered. */
        var sure = true
            private set
        /** Why there's no title, as far as that's known. */
        private var why = None(Why.NO_TITLE)
        /** What the title with the link's id is called, when no addon here has it. */
        private var called: Named? = null

        suspend fun run(): Found {
            if (clue.addon != null) return None(Why.ADDON)
            // Opened by a link right after installing: the first addons are still on their way.
            if (!Core.addons.firstOnes(FIRST_ADDONS_MS)) return None(Why.NO_ANSWER)
            clue.id?.let { id -> byId(id, clue.type, clue.videoId)?.let { return it } }
            var named = called ?: clue.named
            if (clue.page != null && (clue.pageFirst || named == null)) {
                val page = try { readPage(clue.page) } catch (e: IOException) { noAnswer(); null }
                page?.id?.let { id -> byId(id)?.let { return it } }
                // The page's own words, if there were none, or if they add the year. (Without what kind of title it is, that's as the link has it.)
                val there = page?.named
                val said = named
                if (there != null && (said == null || (there.year != null && (SearchTop.sameName(there.name, said.name) || SearchTop.sameName(there.name, said.text)))))
                    named = there.copy(type = there.type ?: said?.type ?: clue.type)
            }
            named = named ?: clue.guess ?: return why
            named.year?.let { y -> byYear(named.name, y, named.type)?.let { return Title(it) } }
            return Words(named.text)
        }

        private fun noAnswer() { sure = false; why = None(Why.NO_ANSWER) }

        private suspend fun byId(id: String, type: String? = null, videoId: String? = null): Title? =
            when (val r = withTimeoutOrNull(ID_MS) { byIdNow(id, type, videoId) } ?: None(Why.NO_ANSWER)) {
                is Title -> r
                is None -> { if (r.why == Why.NO_ANSWER) sure = false; if (why.why == Why.NO_TITLE) why = r; null }
                is Words -> null
            }

        /**
         * The title with this id. Links to IMDb don't say whether it's a film or a series, and asking for a
         * series as a film can bring up some other film altogether: so only what isn't a series is a film.
         */
        private suspend fun byIdNow(id: String, type: String?, videoId: String?): Found {
            val imdb = id.startsWith("tt")
            val types = if (type == "movie" || type == "series") arrayOf(type) else arrayOf("series", "movie")
            val here = Core.addons.look(id, *types) { t, m -> m.name.isNotBlank() && (t == "movie" || !imdb || m.videos.isNotEmpty() || m.type == "series") }
            // An anime site's number, and no addon here goes by those: the one that does is asked, as most have an IMDb title too.
            val there = animeAddon?.takeIf { here.meta == null && !imdb && it.supports("meta", "series", id) }?.let { a -> runCatching { AddonClient.meta(a, "series", id) } }
            val m = here.meta ?: there?.getOrNull()?.takeIf { it.name.isNotBlank() }
                ?: return None(if (here.answered && there?.isFailure != true) Why.UNKNOWN else Why.NO_ANSWER)
            val kind = if (imdb) here.type!! else m.type
            // An episode's id gets an answer too, with next to nothing in it.
            if (imdb && type == null && kind == "movie" && m.poster == null && m.cast.isEmpty() && m.genres.isEmpty()) return None(Why.ONE_EPISODE, m.name)
            // Anime sites count each season as a series; the rest of Kinostash goes by the IMDb one, like the catalogs do.
            m.imdbId?.takeIf { !imdb }?.let { tt ->
                val whole = Core.addons.look(tt, kind).meta?.takeIf { it.name.isNotBlank() } ?: return@let
                val episode = m.videos.firstOrNull { it.id == videoId }?.imdbId
                return title(whole, tt, whole.type, episode?.takeIf { e -> whole.videos.any { it.id == e } })
            }
            if (here.meta == null) { // known elsewhere, but not here: its name may bring it up
                called = Named(m.name, m.releaseInfo?.trim()?.take(4)?.toIntOrNull(), if (kind == "movie") "movie" else "series")
                return None(Why.UNKNOWN)
            }
            // (By the id the addon goes by itself, whichever site's number it was asked for.)
            return title(m, if (imdb) id else m.id.ifBlank { id }, kind, videoId)
        }

        private fun title(m: MetaDetail, id: String, type: String, videoId: String?): Title {
            app.kinostash.android.ui.MetaCache.put(m) // its page opens at once
            val rating = m.imdbRating?.takeIf { (it.toDoubleOrNull() ?: 1.0) > 0.0 }
            return Title(MetaPreview(id, if (type == "movie") "movie" else "series", m.name, m.poster, m.releaseInfo, rating, anime = AnimeIds.isAnime(id)), videoId)
        }

        /** The one title of this name from that year, if a search finds exactly one. (Sites differ by a year now and then: a festival, or the cinemas.) */
        private suspend fun byYear(name: String, year: Int, type: String?): MetaPreview? {
            fun hits(l: List<AddonRepository.SearchSection>, years: IntRange) = l.flatMap { it.items }.filter { m ->
                SearchTop.sameName(m.name, name) && (type == null || m.type == type) && m.releaseInfo?.trim()?.take(4)?.toIntOrNull()?.let { it in years } == true
            }.distinctBy { it.id }
            // Knowing the kind, the first one is it. Otherwise a film and a series of that name may both turn up, but an addon that hangs isn't waited for.
            val p = Core.addons.searchFlow(name).settle(System.currentTimeMillis()) { l -> if (hits(l, year..year).isEmpty()) SEARCH_MS else if (type != null) 0 else OTHERS_MS }
            val one = hits(p.items, year..year).ifEmpty { hits(p.items, year - 1..year + 1) }.singleOrNull()
            if (one == null && (!p.complete || p.failed.isNotEmpty())) sure = false
            return one
        }
    }

    /** Goes by the numbers of Kitsu, MyAnimeList, AniList and AniDB, and knows the IMDb title and episode they stand for. (Replaced in tests.) */
    internal var animeAddon: Addon? = AddonClient.parseManifest(
        "https://anime-kitsu.strem.fun/manifest.json",
        JSONObject("""{"id":"community.anime.kitsu","name":"Anime Kitsu","resources":["meta"],"types":["anime","movie","series"],"idPrefixes":["kitsu","mal","anilist","anidb"]}"""),
    )

    // --- Pages ---------------------------------------------------------------------------------

    internal class Page(val id: String?, val named: Named?)

    private val http by lazy { AddonClient.http.newBuilder().cache(null).callTimeout(PAGE_MS, TimeUnit.MILLISECONDS).build() }

    /** What a page is about, or null if it won't say (or isn't a page). Throws when it can't be reached. */
    private suspend fun readPage(url: String): Page? {
        val request = runCatching { Request.Builder().url(url) }.getOrNull()
            ?.header("User-Agent", "Mozilla/5.0 (compatible; Kinostash)")?.header("Accept-Language", "en")?.header("Accept", "text/html,application/json;q=0.9")?.build() ?: return null
        return http.newCall(request).await { r ->
            // A short link (imdb.to/…, g.co/…): where it leads may say it all, even if that page turns apps away.
            val led = r.request.url.takeIf { it != request.url }?.let { TitleLinks.read(it.toString()) }
            if (led?.id != null) return@await Page(led.id, null)
            val said = (led?.named ?: led?.guess)?.let { Page(null, it) }
            // Too busy just now, which says nothing about the page.
            if (said == null && (r.code == 429 || r.code >= 500)) throw IOException("HTTP ${r.code}")
            val body = r.body?.takeIf { r.isSuccessful && it.contentType()?.let { t -> t.type == "text" || t.subtype.contains("json") || t.subtype.contains("html") } != false }
            val page = body?.source()?.let { source ->
                source.request(LONGEST_PAGE)
                val text = source.buffer.readString(minOf(source.buffer.size, LONGEST_PAGE), body.contentType()?.charset() ?: Charsets.UTF_8)
                runCatching { parsePage(text) }.getOrNull() // (whatever is on it can't bring the app down)
            }
            page?.takeIf { it.id != null || it.named != null } ?: said ?: page
        }
    }

    private val IMDB_LINK = Regex("""(?:imdb\.com/(?:[a-z]{2}/)?title/|imdb_?(?:id)?["'\s:=]{1,6})(tt\d{7,10})""", RegexOption.IGNORE_CASE)
    private val HEAD_TITLE = Regex("""<title[^>]*>([^<]{1,500})</title>""", RegexOption.IGNORE_CASE)
    private val META = Regex("""<meta\s[^>]{1,2000}>""", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("""&(?:#(\d{1,7})|#x([0-9a-f]{1,6})|([a-z]{2,8}));""", RegexOption.IGNORE_CASE)

    internal fun parsePage(text: String): Page {
        // A page about one title links to it on IMDb; one that links to several is about something else.
        val id = IMDB_LINK.findAll(text).map { it.groupValues[1] }.distinct().take(2).toList().singleOrNull()
        // YouTube tells what a video is called in JSON.
        if (text.startsWith("{")) return Page(id, runCatching { JSONObject(text).optString("title") }.getOrNull()?.let { TitleLinks.pageTitle(it)?.first })
        val head = text.take(HEAD)
        val tags = META.findAll(head).map { it.value }.toList()
        fun meta(name: String) = tags.firstOrNull { attribute(it, "property") == name || attribute(it, "name") == name }?.let { attribute(it, "content") }?.let(::unescape)
        val site = meta("og:site_name")
        val shared = meta("og:title")?.let { TitleLinks.pageTitle(it, site) }
        val title = HEAD_TITLE.find(head)?.let { TitleLinks.pageTitle(unescape(it.groupValues[1]), site) }
        val about = meta("og:type").orEmpty().lowercase()
        val kind = when { "episode" in about -> return Page(id, null); "movie" in about -> "movie"; "tv_show" in about -> "series"; else -> null } // (an episode's page has its own name)
        val named = if (kind != null && shared != null) shared.first.copy(year = shared.first.year ?: title?.first?.year, type = kind)
            else listOfNotNull(shared, title).let { l -> l.firstOrNull { it.first.year != null } ?: l.firstOrNull { it.second } ?: l.firstOrNull { it.first.name.length <= 60 } }?.first // a longer one is a headline
        return Page(id, named)
    }

    private fun attribute(tag: String, name: String): String? =
        Regex("""\s$name\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE).find(tag)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }

    private fun unescape(s: String): String = ENTITY.replace(s) { m ->
        val code = m.groupValues[1].toIntOrNull() ?: m.groupValues[2].toIntOrNull(16)
        if (code != null) return@replace if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
        when (m.groupValues[3].lowercase()) {
            "amp" -> "&"; "quot" -> "\""; "apos" -> "'"; "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "
            "ndash" -> "–"; "mdash" -> "—"; "bull" -> "•"; "middot" -> "·"; "hellip" -> "…"
            "lsquo" -> "‘"; "rsquo" -> "’"; "ldquo" -> "“"; "rdquo" -> "”"
            // &eacute; and the like: a letter and its mark.
            else -> ACCENTS[m.groupValues[3].drop(1).lowercase()]?.let { Normalizer.normalize("${m.groupValues[3][0]}$it", Normalizer.Form.NFC) } ?: m.value
        }
    }
    private val ACCENTS = mapOf("acute" to '\u0301', "grave" to '\u0300', "circ" to '\u0302', "uml" to '\u0308', "tilde" to '\u0303', "cedil" to '\u0327', "ring" to '\u030A', "caron" to '\u030C')

    private const val FIRST_ADDONS_MS = 15_000L
    private const val ID_MS = 12_000L
    private const val PAGE_MS = 10_000L
    private const val SEARCH_MS = 6_000L
    /** With one title found, how long after the start of the search others may still turn up. */
    private const val OTHERS_MS = 2_000L
    /** Most of a page is read (its IMDb link can be near the end), but not something endless. */
    private const val LONGEST_PAGE = 3_000_000L
    private const val HEAD = 300_000
}

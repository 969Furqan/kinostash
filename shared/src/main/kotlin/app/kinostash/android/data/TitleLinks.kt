package app.kinostash.android.data

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What a link, or a message with one, says about a title: its id, its name, or a page that tells.
 * It knows the links of the places people look films up, what apps send when sharing ("Seen
 * “Wednesday” on Netflix yet? https://…"), Stremio's links and Kinostash's own. Nothing here uses
 * the network: [TitleFinder] takes it from there.
 */
object TitleLinks {
    /** A title as something calls it. [text]: what to search for if no title of that [name] is from that [year]. */
    data class Named(val name: String, val year: Int? = null, val type: String? = null, val text: String = name)

    /**
     * [id]: exactly this title (tt0903747, kitsu:7442), at the episode [videoId] if the link is for one.
     * [type]: "movie" or "series", when the link says so.
     * [named]: what it's called; [guess]: what it may be called, if nothing better turns up.
     * [page]: where to look it up. [pageFirst]: that page knows exactly which title it is.
     * [addon]: not a title but an addon to install.
     * [copy]: a torrent or a video, which is a copy of the title.
     */
    data class Clue(
        val id: String? = null, val type: String? = null, val videoId: String? = null,
        val named: Named? = null, val guess: Named? = null,
        val page: String? = null, val pageFirst: Boolean = false,
        val addon: String? = null,
        val copy: OwnLinks.Copy? = null,
    )

    // --- Reading a text ------------------------------------------------------------------------

    /** Sites whose links people also write without "https://". */
    private val SITES = listOf(
        "imdb.com", "letterboxd.com", "boxd.it", "themoviedb.org", "trakt.tv", "justwatch.com", "rottentomatoes.com", "metacritic.com",
        "myanimelist.net", "anilist.co", "anidb.net", "kitsu.app", "kitsu.io", "thetvdb.com", "tvmaze.com", "wikipedia.org",
        "netflix.com", "primevideo.com", "disneyplus.com", "hulu.com", "max.com", "hbomax.com", "tv.apple.com", "crunchyroll.com",
        "youtube.com", "youtu.be", "strem.io", "stremio.com",
    )
    private val LINK = Regex(
        """(?:(?:https?|stremio)://|magnet:\?|(?<![\w@./-])(?:[a-z0-9-]+\.){0,5}(?:${SITES.joinToString("|") { it.replace(".", "\\.") }})/)[^\s<>"“”«»]+""",
        RegexOption.IGNORE_CASE,
    )
    private val IMDB = Regex("""(?<![A-Za-z0-9])tt\d{7,10}(?![A-Za-z0-9])""")
    private val ID = Regex("""(?<![A-Za-z0-9])(?:tt\d{7,10}|(?:kitsu|mal|anilist|anidb):\d{1,7})(?![A-Za-z0-9])""")
    /** A torrent's own number, as people pass it on without a link: only when there's nothing else (code has numbers like that too). */
    private val HASH = Regex("""[0-9a-fA-F]{40}""")
    private const val LONGEST = 4_000
    private const val LONGEST_NAME = 500
    /** The start of a very long text, but not half a link: an addon's can have all its settings in it. */
    private fun start(given: String): String = given.trim().let { t ->
        // A magnet copied with the spaces in its name as they are: it's one link all the same.
        if (t.startsWith("magnet:?", ignoreCase = true) && '\n' !in t) t.replace(" ", "%20") else given
    }.let { text -> if (text.length <= LONGEST) text else text.take(LONGEST) + text.substring(LONGEST).take(60_000).takeWhile { !it.isWhitespace() } }

    /** [read] for what's in a search box: null when that's just words to search for. */
    fun inSearch(text: String): Clue? =
        if (LINK.containsMatchIn(text.take(LONGEST)) || ID.containsMatchIn(text.take(LONGEST)) || HASH.matches(text.trim())) read(text) else null

    /** Whether [text] is a link (or an id) and nothing else. */
    fun isLink(text: String): Boolean = start(text.trim()).let { t -> (t.length >= text.trim().length) && (LINK.matches(t) || ID.matches(t) || HASH.matches(t)) }

    /**
     * What [text] (shared, selected or pasted) says about a title, and [subject], the line apps send
     * along with it (a browser: the page's name). Null when it says nothing at all.
     */
    fun read(text: String, subject: String? = null): Clue? = runCatching { parse(text, subject) }.getOrNull() // (whatever others send can't bring the app down)

    internal fun parse(text: String, subject: String?): Clue? {
        val t = start(text)
        if (HASH.matches(t.trim())) return Clue(copy = OwnLinks.Copy(t.trim().lowercase(), null))
        val links = LINK.findAll(t).map { fromLink(trimmed(it.value)) }.toList()
        val words = LINK.replace(t, " ").take(LONGEST)
        val link = links.firstOrNull { it.id != null } ?: links.firstOrNull { it.addon != null }
            ?: links.firstOrNull { it.named != null || it.page != null } ?: links.firstOrNull()
        val said = message(ID.replace(words, " "))
        val titled = subject?.let { pageTitle(it) }
        // The link's own words are about its title for certain; a message or a page's name may spell them better.
        val all = listOfNotNull(said, titled)
        val named = link?.named?.let { l -> all.firstOrNull { SearchTop.sameName(it.first.name, l.name) }?.let { l.copy(name = it.first.name) } ?: l }
            ?: all.firstOrNull { it.second }?.first
        val id = link?.id ?: ID.find(words)?.value
        if (link == null && id == null && all.isEmpty()) return null
        return (link ?: Clue()).copy(copy = links.firstNotNullOfOrNull { it.copy }, id = id, named = named, guess = ((titled ?: said)?.first ?: link?.guess).takeIf { named == null })
    }

    /** Without the punctuation of the sentence the link stood in. (A bracket that opens in the link belongs to it: "…/Dune_(2021_film)".) */
    private fun trimmed(link: String): String {
        var end = link.length
        var unopened = link.count { it == ')' } - link.count { it == '(' }
        while (end > 0) {
            val last = link[end - 1]
            if (last == ')' && unopened > 0) unopened--
            else if (last !in ".,;:!?'’…*" && !(last == ']' && '[' !in link)) break
            end--
        }
        return link.substring(0, end)
    }

    // --- Links ---------------------------------------------------------------------------------

    private val FILMS = setOf("movie", "movies", "film", "films", "filme", "pelicula", "peliculas", "m")
    private val SHOWS = setOf("tv", "show", "shows", "series", "tv-show", "tv-shows", "tv-series", "serie", "serien", "serie-tv", "anime")
    /** These say what a title is called, but not which one it is: no need to open the page if its link or the message has the name. */
    private val NAMES_ONLY = arrayOf(
        "netflix.com", "tv.apple.com", "rottentomatoes.com", "metacritic.com", "justwatch.com", "primevideo.com", "amazon.com", "disneyplus.com", "hulu.com",
        "max.com", "hbomax.com", "paramountplus.com", "peacocktv.com", "youtube.com", "youtu.be", "plex.tv",
        "myanimelist.net", "anilist.co", "anidb.net", "kitsu.app", "kitsu.io",
    )
    /** More sites whose addresses hold a title's name. Elsewhere (a newspaper, a forum) it's a guess at best. */
    private val TITLE_SITES = SITES.toTypedArray() + arrayOf(
        "simkl.com", "mubi.com", "plex.tv", "tubitv.com", "paramountplus.com", "peacocktv.com", "serializd.com", "filmweb.pl", "allocine.fr", "moviemeter.nl", "csfd.cz", "filmaffinity.com",
    )
    private val UUID_AT_END = Regex("""-?[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$""", RegexOption.IGNORE_CASE)
    private val CODE = Regex("""\d+|[A-Z0-9]{8,14}|(?:umc\.|entity-).*""")

    /** "magnet:?xt=urn:btih:…&dn=…&tr=…": which torrent, what it's called and who knows the others that have it. */
    private fun magnet(link: String): Clue {
        val said = link.substringAfter('?').replace("&amp;", "&").split('&').map { it.substringBefore('=').lowercase() to it.substringAfter('=', "") }
        fun all(name: String) = said.filter { it.first == name || it.first.startsWith("$name.") }.map { decoded(it.second.replace("+", " ")).trim() }.filter { it.isNotEmpty() }
        val name = all("dn").firstOrNull()?.take(LONGEST_NAME)
        val hash = all("xt").firstNotNullOfOrNull { x -> x.takeIf { it.startsWith("urn:btih:", ignoreCase = true) }?.substring(9)?.let(::hash) }
            ?: return Clue(guess = calledBy(name)) // (a kind the streaming server doesn't know)
        return Clue(copy = OwnLinks.Copy(hash, null, all("tr").filter { it.matches(TRACKER) }.distinct().take(20), name))
    }

    private val TRACKER = Regex("""(?:udp|https?|wss?)://.+""", RegexOption.IGNORE_CASE)
    private fun calledBy(file: String?): Named? = file?.let(FileTitle::read)?.let { Named(it.name, it.year, if (it.isSeries) "series" else null) }

    /** A torrent's number in the usual 40 digits, from those or from the shorter form some sites use. */
    private fun hash(raw: String): String? {
        if (HASH.matches(raw)) return raw.lowercase()
        if (!raw.matches(Regex("[A-Za-z2-7]{32}"))) return null
        val bits = raw.uppercase().toList().joinToString("") { c -> "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c).toString(2).padStart(5, '0') }
        return bits.chunked(4).joinToString("") { it.toInt(2).toString(16) }
    }

    /** A video's own address: it ends in the file's name. Null for other links. (What's there may be a page about it after all.) */
    private fun video(link: String): Clue? {
        val path = parts(link.substringAfter("://").dropWhile { it !in "/?#" })
        val file = path.lastOrNull() ?: return null
        val list = file.endsWith(".m3u8", ignoreCase = true) // (its own name says nothing: "master.m3u8")
        if (!FileTitle.isVideo(file) && !list) return null
        val name = (if (list) path.dropLast(1).lastOrNull() else path.takeLast(3).joinToString("/"))?.take(LONGEST_NAME)
        return Clue(copy = OwnLinks.Copy(null, link, name = name), page = link, guess = calledBy(name))
    }

    private fun fromLink(raw: String): Clue {
        if (raw.startsWith("magnet:", ignoreCase = true)) return magnet(raw)
        val link = if ("://" in raw) raw else "https://$raw"
        if (link.substringBefore('?').endsWith("/manifest.json", ignoreCase = true)) return Clue(addon = link)
        if (link.startsWith("stremio:", ignoreCase = true)) return stremio(link.substringAfter(':').trimStart('/')) ?: Clue()
        video(link)?.let { return it }
        val rest = link.substringAfter("://")
        val host = rest.takeWhile { it !in "/?#" }.substringAfterLast('@').substringBefore(':').lowercase()
        fun at(vararg sites: String) = sites.any { host == it || host.endsWith(".$it") }
        val path = parts(rest.dropWhile { it !in "/?#" })
        if (at("stremio.com", "strem.io")) return stremio(rest.substringAfter("#/", rest.substringAfter('/', ""))) ?: Clue()
        IMDB.find(decoded(link))?.let { return Clue(id = it.value) }
        // A number that is the title's id, where an addon may know it.
        val anime = when { at("kitsu.app", "kitsu.io") -> "kitsu"; at("myanimelist.net") -> "mal"; at("anilist.co") -> "anilist"; at("anidb.net") -> "anidb"; else -> null }
        if (anime != null && path.firstOrNull() == "anime") path.getOrNull(1)?.takeIf { n -> n.length <= 7 && n.all(Char::isDigit) }
            ?.let { return Clue(id = "$anime:$it", named = path.getOrNull(2)?.let { s -> slug(s) }) }
        return when {
            at("youtube.com", "youtu.be") -> {
                val video = param(link, "v") ?: path.lastOrNull().takeIf { at("youtu.be") || path.firstOrNull() in setOf("shorts", "live", "embed") }
                Clue(page = video?.let { "https://www.youtube.com/oembed?format=json&url=" + encoded("https://www.youtube.com/watch?v=$it") })
            }
            at("netflix.com") -> Clue(page = path.lastOrNull { it.all(Char::isDigit) }?.let { "https://www.netflix.com/title/$it" })
            at("wikipedia.org") -> Clue(named = path.drop(1).takeIf { path.firstOrNull() == "wiki" && it.isNotEmpty() }?.let { pageTitle(it.joinToString("/").replace('_', ' '))?.first }, page = link, pageFirst = true)
            // (Google asks some visitors a question first, and has the search they were after in "continue".)
            Regex("""(?:.*\.)?google(?:\.[a-z]{2,3}){1,2}""").matches(host) && (path.firstOrNull() == "search" || param(link, "continue") != null) ->
                param(link, "continue")?.takeIf { "://" in it && it.length < link.length }?.let(::fromLink) ?: Clue(named = param(link, "q")?.let { pageTitle(it)?.first })
            else -> {
                // Most sites say it in the address: /movie/27205-inception, /show/severance/…, /m/dune_2021.
                val i = path.indexOfFirst { p -> p.lowercase().let { (it in FILMS && (it != "m" || at("rottentomatoes.com"))) || it in SHOWS } }
                val kind = path.getOrNull(i)?.lowercase()
                val after = if (i < 0) emptyList() else path.drop(i + 1).take(2)
                val slug = after.map { it.replace(Regex("\\.(?:html?|php|aspx?)$"), "") }.firstOrNull { !CODE.matches(it) && !UUID_AT_END.matches(it) && '=' !in it }
                    // "1917" is a name where links have no numbers of their own.
                    ?: after.firstOrNull()?.takeIf { it.length == 4 && at("letterboxd.com", "rottentomatoes.com", "metacritic.com", "justwatch.com") }
                val tmdb = at("themoviedb.org")
                val type = if (i < 0 || at("letterboxd.com", "csfd.cz")) null else if (kind in SHOWS) "series" else "movie" // (these list series among films)
                val named = slug?.let { slug(if (tmdb) it.replace(Regex("^\\d+-?"), "") else it) }?.copy(type = type)
                val page = when {
                    at("imdb.com", "trakt.tv", "crunchyroll.com") -> null // these turn apps away
                    tmdb && i >= 0 && after.isNotEmpty() -> "https://www.themoviedb.org/$kind/${after.first()}"
                    at("letterboxd.com") && slug != null -> "https://letterboxd.com/film/$slug/"
                    at("tvmaze.com") && kind == "shows" && after.isNotEmpty() -> "https://api.tvmaze.com/shows/${after.first()}" // (it has the IMDb id)
                    else -> link
                }
                if (at(*TITLE_SITES)) Clue(type = type, named = named, page = page, pageFirst = !at(*NAMES_ONLY))
                // An article: its headline tells better than its address.
                else Clue(guess = path.lastOrNull()?.takeIf { '-' in it || '_' in it }?.let { slug(it.substringBeforeLast('.')) }?.let { n -> reviewed(n.name)?.let { Named(it) } ?: n.takeIf { i >= 0 } }, page = link, pageFirst = true)
            }
        }
    }

    /** What follows "stremio://": a title's page, a search, or a title as Stremio's Share sends it ("s/movie/inception-1375666"). */
    private fun stremio(rest: String): Clue? {
        val p = parts("/$rest")
        val type = p.getOrNull(1)?.takeIf { it == "movie" || it == "series" }
        return when (p.firstOrNull()) {
            "detail" -> p.getOrNull(2)?.takeIf { it.isNotBlank() }?.let { Clue(id = it, type = type, videoId = p.getOrNull(3)?.takeIf { v -> v != it && v.isNotBlank() }) }
            "s" -> Regex("""^(.*?)-?(\d{1,10})$""").find(p.getOrNull(2).orEmpty())?.let { m ->
                Clue(id = "tt" + m.groupValues[2].padStart(7, '0'), type = type, named = slug(m.groupValues[1]))
            }
            "search" -> (param("?" + rest.substringAfter('?', ""), "search") ?: param("?" + rest.substringAfter('?', ""), "query"))?.let { Clue(named = Named(it)) }
            else -> null
        }
    }

    /** "blade_runner_2049" → "blade runner 2049"; "dune-2021" → Dune, from 2021. */
    private fun slug(raw: String): Named? {
        val words = raw.replace(UUID_AT_END, "").replace(Regex("""^\d{6,}[-_]|[-_]\d{6,}$"""), "").replace(Regex("""[-_+\s]+"""), " ").trim()
        if (words.none { it.isLetterOrDigit() }) return null
        val m = Regex("""^(.+) (\d{4})$""").find(words)
        val year = m?.groupValues?.get(2)?.toInt()?.takeIf(::isYear)
        // "wonder woman 1984" came out in 2020: when nothing of that year is found, all of it is the name.
        return if (year == null) Named(words) else Named(m.groupValues[1], year, text = words)
    }

    private fun parts(path: String) = path.takeWhile { it !in "?#" }.split('/').filter { it.isNotEmpty() }.map(::decoded)
    private fun param(link: String, name: String): String? = link.substringAfter('?', "").substringBefore('#').split('&')
        .firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")?.let { decoded(it.replace("+", " ")) }?.takeIf { it.isNotBlank() }
    private fun decoded(s: String): String = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
    private fun encoded(s: String): String = URLEncoder.encode(s, "UTF-8")

    // --- Words ---------------------------------------------------------------------------------

    private const val SERVICE = "(?:Netflix|(?:Amazon )?Prime(?: Video)?|Amazon(?:\\.com)?|Disney(?:\\+| ?Plus)|Hulu|(?:HBO )?Max|HBO|Apple TV(?:\\+| ?Plus|\\.com)?|Paramount(?:\\+| ?Plus)|" +
        "Peacock(?: TV)?|Crunchyroll|HIDIVE|YouTube|IMDb|Letterboxd|TMDB|The Movie Database(?: \\(TMDB\\))?|Trakt(?:\\.tv)?|JustWatch|Rotten Tomatoes|Metacritic|MyAnimeList(?:\\.net)?|" +
        "AniList|AniDB|Kitsu|Wikipedia|TheTVDB(?:\\.com)?|TVmaze|Simkl|Plex|Tubi(?: TV)?|MUBI|Stremio|Kinostash|(?:Jio)?Hotstar|ZEE5|SonyLIV|Showmax|(?:BBC )?iPlayer|Viki|Viaplay|" +
        "SkyShowtime|Starz|Showtime|Fandango|Google Play|Shudder)"

    /** Parts of a page's or video's name that aren't the title: the site, the kind of page, a trailer's labels. */
    private val ASIDE = Regex(
        "$SERVICE(?: Official (?:Web)?site| Originals?(?: Series)?)?|Official (?:Web)?site|Movies?|Films?|(?:TV )?(?:Show|Series|Mini[- ]?Series)|Seasons? \\d+.*|(?:Movie |Film )?Reviews?.*|" +
            "(?:Full )?Cast\\b.*|Watch .*(?:online|episodes).*|Full Movie.*|Where to .*|(?:TV Show )?Streaming.*|(?:(?:The |New |Final |Teaser |First |Official |International |Main )*(?:Trailer|Teaser|Clip|First Look|Sneak Peek)\\b.*)|" +
            "HD|4K|(?:Only )?(?:In|On) (?:Theaters|Theatres|Cinemas|$SERVICE)\\b.*|\\d{4}",
        RegexOption.IGNORE_CASE,
    )
    /** "Film 2010", "Série 2022", as some sites put it. */
    private val KIND_YEAR = Regex("""^(film|movie|pel[ií]cula|(?:tv[- ])?(?:s[ée]ries?|show))\s*,?\s*((?:18|19|20)\d\d)$""", RegexOption.IGNORE_CASE)
    /** A name, then its year or kind in brackets: "Dune (2021 film)", "Severance (TV Series 2022– )", "Heat (film)". */
    private val DATED = Regex("""^(.{1,100}?)\s*[(\[]([^()\[\]]*?((?:18|19|20)\d\d)[^()\[\]]*)[)\]]""")
    private val KIND = Regex("""^(.{1,100}?)\s*\(([^()]*(?:film|movie|series|miniseries|TV show|anime)[^()]*)\)""", RegexOption.IGNORE_CASE)
    /** IMDb's pages for one episode: "Breaking Bad" Pilot (TV Episode 2008). The series is what's looked for. */
    private val EPISODE = Regex("""^["“](.{1,100}?)["”]\s+.*\((?:TV )?(?:Mini[- ]?Series )?Episode\b""", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("""["“”„«「『](.{1,90}?)["“”»」』](?:\s*\([^()]*?((?:18|19|20)\d\d)[^()]*\))?""")
    /** 'Severance' Season 2 Review: …; ‘Dune: Part Two’ is even bigger. (An apostrophe inside a word closes nothing.) */
    private val IN_QUOTES = Regex("""(?<![\p{L}\p{N}])(?:["“„«]([^"“”„«»]{2,80})["”“»]|['‘]((?:[^'‘’]|(?<=\p{L})['’](?=\p{L})){2,80}?)['’])(?![\p{L}\p{N}])""")
    private fun quoted(s: String): String? = IN_QUOTES.find(s)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.trim().trimEnd(',', '.').takeIf { q -> q.any { it.isLetterOrDigit() } } }
    /** "Barbie review – a riotous, candy-coloured fable", "Dune: Part Two Movie Review: …". */
    private val REVIEW = Regex("""^(?:(?:movie|film|tv|series)\s+review:?\s+)?(.{2,80}?)\s+(?:(?:movie|film|tv|series|season \d+|spoiler[- ]free)\s+)*review\b.*$""", RegexOption.IGNORE_CASE)
    private fun reviewed(s: String): String? = REVIEW.find(s)?.groupValues?.get(1)?.trim { it in " -–—:,|" }?.takeIf { it.isNotEmpty() && !ABOUT_NOTHING.matches(it) }
    private val ABOUT_NOTHING = Regex("(?:the |our |a |my |full |new )*(?:movies?|films?|tv|series|show|season(?: \\d+)?|video|official|book|game|album)?", RegexOption.IGNORE_CASE)
    private val ON_YOUTUBE = Regex("""^Watch ["“](.+)["”] on YouTube$""", RegexOption.IGNORE_CASE)
    private val STRONG = Regex("""\s*\|\s*|\s+[•·—]\s+""")
    private val WEAK = Regex("""\s+[-–]\s+""")
    /** Names of pages that aren't about anything. */
    private val NOTHING = Regex(
        "$SERVICE|Home|Error(?: \\d+.*)?|Loading|Untitled|Redirecting|Bad Request|Forbidden|Making sure you.*|(?:Just a moment|Attention Required|Access Denied|Are you a robot|(?:Page )?Not Found|40[34]|Sign in|Log ?in|Google(?: Search)?|Before you continue)(?:\\W.*)?",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILER = Regex("""[\s:,(]*\b(?:(?:the |new |final |teaser |first |official |international )+(?:trailer|teaser|clip)|trailer(?: ?#?\d+)?(?: hd| 4k)?$|teaser$)\b.*$""", RegexOption.IGNORE_CASE)
    private val EPISODES = Regex("""[\s,:–-]+(?:\(?(?:season|series|staffel|saison|temporada|stagione)\s+\d+.*|S\d{1,2}\s?[:.,]?\s?E\d{1,3}.*)$""", RegexOption.IGNORE_CASE)
    private val STREAMING = Regex("""\s+(?:streaming(?::|\s+[-–]|\s+online|$).*|(?:movie |film )?reviews?|-?\s*watch online.*)$""", RegexOption.IGNORE_CASE)

    private val LEAD = Regex("""^(?:(?:hey|hi)[,!]?\s+)?(?:(?:i['’]?m|i am|we['’]?re)\s+(?:now\s+)?watching|check(?:\s+it)?\s+out|have you (?:seen|watched)|just (?:watched|finished)|now (?:watching|streaming):?|let['’]?s watch)\s+""", RegexOption.IGNORE_CASE)
    private val WEAK_LEAD = Regex("""^(?:watch|stream|seen|rent|buy)\s+""", RegexOption.IGNORE_CASE)
    private val TAIL = Regex("\\s+(?:is\\s+)?(?:now\\s+)?(?:streaming\\s+)?(?:on|at|from|via)\\s+(?:$SERVICE|(?:www\\.)?\\w+\\.(?:com|tv|net|org))(?:\\s+(?:yet|now|today))?\\s*[.!?…:]*$", RegexOption.IGNORE_CASE)
    /** Where a sentence ends, but not after "Mr." and the like. */
    private val SENTENCE = Regex("""(?<=[\p{L}\p{N})])(?<!\b(?:Mr|Ms|Dr|St|vs|Jr|No|Vol|Mrs))[.!?]\s+(?=\p{Lu})""")

    /** Invisible marks and emoji. */
    private val UNSEEN = Regex("""[\p{Cf}\p{So}\uFE0F]""")
    private val BLANKS = Regex("""[ \t\r\u00A0\u2000-\u200A\u202F\u3000]+""")
    private fun tidy(s: String) = s.replace(UNSEEN, "").replace(BLANKS, " ").trim()
    private fun isYear(y: Int) = y in 1880..java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 6
    private fun year(s: String?) = s?.toIntOrNull()?.takeIf(::isYear)

    private fun kind(s: String): String? = when {
        Regex("""\b(?:series|miniseries|show|season|anime)\b""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "series"
        Regex("""\b(?:film|movie|special|pel[ií]cula)\b""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "movie"
        else -> null
    }

    /** The name itself: no "Watch …", "… Season 2" or "… Official Trailer" around it. [listed]: it was among a site's other words. */
    private fun bare(raw: String, listed: Boolean, dated: Boolean = false): String? {
        fun String.less(r: Regex) = replace(r, "").trim().ifEmpty { this }
        var s = raw.trim().replace(Regex("^$SERVICE\\s*:\\s+", RegexOption.IGNORE_CASE), "").less(LEAD)
        if (TAIL.containsMatchIn(s)) s = s.less(TAIL).less(WEAK_LEAD) else if (listed) s = s.less(WEAK_LEAD)
        s = s.less(TRAILER)
        if (!dated) s = s.less(EPISODES)
        if (listed) s = s.less(STREAMING)
        return s.trim { it in " \t-–—|:;,•·\"“”„«»*_" }.takeIf { n -> n.length <= 100 && n.any { it.isLetterOrDigit() } }
    }

    private fun dated(s: String): Named? {
        DATED.find(s)?.let { m ->
            val name = bare(m.groupValues[1], listed = Regex("\\b$SERVICE", RegexOption.IGNORE_CASE).containsMatchIn(s.drop(m.value.length)), dated = true)
            if (name != null) return Named(name, year(m.groupValues[3]), kind(m.groupValues[2]))
        }
        return KIND.find(s)?.let { m -> bare(m.groupValues[1], listed = false)?.let { Named(it, null, kind(m.groupValues[2])) } }
    }

    /**
     * The title in the name of a web page or a video: "Inception (2010) - IMDb", "Watch Wednesday |
     * Netflix Official Site", "The Odyssey | Official Trailer". The second is true when something
     * about it shows that it is a title's page. [site]: what the page's site calls itself.
     */
    fun pageTitle(raw: String, site: String? = null): Pair<Named, Boolean>? {
        var s = tidy(raw.take(LONGEST_NAME).replace('\n', ' '))
        ON_YOUTUBE.find(s)?.let { s = it.groupValues[1] }
        if (s.isEmpty() || NOTHING.matches(s)) return null
        EPISODE.find(s)?.let { return Named(it.groupValues[1].trim(), type = "series") to true }
        dated(s)?.let { return it to true }
        (quoted(s) ?: reviewed(s))?.let { return Named(it) to true }
        var released: MatchResult? = null
        fun aside(part: String): Boolean {
            val p = part.trim()
            KIND_YEAR.find(p)?.let { released = it; return true }
            return ASIDE.matches(p) || (site != null && SearchTop.sameName(p, site))
        }
        val parts = s.split(STRONG).filter { it.isNotBlank() }
        val kept = parts.filterNot(::aside)
        // (Some titles are called like a site: "Max | Netflix".)
        var name = (kept.firstOrNull() ?: parts.takeIf { it.size > 1 }?.first() ?: return null).split(WEAK)
        var listed = kept.size < parts.size
        // " - " may be part of the name: only what surely isn't goes.
        while (name.size > 1 && aside(name.last())) { name = name.dropLast(1); listed = true }
        while (name.size > 1 && aside(name.first())) { name = name.drop(1); listed = true }
        val whole = name.joinToString(" - ")
        return bare(whole, listed)?.let { Named(it, year(released?.groupValues?.get(2)), released?.let { r -> kind(r.groupValues[1]) ?: "series" }) to (listed || it.length < whole.trim().length) }
    }

    /** The title a message is about, its links taken out: in quotes, with its year, or in a phrase apps use. The second is false for a guess. */
    private fun message(raw: String): Pair<Named, Boolean>? {
        val lines = tidy(raw).split('\n').map { it.trim() }.filter { l -> l.any { it.isLetterOrDigit() } }
        for (l in lines) {
            EPISODE.find(l)?.let { return Named(it.groupValues[1].trim(), type = "series") to true }
            val quote = QUOTED.find(l)?.takeIf { m -> m.groupValues[1].any { it.isLetterOrDigit() } }
            // "Dune (2021) is “amazing”": a name with its year is the title, unless something was quoted before it.
            dated(if (quote == null) l else l.substring(0, quote.range.first))?.let { return it to true }
            quote?.let { m -> return Named(m.groupValues[1].trim(), year(m.groupValues[2])) to true }
            quoted(l)?.let { return Named(it) to true }
        }
        for (l in lines) {
            val first = l.split(SENTENCE, 2).first()
            if (LEAD.containsMatchIn(first) || TAIL.containsMatchIn(first)) bare(first, listed = false)?.let { return Named(it.trimEnd('.', '!', '?')) to true }
        }
        // A few words by themselves are the name; a long text isn't.
        return lines.firstOrNull()?.takeIf { it.length <= 80 }?.let { pageTitle(it) }?.let { it.first to (it.second && lines.size == 1) }
    }
}

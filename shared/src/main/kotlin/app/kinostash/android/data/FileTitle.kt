package app.kinostash.android.data

/**
 * What the name of a video file, or of a torrent, says it is: "Dune.Part.Two.2024.2160p.WEB-DL.x265.mkv"
 * is Dune Part Two, from 2024; "[SubsPlease] Sousou no Frieren - 05 (1080p).mkv" is episode 5.
 */
object FileTitle {
    /**
     * [year]: the title's, when the name has it. [episode] without a [season]: counted from the first one,
     * as anime does. [also]: other names it goes by ("Дюна / Dune (2021)", "The Office US").
     */
    data class Read(
        val name: String, val year: Int? = null, val season: Int? = null, val episode: Int? = null, val lastEpisode: Int? = episode,
        val also: List<String> = emptyList(),
        /** Several films or episodes: a season, a trilogy. */
        val pack: Boolean = season != null && episode == null,
        /** It's surely a release of something, going by all else it says ("1080p", "x265"). */
        val release: Boolean = false,
        val isSeries: Boolean = season != null || episode != null,
    ) {
        /** All of it, for a search when the year turns out to be part of the name ("Wonder Woman 1984"). */
        val words get() = listOfNotNull(name, year).joinToString(" ")
    }

    private val VIDEO = Regex("""\.(?:mkv|mp4|m4v|avi|webm|mov|ts|m2ts|mts|wmv|flv|mpe?g|vob|ogm|divx|3gp)$""", RegexOption.IGNORE_CASE)
    fun isVideo(name: String) = VIDEO.containsMatchIn(name.trim())

    private val I = RegexOption.IGNORE_CASE
    /** The site or group that stands in front: "[SubsPlease] ", "www.site.com - ". */
    private val FRONT = Regex("""^\s*(?:\[[^\]]{1,40}\]|【[^】]{1,40}】|\(?(?:www\.)[^\s\])]{3,40}[\])]?|[\w-]{3,30}\.(?:com|org|net|to|cc|ws|mx|lt)\s+-)[\s_.-]*""", I)

    private val S_E = Regex("""(?<![\p{L}\p{N}])[ST](\d{1,2})[\s-]*[EX](\d{1,3})(?:\s*(?:-\s*E?|E|~\s*)(\d{1,3}))?(?![\p{L}\p{N}])""", I)
    private val X_E = Regex("""(?<![\p{L}\p{N}])(\d{1,2})x(\d{2,3})(?:\s*-\s*(?:\d{1,2}x)?(\d{2,3}))?(?![\p{L}\p{N}])""", I)
    private val SEASON_EPISODE = Regex("""(?<![\p{L}\p{N}])Season\s?(\d{1,2})[\s,-]*(?:Episode|Ep)\s?(\d{1,3})(?!\d)""", I)
    /** Spanish sites: "Temporada 2 [Cap.203]". */
    private val CAP = Regex("""(?<![\p{L}\p{N}])Cap[.\s]{0,2}(\d{1,2})(\d{2})(?!\d)""", I)
    private val SEASON = Regex("""(?<![\p{L}\p{N}'’])(?:(?:S|Seasons?|Series|Staffel|Saison|Stagione|Temporada|Сезон:?)\s?(\d{1,2})(?:\s?(?:-|to|&)\s?S?\d{1,2})?|(\d{1,2})(?:st|nd|rd|th)\sSeason)(?![\p{L}\p{N}])""", I)
    /** Every way to say it that a release has: "S01-S04", "S01-S05E21", "Season 1 2 3", "7th Season", "第7季". */
    private val SEASONS = Regex("""(?<![\p{L}\p{N}'’])(?:S|Seasons?|Staffel|Saison|Stagione|Temporada|Сезон:?)\s?(\d{1,2})((?:[\s,&+]+\d{1,2}(?![\p{L}\p{N}]))*)(?:\s?(?:-|~|to)\s?(?:S|Season\s)?(\d{1,2})(?:\s?E\d{1,3})?)?(?![\p{L}\p{N}])|(?<!\d)(\d{1,2})(?:st|nd|rd|th)\sSeason|第\s?(\d{1,2})\s?季""", I)
    private val NUMBERS = Regex("""\d+""")

    /** The seasons a release says it's of. (Of a "Complete Series" the ones that are named aren't all.) */
    fun seasons(raw: String): Set<Int> = if (COMPLETE.containsMatchIn(spaced(raw))) emptySet() else SEASONS.findAll(spaced(raw)).flatMap { m ->
        val (from, more, to, nth, han) = m.destructured
        val first = (from + nth + han).toInt()
        (first..(to.toIntOrNull()?.takeIf { it > first } ?: first)) + NUMBERS.findAll(more).map { it.value.toInt() }
    }.toSet()

    private val COMPLETE = Regex(
        """(?<![\p{L}\p{N}])(?:(?:The\s)?Complete\s(?:TV\s)?(?:Series|Collection|Seasons?|Saga)|(?:Complete\s)?(?:Duology|Trilogy|Quadrilogy|Tetralogy|Pentalogy|Hexalogy|Anthology|Filmography)|""" +
            """(?:Movie|Film|Ultimate|\d+[\s-](?:Movie|Film))\s(?:Collection|Pack))(?![\p{L}\p{N}])""",
        I,
    )
    private val EXTRA = Regex(
        """(?<![\p{L}\p{N}])(?:sample|featurettes?|extras?|bonus|trailers?|interviews?|(?:deleted|alternate)\sscenes?|behind\sthe\sscenes|making\sof|special\sfeatures|menus?|PV\s?\d*)(?![\p{L}\p{N}])""",
        I,
    )
    /** An opening or ending of an anime without its credits. */
    private val CREDITLESS = Regex("""(?<![\p{L}\p{N}])(?:creditless|(?:NC|clean\s)(?:OP|ED)\s?\d*[a-z]?)(?![\p{L}\p{N}])""", I)

    /** A sample, a trailer, a "making of": not the film or episode itself. */
    fun isExtra(path: String): Boolean {
        val p = path.replace('\\', '/').split('/')
        if (p.dropLast(1).drop(1).any { EXTRA.matches(spaced(it)) }) return true
        val s = spaced(VIDEO.replace(p.last(), ""))
        if (CREDITLESS.containsMatchIn(s)) return true
        val m = EXTRA.findAll(s).lastOrNull() ?: return false
        // Said after the title, or all there is: a film can be called "The Interview", an episode too.
        val title = YEAR.find(s)?.range?.last ?: S_E.find(s)?.range?.last ?: RELEASE.find(s)?.range?.first ?: 0
        return if (m.range.first == 0) m.range.last == s.length - 1 else title < m.range.first && S_E.find(s) == null
    }
    /** " - 05", " - 1071v2", "E05", "Episode 5": anime and the like, without a season. */
    private val ALONE = Regex("""(?:\s-\s(\d{2,4})(?:v\d)?(?=\s|$|\[|\()|(?<![\p{L}\p{N}])(?:E|(?:Ep|Episode)\s?)(\d{1,4})(?:v\d)?(?![\p{L}\p{N}])|\s(0\d)(?=\s?(?:$|\[|\()))""", I)
    /** The number in the match, whichever way it was written. */
    private val MatchResult.number get() = groupValues.drop(1).first { it.isNotEmpty() }.toInt()

    /** What only a release says of itself: where it starts, the name is over. */
    private val RELEASE = Regex(
        """(?<![\p{L}\p{N}])(?:\d{3,4}[pi]|[48]k|uhd|blu-?ray|bd-?rip|br-?rip|bd-?remux|remux|web-?dl|web-?rip|web(?=\s(?:x26|h\s?26|1080|720|2160))|hdtv|pdtv|dsr|dvd-?rip|dvd-?scr|dvd[59r]?(?=\s|$)|hd-?rip|hd-?cam|cam-?rip|telesync|hdts|""" +
            """[xh]\s?26[45]|hevc|avc|av1|xvid|divx|10\s?-?bits?|hdr(?:10)?\+?|dolby\s?vision|dovi|ddp?\s?[257]\s?[01]|dts(?:-hd)?|aac(?:2\s0)?|ac3|atmos|truehd|flac|multi-?subs?|dual[\s-]audio|\d{3,5}\s?mb|\d{1,2}(?:\s\d)?\s?gb)(?![\p{L}\p{N}])""",
        I,
    )
    /** These can be part of a name too: they only go from its end, when the release's own words follow. */
    private val LOOSE = Regex(
        """[\s(\[-]+(?:extended|unrated|uncut|remastered|restored|theatrical|imax|directors?(?:'s)?\scut|final\scut|(?:the\s)?criterion(?:\scollection)?|special\sedition|\d{2}th\sanniversary(?:\sedition)?|""" +
            """proper|repack|rerip|internal|limited|multi|dubbed|subbed|dual|open\smatte|hybrid|ita(?:lian)?(?:\seng(?:lish)?)?|eng(?:lish)?|french|truefrench|vostfr|vff|german|spanish|latino|castellano|hindi|tamil|telugu|korean|japanese|chinese|russian|rus|ukr|nordic|amzn|nf|dsnp|hmax|hulu|atvp|pcok|max|ma|web|cam|ts)[)\]]?$""",
        I,
    )
    private val YEAR = Regex("""(?<![\p{L}\p{N}])[(\[]?((?:19|20)\d\d)[)\]]?(?![\p{L}\p{N}])""")
    /** "(2001-2003)": films of several years. (A series may have it too; what's in it tells.) */
    private val YEARS = Regex("""(?<!\d)(?:19|20)\d\d\s?[-–]\s?(?:19|20)\d\d(?!\d)""")
    private val AKA = Regex("""\s(?:aka|a\sk\sa)\s""", I)
    private val COUNTRY = Regex("""^(.{2,}?)\s\(?(?:US|USA|UK|AU|NZ|CA)\)?$""")
    private val TWO_NAMES = Regex("""^(.{2,}?)\s?\(([^()]{2,})\)$""")
    /** Between the names of a torrent from a Russian site: "Дом дракона / House of the Dragon / Сезон: 1 / Серии: 1-10 из 10 [2022 …]". */
    private val FOLDER = Regex("/")
    private val SLASH = Regex("""\s/\s?|\s?/\s""")
    private val COUNTED = Regex("""^(?:Серии|Серия|Эпизод|Выпуск|Episodes?)(?![\p{L}\p{N}]).*""", I)

    // --- "[GM-Team][国漫][神印王座][Throne of Seal][2022][105][AVC][GB][1080P]": all of it in brackets, as Chinese groups do it ---

    private val BOXES = Regex("""\[([^\[\]]*)]|【([^【】]*)】""")
    /** What kind of thing it is, or in which season it came out, between the group and the name. */
    private val KIND = Regex("""(?:国漫|國漫|动漫|動漫|动画|動畫|日漫|番剧|番劇|剧集|完结|完結|连载|連載|TV|WEB|OVA|Donghua|Movie|剧场版|劇場版|[\d年月]*新番)""", I)
    private val BOX_EPISODE = Regex("""(?:EP?|第)?\s?(\d{1,4})(?:v\d)?\s?(?:话|話|集)?\s?(?:END|Fin|完)?""", I)
    private val BOX_EPISODES = Regex("""(?:EP?|第)?\s?(\d{1,4})\s?[-~]\s?(\d{1,4})\s?(?:话|話|集)?\s?(?:v\d|END|Fin|完|合集|全集)*""", I)
    private val BOX_YEAR = Regex("""(?:19|20)\d\d""")
    /** Which subtitles are in it, or how often it was made anew. */
    private val BOX_WORDS = Regex("""(?:GB|BIG5|CH[ST]|JP|JPN|ENG?|SC|TC|JP(?:SC|TC)|MP4|MKV|V\d|简|繁|简体|繁体|繁體|内嵌|內嵌|[简繁中日英]{1,3}(?:双语|雙語|字幕|内嵌|內嵌)?)(?:[ _&+].*)?""", I)

    private fun boxed(raw: String): Read? {
        val s = VIDEO.replace(raw.trim(), "")
        if (!s.startsWith('[') && !s.startsWith('【')) return null
        // (Something like "★07月新番★" may stand between them, but no words.)
        if (BOXES.replace(s, " ").replace(Regex("""★[^★]*★"""), " ").any { it.isLetterOrDigit() }) return null
        val boxes = BOXES.findAll(s).map { m -> java.text.Normalizer.normalize(m.groupValues[1] + m.groupValues[2], java.text.Normalizer.Form.NFKC).replace('_', ' ').trim() }.filter { it.isNotEmpty() }.toList()
        fun isYear(b: String) = BOX_YEAR.matches(b) && b.toInt() <= THIS_YEAR + 1
        fun isNumber(b: String) = isYear(b) || BOX_EPISODE.matches(b) || BOX_EPISODES.matches(b)
        val end = boxes.indexOfFirst { isNumber(it) || RELEASE.find(it)?.range?.first == 0 || BOX_WORDS.matches(it) }
        if (boxes.size < 3 || end < 1) return null
        // The first is who made it, unless there's nothing else.
        val named = boxes.subList(if (end > 1) 1 else 0, end).filterNot { KIND.matches(it) }.flatMap { it.split('/') }.mapNotNull { one(it.replace(Regex(""":(?=\S)"""), ": ")).takeIf { p -> p.name != null } }
            .sortedBy { p -> p.name!!.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } }
        val rest = boxes.drop(end)
        val year = rest.firstOrNull(::isYear)?.toInt()
        val numbers = rest.filterNot(::isYear)
        val several = numbers.firstNotNullOfOrNull(BOX_EPISODES::matchEntire)
        val episode = if (several != null) null else numbers.firstNotNullOfOrNull(BOX_EPISODE::matchEntire)?.groupValues?.get(1)?.toInt()
        val season = named.firstNotNullOfOrNull { it.season }
        val names = named.map { it.name!! }.distinct()
        return Read(names.firstOrNull() ?: return null, year, season, episode, episode, names.drop(1), pack = several != null || season != null && episode == null, release = true, isSeries = several != null || season != null || episode != null)
    }

    /** Null when there's no name in it. */
    fun read(raw: String): Read? {
        val text = raw.trim().replace('\\', '/')
        (boxed(text) ?: boxed(text.substringAfterLast('/')))?.let { return it }
        val slashed = SLASH.containsMatchIn(text)
        val parts = text.split(if (slashed) SLASH else FOLDER).filter { it.isNotBlank() }
        // A file called just "S02E03.mkv": its folders know the rest ("Severance/Season 2/S02E03.mkv").
        val reads = if (slashed) parts.map { one(it) } else ArrayList<Part>().apply { for (p in parts.asReversed().take(3)) { add(one(p)); if (last().name != null) break } }
        // Most of what's searched knows titles by their English or original names.
        val names = reads.mapNotNull { it.name }.filterNot { COUNTED.matches(it) }.sortedBy { n -> n.none { it in 'a'..'z' || it in 'A'..'Z' } }
            .flatMap { n -> n.split(AKA).map(::tidy).filter { it.isNotEmpty() } }
            .flatMap { n -> listOf(n) + listOfNotNull(COUNTRY.find(n)?.groupValues?.get(1)?.let(::tidy)).ifEmpty { TWO_NAMES.find(n)?.groupValues?.drop(1)?.map(::tidy).orEmpty() } }.distinct()
        val e = reads.firstOrNull { it.episode != null }
        return Read(
            names.firstOrNull() ?: return null, reads.firstNotNullOfOrNull { it.year }, e?.season ?: reads.firstNotNullOfOrNull { it.season },
            e?.episode, e?.last, names.drop(1),
            pack = e == null && reads.any { it.season != null || it.pack }, release = parts.any { RELEASE.containsMatchIn(spaced(it)) },
        )
    }

    private class Part(val name: String?, val year: Int?, val season: Int?, val episode: Int?, val last: Int?, val pack: Boolean)

    private fun one(file: String): Part {
        var s = without(FRONT, spaced(without(FRONT, VIDEO.replace(file.take(400), ""))))
        while (true) s = s.substring((RELEASE.find(s) ?: break).takeIf { m -> m.range.first == 0 && s.substring(m.range.last + 1).any { it.isLetterOrDigit() } }?.range?.last?.plus(1) ?: break).trim() // "1080p.Star.Wars…"
        val release = RELEASE.find(s)?.range?.first ?: s.length
        // An episode's number, before what the release says of itself ("DS4K 1080p S01"?: anywhere, for the surest kind).
        var season: Int? = null; var episode: Int? = null; var last: Int? = null
        var end = release
        val sure = listOfNotNull(S_E.find(s), SEASON_EPISODE.find(s), X_E.find(s)?.takeIf { it.range.first < release }).minByOrNull { it.range.first } ?: CAP.find(s)
        val whole = SEASON.find(s)?.takeIf { it.range.first < release || it.value.startsWith("Season", true) }
        // ("Star Wars Episode 4 - A New Hope 1977": with a year after it, that's its name. A show's year comes before the episode's number.)
        fun named(m: MatchResult) = m.groupValues[2].isNotEmpty() && YEAR.find(s, m.range.last)?.let { it.range.first < release && (it.value.length > 4 || m.value.startsWith("Episode", true)) } == true
        val alone = ALONE.find(s)?.takeIf { m -> m.range.first in 1 until release && !named(m) }
        when {
            sure != null -> {
                season = sure.groupValues[1].toInt(); episode = sure.groupValues[2].toInt()
                last = sure.groupValues.getOrNull(3)?.toIntOrNull()?.takeIf { it > episode } ?: episode
                end = minOf(end, sure.range.first, whole?.range?.first ?: end)
            }
            // "Attack on Titan S4 - 05", "Frieren Season 2 - 03"
            whole != null -> {
                season = whole.number
                alone?.takeIf { it.range.first > whole.range.first }?.let { a -> episode = a.number; last = episode }
                end = minOf(end, whole.range.first)
            }
            alone != null -> { episode = alone.number; last = episode; end = minOf(end, alone.range.first) }
        }
        val several = COMPLETE.find(s)?.takeIf { it.range.first in 1 until s.length }?.also { end = minOf(end, it.range.first) } != null
        var name = s.substring(0, end)
        // The last year in it, if there's a name before that: "Blade Runner 2049 2017", "2012 2009", "1917 2019".
        val years = YEAR.findAll(name).filter { m -> m.groupValues[1].toInt() <= THIS_YEAR + 1 && name.substring(0, m.range.first).any { it.isLetterOrDigit() } }.toList()
        val year = years.lastOrNull { it.value.length > 4 } ?: years.lastOrNull()
        val span = YEARS.find(s)
        if (span != null && span.range.first in 1 until end) name = s.substring(0, span.range.first).let { tidy(it).removeSuffix(" Collection") }
        else if (year != null) name = name.substring(0, year.range.first)
        else if (end < s.length) name = without(LOOSE, name)
        name = tidy(name)
        return Part(name.takeIf { n -> n.any { it.isLetterOrDigit() } }, year?.groupValues?.get(1)?.toInt()?.takeIf { span == null }, season, episode, last, several || span != null)
    }

    /** What to call one file among others: an episode's own name if it has one ("Who Is Alive"), else all of the file's, without what a release says of itself. */
    fun label(raw: String): String {
        val file = raw.replace('\\', '/').substringAfterLast('/')
        boxed(file)?.let { r -> return r.episode?.let { "Episode $it" } ?: r.name }
        val s = without(FRONT, spaced(without(FRONT, VIDEO.replace(file, ""))))
        val end = RELEASE.find(s)?.range?.first?.takeIf { it > 0 } ?: s.length
        val number = listOfNotNull(S_E.find(s), SEASON_EPISODE.find(s), X_E.find(s), ALONE.find(s)).minByOrNull { it.range.first }?.range?.last?.plus(1)
        val own = number?.takeIf { it < end }?.let { tidy(s.substring(it, end)) }?.takeIf { n -> n.count { it.isLetter() } > 1 }
        return own ?: tidy(COUNT.replace(s.substring(0, end), "")).ifEmpty { file }
    }

    /** "04 - Woe's Hollow", "3. Limits". */
    private val COUNT = Regex("""^\d{1,3}\s?[-.)]\s+(?=\S)""")

    private val FIRST_NUMBER = Regex("""^(\d{1,3})(?=\s|$|\s?-)""")

    /** The season and episode a file in a pack is: "Show.S02E03.mkv", "03 - Name.mkv". [season]: the pack's own, or its folder's. */
    fun episode(raw: String, season: Int? = null): Pair<Int?, Int>? {
        val path = raw.replace('\\', '/').split('/').filter { it.isNotBlank() }
        path.lastOrNull()?.let(::boxed)?.let { r -> r.episode?.let { return (r.season ?: season) to it } }
        val s = spaced(VIDEO.replace(path.lastOrNull() ?: return null, ""))
        listOfNotNull(S_E.find(s), SEASON_EPISODE.find(s), X_E.find(s)).minByOrNull { it.range.first }?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        CAP.find(s)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        val said = SEASON.find(s)?.number ?: path.dropLast(1).lastOrNull()?.let { f -> SEASON.find(spaced(f))?.number } ?: season
        val n = (ALONE.find(s) ?: FIRST_NUMBER.find(s))?.number ?: return null
        return said to if (said != null && n > 100 && n / 100 == said) n % 100 else n // "305" in the third season's
    }

    /** [s] less what [what] matches, over and over, as long as a name is left. */
    private fun without(what: Regex, s: String): String {
        var left = s.trim()
        while (true) { val less = what.replaceFirst(left, "").trim(); if (less == left || less.none { it.isLetterOrDigit() }) return left; left = less }
    }

    /** Dots and underscores that stand for spaces. */
    private fun spaced(s: String): String {
        val t = s.replace('_', ' ').replace('\u00A0', ' ').replace(Regex("%20"), " ")
        return (if (t.count { it == '.' } > t.count { it == ' ' }) t.replace('.', ' ') else t).replace(Regex("""\s{2,}"""), " ").trim()
    }

    /** Without what's left over at the ends of a name, brackets that lost their other half included. */
    private fun tidy(s: String): String {
        var t = s.trim { it.isWhitespace() || it in "-–—:,.|+" }
        for ((open, close) in listOf('(' to ')', '[' to ']', '{' to '}')) {
            val opened = t.count { it == open }; val closed = t.count { it == close }
            if (opened > closed) t = t.substringBeforeLast(open) else if (closed > opened) t = t.trimStart(close).trimEnd(close)
            if (opened == 1 && t.startsWith(open) && t.endsWith(close)) t = t.drop(1).dropLast(1)
        }
        return t.trim { it.isWhitespace() || it in "-–—:,.|+" }
    }

    private val THIS_YEAR get() = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
}

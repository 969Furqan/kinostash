package app.kinostash.android.player

import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Which subtitles are timed for the copy that's on. A film from a disc, from a streaming service or
 * recorded from TV starts at another moment, has other cuts, sometimes even runs at another speed; a
 * subtitle made for one of them is early or late on the others. Subtitle addons list them all, and most say
 * what each was made for, so the ones that fit this copy best go first.
 */
object SubtitleFit {
    /** Where a copy was taken from. Copies from the same place are nearly always timed the same. */
    enum class Source(val label: String) { DISC("BluRay"), HD_DVD("HD DVD"), WEB("WEB"), TV("TV"), DVD("DVD"), CINEMA("Cinema") }

    /**
     * What a release's name says about its timing. [part]: it's only one part of the film ("CD1"). [hearing]: with
     * the sounds, too, for the hard of hearing. [exact]: the addresses of subtitles that are known to be made for this file.
     */
    data class Facts(
        val source: Source? = null, val service: String? = null, val groups: Set<String> = emptySet(), val cuts: Set<String> = emptySet(),
        val part: String? = null, val hearing: Boolean = false, val exact: Set<String> = emptySet(),
    )

    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val START = Regex("(?i)\\b(19|20)\\d\\d\\b|\\bs\\d{1,3}(e\\d{1,4})?\\b|\\b\\d{1,2}x\\d{1,3}\\b")
    private val EXTENSION = Regex("(?i)\\.(mkv|mp4|avi|m4v|webm|ts|mov|wmv|srt|ass|ssa|sub|vtt)$")
    private val PART = Regex("(?i)(?<![\\p{L}\\p{N}])cd[ ._-]?([1-4])(?![\\p{L}\\p{N}])")
    /** "-GROUP" at the end, before anything in brackets, and what a subtitle's name can have after it. (" - " is before an episode's title.) */
    private val GROUP = Regex("(?i)(?<=\\S)-([\\p{L}\\p{N}_]{2,20})([. ](en|eng|english|hi|sdh|cc|\\d{1,2}))*(\\[[^\\[\\]]*\\]|\\([^()]*\\)|\\s)*$")
    private val BRACKETS = Regex("\\[([^\\[\\]]{2,30})\\]")

    private val SOURCES: List<Pair<Source, Set<String>>> = listOf(
        Source.CINEMA to setOf("cam", "camrip", "hdcam", "ts", "hdts", "telesync", "tc", "hdtc", "telecine", "screener", "scr", "dvdscr", "bdscr"),
        Source.HD_DVD to setOf("hddvd", "hddvdrip"),
        Source.WEB to setOf("web", "webdl", "webrip", "webhd", "webcap", "webdlrip"),
        Source.TV to setOf("hdtv", "pdtv", "dsr", "tvrip", "hdtvrip", "dtv", "satrip"),
        Source.DVD to setOf("dvd", "dvdrip", "dvd5", "dvd9", "dvdr", "r5"),
        Source.DISC to setOf("bluray", "bdrip", "brrip", "bdremux", "bdmv", "bd", "bd25", "bd50", "blurayrip", "remux", "uhd", "bdr"),
    )
    /** Written as one of these words in two, too. */
    private val PAIRS = setOf("bluray", "webdl", "webrip", "hddvd", "dvdrip", "bdrip", "brrip", "hdtv")
    /** Streaming services by their codes, and by names that are also ordinary words: those only count right before "WEB". */
    private val SERVICES = setOf("amzn", "nf", "dsnp", "hmax", "atvp", "pcok", "pmtp")
    private val SERVICE_NAMES = mapOf("amazon" to "amzn", "netflix" to "nf", "disney" to "dsnp", "max" to "hmax", "hulu" to "hulu", "itunes" to "it", "it" to "it", "stan" to "stan", "bilibili" to "bili", "crunchyroll" to "cr", "cr" to "cr")
    /** Words that say the film is longer, shorter or cut differently. */
    private val CUTS = mapOf("extended" to "extended", "unrated" to "unrated", "uncut" to "unrated", "directors" to "director", "director" to "director",
        "workprint" to "workprint")
    private val NO_GROUP = setOf("dl", "rip", "hd", "ray", "ma", "x264", "x265", "264", "265", "eng", "english", "1080p", "720p", "2160p", "480p", "dvd", "web", "remux", "bit", "sub", "subs", "srt", "4k", "8k", "bluray", "hybrid", "imax",
        "extended", "mp4", "mkv", "hdr", "dual", "multi", "hevc", "uhd", "remastered", "proper", "repack", "org", "com", "net", "www", "tgx", "eztv", "ettv", "rartv", "eztvx")

    /** [name]: a release's or file's name, or both (what one leaves out the other may say). */
    fun read(vararg name: String?): Facts {
        var source: Source? = null; var service: String? = null; var part: String? = null; var hearing = false
        val groups = LinkedHashSet<String>(); val cuts = LinkedHashSet<String>()
        for (n in name) {
            val whole = EXTENSION.replace(n?.trim().orEmpty(), "").ifEmpty { null } ?: continue
            // The title itself can have such words in it ("Cam", "The International"): what counts comes after the year or the episode.
            val rest = START.find(whole)?.let { whole.substring(it.range.last + 1) } ?: whole
            val words = WORD.findAll(rest.lowercase()).map { it.value }.toList()
            val pairs = words.zipWithNext { a, b -> a + b }
            val all = words.toSet() + pairs.filter { it in PAIRS }
            // ("HD DVD" isn't a DVD, and a disc's or a stream's remux says so itself.)
            if (source == null) source = SOURCES.firstOrNull { (_, w) -> all.any { it in w } }?.first
            if (service == null) service = words.firstOrNull { it in SERVICES } ?: words.zipWithNext().firstNotNullOfOrNull { (a, b) -> if (b.startsWith("web")) SERVICE_NAMES[a] else null }
            if (source == null && service != null) source = Source.WEB
            words.mapNotNullTo(cuts) { CUTS[it] }
            if ("finalcut" in pairs) cuts += "final"
            if (part == null) part = PART.find(whole)?.groupValues?.get(1)
            if (("hi" in words || "sdh" in words) && "nonhi" !in all && "nonhi" !in pairs && "nonsdh" !in pairs) hearing = true
            GROUP.find(whole)?.let { groups += group(it.groupValues[1]) }
            BRACKETS.findAll(whole).map { it.groupValues[1] }.filter { b -> b.none { it == ' ' } }.forEach { groups += group(it.substringBefore('.')) }
        }
        return Facts(source, service, groups.filterTo(LinkedHashSet()) { it.length >= 2 && it !in NO_GROUP && it.any(Char::isLetter) && it.all { c -> c.isLetterOrDigit() || c == '_' } }, cuts, part, hearing)
    }

    /** (YIFY's and YTS's are the same people's.) */
    private fun group(s: String) = s.lowercase().trim('_', ' ').let { if (it == "yify") "yts" else it }

    /** The higher, the surer that [sub] is timed for a copy with these [facts]. Zero: nothing is known either way. */
    fun score(sub: SubtitleItem, facts: Facts): Int {
        if (sub.url in facts.exact) return EXACT
        val s = of(sub)
        var n = 0
        if (s.source != null && facts.source != null) n += near(s.source, facts.source)
        // (The same group's from another source is another release.)
        val same = s.source == null || facts.source == null || s.source == facts.source
        if (same && s.groups.any { it in facts.groups }) n += 60
        if (s.service != null && s.service == facts.service) n += 15
        n -= 40 * ((s.cuts - facts.cuts).size + (facts.cuts - s.cuts).size)
        if (s.part != facts.part) n -= 40
        if (s.hearing) n -= 5 // the words are enough for most; otherwise it's as good
        return n
    }

    /**
     * Measured on the English subtitles of fourteen films and episodes: two for the same source are in step
     * six to nine times out of ten; BluRay and HD DVD always; BluRay and WEB are mostly less than a second
     * apart, BluRay and DVD ten seconds, anything and TV over a minute, and nothing fits a cinema recording.
     */
    private fun near(a: Source, b: Source): Int {
        val two = setOf(a, b)
        return when {
            Source.CINEMA in two -> if (a == b) 5 else -60
            a == b -> SAME
            two == setOf(Source.DISC, Source.HD_DVD) -> SAME - 5
            two == setOf(Source.DISC, Source.WEB) -> 15
            Source.TV in two -> -30
            else -> -10
        }
    }

    /** Read once each: a list is sorted again for every copy. */
    private val known = java.util.concurrent.ConcurrentHashMap<SubtitleItem, Facts>()
    private fun of(sub: SubtitleItem) = known[sub] ?: read(sub.release, sub.file).also { if (known.size > 2_000) known.clear(); known[sub] = it }

    /** What [stream]'s names say. (Its addon's own name for it only when nothing else does.) */
    fun of(stream: StreamItem): Facts {
        val f = read(stream.filename, stream.description.lineSequence().firstOrNull())
        return if (f.source != null) f else read(stream.name).let { f.copy(source = it.source, service = it.service) }
    }

    /** [subs] with the ones that fit [facts] best first, otherwise as they were. */
    fun sort(subs: List<SubtitleItem>, facts: Facts): List<SubtitleItem> = subs.map { it to score(it, facts) }.sortedByDescending { it.second }.map { it.first }

    /** What to call [sub] next to its language: that it was made for this copy, or for which other one; null when nobody says. */
    fun label(sub: SubtitleItem, facts: Facts): String? {
        if (sub.url in facts.exact) return "made for this file"
        val s = of(sub); val hearing = if (s.hearing) " (SDH)" else ""
        val same = s.groups.any { it in facts.groups } && (s.source == null || facts.source == null || s.source == facts.source)
        if (same && s.cuts == facts.cuts && s.part == facts.part) return "made for this release$hearing"
        val group = s.groups.firstOrNull()?.let { g -> Regex("(?i)" + Regex.escape(g)).find(sub.release.orEmpty() + " " + sub.file.orEmpty())?.value ?: g.uppercase() }
        return listOfNotNull(s.source?.label, group, s.part?.let { "CD$it" }).joinToString(" ").ifBlank { null }?.plus(hearing)
    }

    /**
     * The one of [subs] (sorted by [sort]) to put on by itself in a language ([mine]). Some are badly timed whatever
     * their name says, so they vote: a few in the language and a few in others that were made for the same
     * kind of copy are read ([cues]), and the one that agrees best with the rest wins. Null: none can be read.
     */
    suspend fun vote(subs: List<SubtitleItem>, facts: Facts, mine: (SubtitleItem) -> Boolean, cues: suspend (SubtitleItem) -> List<Cue>?): SubtitleItem? = coroutineScope {
        suspend fun lines(s: SubtitleItem) = withTimeoutOrNull(PATIENCE_MS) { cues(s) }
        val ours = subs.filter(mine)
        ours.firstOrNull { it.url in facts.exact }?.let { if (lines(it) != null) return@coroutineScope it }
        val others = subs.filter { !mine(it) }.filter { score(it, facts) >= SUCH }.distinctBy { it.lang }.take(OTHERS)
        val read = (ours.take(OURS) + others).map { s -> async { lines(s)?.takeIf { it.size >= LINES }?.let { c -> s to LongArray(c.size) { i -> c[i].startMs }.apply { sort() } } } }.awaitAll().filterNotNull()
        val able = read.filter { mine(it.first) }.ifEmpty { return@coroutineScope ours.take(TRIES).firstOrNull { lines(it) != null } }
        able.maxByOrNull { (s, at) ->
            read.sumOf { (v, there) ->
                // (One that's known to be made for this file, in another language, knows best.)
                val weight = score(v, facts).let { if (it >= EXACT) 3.0 else if (it >= SUCH) 1.0 else if (it >= 0) 0.15 else 0.0 }
                if (v === s || weight == 0.0) 0.0 else weight * maxOf(0.0, minOf(shared(at, there), shared(there, at)) - 0.2)
            } + score(s, facts) / 150.0
        }!!.first
    }

    /** The share of the moments in [a] at which [b] has a line starting, too. Two that have nothing to do with each other come to about a fifth. */
    private fun shared(a: LongArray, b: LongArray): Double {
        var j = 0
        return a.count { t -> while (j + 1 < b.size && b[j + 1] <= t) j++; abs(b[j] - t) <= NEAR_MS || (j + 1 < b.size && b[j + 1] - t <= NEAR_MS) }.toDouble() / a.size
    }

    private const val EXACT = 10_000
    private const val SAME = 50
    /** From here on it's one for such a copy. */
    private const val SUCH = 40
    private const val OURS = 3
    private const val OTHERS = 5
    private const val LINES = 40
    private const val TRIES = 8
    private const val PATIENCE_MS = 8_000L
    private const val NEAR_MS = 350L
}

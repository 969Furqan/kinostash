package app.kinostash.android.data

import app.kinostash.android.player.iso3

/**
 * The languages a copy's sound is in, as far as its name and its addon's description say. A copy that
 * doesn't say has the original sound: it's the dubs that are named ("ITA", "TRUEFRENCH", "Hindi Dubbed").
 */
object SoundLanguages {
    /**
     * [languages]: the ones that are named (codes as [iso3] has them); empty when none is. [several]: "MULTi",
     * "Dual Audio" and the like: there's more than one, maybe not all of them named. [original]: the original is among them.
     */
    data class Said(val languages: Set<String> = emptySet(), val several: Boolean = false, val original: Boolean = false) {
        /** Only by how it's written or where it's from: there may be more to it. */
        internal var vague = false
        /** What it has subtitles in ("?": it says so in one word). */
        internal var subtitles: Set<String> = emptySet()
        /** What its subtitles are in. */
        var reading = CopySubtitles.Said()
            internal set
    }

    /** Words and codes that can't be mistaken for anything else once the title is over. */
    private val WORDS: Map<String, String> = listOf(
        "eng" to "english eng ingles inglés anglais inglese englisch", "rus" to "russian rus русский рус", "ukr" to "ukrainian ukr українська укр",
        "ita" to "italian italiano ita", "fra" to "french truefrench vff vfq vfi vf2 vf francais français fre fra", "deu" to "german deutsch ger deu",
        "spa" to "spanish español espanol castellano latino lat spa esp espanhol", "por" to "portuguese portugues português dublado dublada nacional ptbr brazilian",
        "hin" to "hindi hin", "tam" to "tamil tam", "tel" to "telugu tel", "mal" to "malayalam", "kan" to "kannada", "ben" to "bengali bangla", "pan" to "punjabi", "mar" to "marathi", "urd" to "urdu", "guj" to "gujarati",
        "kor" to "korean kor", "jpn" to "japanese jap jpn", "zho" to "chinese chi mandarin cantonese 国语 國語 粤语 粵語 国配 國配 中配 国英双语 国粤双语",
        "pol" to "polish polski pol lektor pldub", "ces" to "czech cze česky cesky čeština", "slk" to "slovak slk slovensky", "hun" to "hungarian hun magyar", "tur" to "turkish tur türkçe turkce dublaj",
        "ell" to "greek", "nld" to "dutch flemish", "swe" to "swedish swe", "nor" to "norwegian", "dan" to "danish", "fin" to "finnish", "ron" to "romanian", "bul" to "bulgarian bul", "hrv" to "croatian", "srp" to "serbian",
        "slv" to "slovenian", "heb" to "hebrew heb", "ara" to "arabic", "fas" to "persian farsi", "tha" to "thai", "vie" to "vietnamese", "ind" to "indonesian", "msa" to "malay", "lit" to "lithuanian", "lav" to "latvian",
        "est" to "estonian", "kat" to "georgian", "cat" to "catalan català", "eus" to "basque", "glg" to "galician", "isl" to "icelandic", "fil" to "filipino tagalog",
    ).flatMap { (code, words) -> words.split(' ').map { it to code } }.toMap()

    /** Of two letters: only in a row of languages ("EN/ITA/FR") or in brackets ("[PL]"). */
    private val SHORT = mapOf(
        "EN" to "eng", "RU" to "rus", "UA" to "ukr", "UK" to "ukr", "IT" to "ita", "FR" to "fra", "DE" to "deu", "ES" to "spa", "PT" to "por", "BR" to "por", "HI" to "hin", "KO" to "kor", "KR" to "kor", "JA" to "jpn", "JP" to "jpn",
        "ZH" to "zho", "CN" to "zho", "PL" to "pol", "CZ" to "ces", "SK" to "slk", "HU" to "hun", "TR" to "tur", "NL" to "nld", "SE" to "swe", "SV" to "swe", "NO" to "nor", "DK" to "dan", "FI" to "fin", "RO" to "ron", "BG" to "bul", "GR" to "ell", "AR" to "ara", "IL" to "heb",
    )
    private val SUBTITLES = setOf(
        "sub", "subs", "subbed", "subtitle", "subtitles", "subtitled", "esub", "esubs", "msub", "msubs", "softsub", "softsubs", "hardsub", "hardsubs", "subforced", "sottotitoli", "sottotitolato",
        "legendas", "legendado", "legendada", "napisy", "titulky", "altyazı", "altyazili", "altyazılı", "forced", "субтитры", "титры", "сабы",
    )
    /** The original, with subtitles or besides a dub. */
    private val ORIGINAL = setOf("original", "vostfr", "vost", "vose", "vosta", "voa", "vo", "legendado", "legendada", "subbed", "оригинал")
    /** "SWESUB", "NLSubs", "subita". */
    private val SUBBED_IN = Regex("(?i)(swe|nl|dk|no|fi|ro|pl|cz|gr|eng?|ita?|fr|fre|french|spa|esp?|ger|de|pt|por|hun|tur|nor|dan|nordic|kor|rus|heb|ara)[ -]?subs?|subs?(ita|eng|french|fr|esp|spa|ger|de)")
    private val SOUND_WORDS = setOf("dubbed", "dub", "audio", "mkv", "avi", "mp4", "sub", "subs")
    private val SEVERAL = setOf("multi", "multilang", "multilingual", "dual", "2audio", "3audio", "4audio", "dualaudio", "multiaudio", "bilingual", "трёхязычный")
    /** Russian releases say how it was translated. */
    private val RUSSIAN_VOICES = setOf("mvo", "dvo", "avo", "mvo2", "озвучка", "дубляж", "дублированный", "многоголосый")

    /** Sites that only have copies in their own language, by how addons name them. */
    private val SITES = mapOf(
        "rutor" to "rus", "rutracker" to "rus", "nnmclub" to "rus", "kinozal" to "rus", "megapeer" to "rus", "torrent9" to "fra", "yggtorrent" to "fra", "oxtorrent" to "fra", "cpasbien" to "fra", "sharewood" to "fra",
        "ilcorsaronero" to "ita", "mircrew" to "ita", "dontorrent" to "spa", "elitetorrent" to "spa", "mejortorrent" to "spa", "wolfmax4k" to "spa", "wolfmax" to "spa", "pctnew" to "spa", "atomohd" to "spa", "cinecalidad" to "spa",
        "comando" to "por", "bludv" to "por", "lapumia" to "por", "ondebaixa" to "por", "micoleaodublado" to "por", "besttorrents" to "pol", "torrentdosfilmes" to "por",
    )

    /** Where the title is over: the year (19.., 20..), the episode (S01E02, 1x02), or one of these. */
    private val OVER = setOf(
        "4k", "uhd", "bluray", "bdrip", "brrip", "bdremux", "bd", "web", "webdl", "webrip", "dvd", "dvdrip", "hdtv", "hdrip", "remux", "cam", "hdcam", "telesync",
        "season", "seasons", "temporada", "saison", "stagione", "staffel", "сезон",
    )
    /** What Torrentio and others put after the name, by these signs: how many share it, how big it is, where it's from. */
    private val SIGNS = setOf("👤", "💾", "⚙", "🌱", "📦", "🔗", "📅", "🎥", "🎞", "📺", "🔊", "🎧", "🗣", "🌐", "🌎", "🌍", "🌏", "💬", "🧑", "🔎", "💿").mapTo(HashSet()) { it.codePointAt(0) }
    /** After these come the languages. */
    private val SPOKEN = setOf("🗣", "🌐", "🌎", "🌍", "🌏").mapTo(HashSet()) { it.codePointAt(0) }
    private const val SITE = '\u2699' // ⚙

    private val COUNTRY_LANGUAGE = mapOf(
        "GB" to "eng", "US" to "eng", "AU" to "eng", "CA" to "eng", "RU" to "rus", "UA" to "ukr", "IT" to "ita", "FR" to "fra", "DE" to "deu", "AT" to "deu", "ES" to "spa", "MX" to "spa", "AR" to "spa", "PT" to "por", "BR" to "por",
        "IN" to "hin", "KR" to "kor", "JP" to "jpn", "CN" to "zho", "TW" to "zho", "HK" to "zho", "PL" to "pol", "CZ" to "ces", "SK" to "slk", "HU" to "hun", "TR" to "tur", "GR" to "ell", "NL" to "nld", "BE" to "nld", "SE" to "swe", "NO" to "nor",
        "DK" to "dan", "FI" to "fin", "RO" to "ron", "BG" to "bul", "HR" to "hrv", "RS" to "srp", "SI" to "slv", "IL" to "heb", "SA" to "ara", "AE" to "ara", "IR" to "fas", "TH" to "tha", "VN" to "vie", "ID" to "ind", "MY" to "msa", "LT" to "lit", "LV" to "lav",
        "EE" to "est", "GE" to "kat", "IS" to "isl", "PH" to "fil", "PK" to "urd", "BD" to "ben",
    )
    /** A run of letters and digits in a name, and the [language] it stands for. */
    internal class Word(val text: String, val from: Int, val to: Int) {
        val low = text.lowercase()
        var language: String? = null
        val capitals get() = text.all { it in 'A'..'Z' }
    }

    /** The language a word or code of a name stands for, once it's clear that it's one. */
    internal fun code(w: Word): String? = w.language ?: WORDS[w.low] ?: SHORT[w.text]

    private fun words(s: String): List<Word> {
        val out = ArrayList<Word>(24)
        var i = 0
        while (i < s.length) {
            if (!s[i].isLetterOrDigit()) { i++; continue }
            val from = i
            while (i < s.length && s[i].isLetterOrDigit()) i++
            out += Word(s.substring(from, i), from, i)
        }
        return out
    }

    /** [description]: the copy's name, its file's, and what the addon adds, a line each. */
    fun read(description: String, name: String = "", filename: String? = null): Said {
        val inside = ArrayList<CopySubtitles.Said>(4)
        return read(description, name, filename, inside).also { it.reading = inside.fold(CopySubtitles.Said()) { a, b -> a + b } }
    }

    private fun read(description: String, name: String, filename: String?, inside: MutableList<CopySubtitles.Said>): Said {
        // What's a name, what's said after a sign, which flags there are, and the site it's from.
        val names = ArrayList<String>(4); val flags = LinkedHashSet<String>(); val spoken = LinkedHashSet<String>(); var site: String? = null
        for (line in description.lineSequence() + name.lineSequence().map { "\u2699$it" }) {
            var end = -1; var i = 0; var told = -1
            while (i < line.length) {
                val c = line.codePointAt(i); val n = Character.charCount(c)
                if (told >= 0 && c in SIGNS) { words(line.substring(told, i)).mapNotNullTo(spoken) { WORDS[it.low] }; told = -1 }
                if (c in SIGNS && end < 0) end = i
                if (c in SPOKEN) told = i + n
                if (c in FLAG_A..FLAG_Z && i + 4 <= line.length) {
                    val d = line.codePointAt(i + 2)
                    if (d in FLAG_A..FLAG_Z) { if (end < 0) end = i; COUNTRY_LANGUAGE["${'A' + (c - FLAG_A)}${'A' + (d - FLAG_A)}"]?.let { flags += it }; i += 4; continue }
                }
                i += n
            }
            if (told >= 0) words(line.substring(told)).mapNotNullTo(spoken) { WORDS[it.low] }
            val at = line.indexOf(SITE)
            if (at > 0 && site == null) site = words(line.substring(at)).firstNotNullOfOrNull { SITES[it.low] }
            // ("Season 1/Film.S01E01.mkv" is a file in a folder; "Матрица / The Matrix ITA/ENG" isn't.)
            val said = (if (end < 0) line else line.substring(0, end)).trim().let { if (it.substringAfterLast('.').lowercase() in VIDEOS) it.substringAfterLast('/') else it }
            if (said.any(Char::isLetterOrDigit)) names.add(0, said)
        }
        filename?.let { names.add(0, it) }
        val each = names.map { n -> inName(n).also { inside += it.reading } }
        if (spoken.isNotEmpty()) return Said(spoken, spoken.size > 1)

        var several = false; var original = false; val subtitles = HashSet<String>(); var vague = emptySet<String>(); var named = emptySet<String>()
        // The file itself says it best (a pack has many), unless its torrent's name knows of more; then the flags, then the site.
        for (said in each) {
            several = several || said.several; original = original || said.original; subtitles += said.subtitles
            if (said.vague) { if (vague.isEmpty()) vague = said.languages } else if (said.languages.containsAll(named)) named = said.languages
        }
        if (named.isNotEmpty()) return Said(named, several, original)
        // Flags are for subtitles as well: a long row of them says nothing of the sound, nor does one for the subtitles it names.
        val flagged = flags.takeIf { it.size <= MANY_FLAGS && (vague.isNotEmpty() || "?" !in subtitles) }.orEmpty()
        (vague + (flagged - subtitles)).let { if (it.isNotEmpty()) return Said(it, several, original) }
        return Said(setOfNotNull(site ?: names.firstNotNullOfOrNull { n -> words(n).firstNotNullOfOrNull { SITES[it.low] } }), several, original)
    }
    private const val MANY_FLAGS = 3
    private val VIDEOS = setOf("mkv", "mp4", "avi", "m4v", "ts", "wmv", "mov", "webm", "mpg")
    private const val FLAG_A = 0x1F1E6
    private const val FLAG_Z = 0x1F1FF

    private fun over(w: Word, next: Word?): Boolean {
        val t = w.low
        if (t in OVER || (t == "blu" && next?.low == "ray")) return true
        val first = t.takeWhile { it in '0'..'9' }.length
        return when {
            first == t.length -> t.length == 4 && (t.startsWith("19") || t.startsWith("20"))
            first in 3..4 && t.length == first + 1 -> t.last() == 'p' || t.last() == 'i'
            first in 1..2 -> t[first] == 'x' && t.length in first + 2..first + 4 && t.drop(first + 1).all { it in '0'..'9' }
            first == 0 && t[0] == 's' && t.length > 1 -> {
                val n = t.drop(1).takeWhile { it in '0'..'9' }.length
                n in 1..3 && (t.length == n + 1 || (t[n + 1] == 'e' && t.length > n + 2 && t.drop(n + 2).all { it in '0'..'9' }))
            }
            else -> false
        }
    }

    /** Between languages in a row: "EN/ITA", "Tam + Tel". */
    private fun row(s: String) = s.trim(' ').let { it.length == 1 && it[0] in "/+&,|" }

    /** What one name says. */
    fun inName(name: String): Said {
        val words = words(name)
        val first = words.indices.firstOrNull { over(words[it], words.getOrNull(it + 1)) }
        val at = first?.let { words[it].from } ?: 0
        val mixed by lazy(LazyThreadSafetyMode.NONE) { name.any { it in 'a'..'z' } }
        fun between(a: Word, b: Word) = name.substring(a.to, b.from)
        for ((i, w) in words.withIndex()) {
            // Before the title is over only capitals count ("ITA ENG"): the title has words of its own ("The Italian Job").
            val counts = (first != null && w.from >= at) || (w.text.length == 3 && w.capitals && mixed)
            if (counts) w.language = WORDS[w.low]
            if (w.language == null && w.text.length == 2) SHORT[w.text]?.let { code ->
                val b = words.getOrNull(i - 1); val n = words.getOrNull(i + 1)
                fun next(a: Word, c: Word, other: Word) = between(a, c).let { row(it) || (counts && SHORT[other.text] != null && (it == "." || it == "-")) }
                val inRow = (b != null && next(b, w, b) && (b.language != null || SHORT[b.text] != null)) || (n != null && next(w, n, n) && (SHORT[n.text] != null || WORDS[n.low] != null))
                val alone = name.getOrNull(w.from - 1).let { it == '[' || it == '(' } && name.getOrNull(w.to).let { it == ']' || it == ')' }
                if (inRow || alone) w.language = code
            }
        }
        // "…FRENCH HDTV", "The Matrix Hindi": right where the title ends. (The first word is always the title's.)
        var k = (first ?: words.size) - 1
        while (k > 0) {
            val w = words[k--]
            if (w.language == null) w.language = WORDS[w.low]?.takeIf { w.low.length > 3 || w.capitals }
            if (w.language == null && w.low !in SEVERAL && w.low !in SOUND_WORDS) break
        }
        // What's said of subtitles isn't about the sound: "ITA ENG SUB ITA", "Sub (Rus Eng)", "Eng Subs".
        val aside = HashSet<Word>(); var subbed = false; var multiSubs = false
        for ((i, w) in words.withIndex()) {
            if ("sub" in w.low && w.low.length > 4 && SUBBED_IN.matches(w.low)) subbed = true
            if (w.low !in SUBTITLES) continue
            val before = words.getOrNull(i - 1)
            if (before?.low == "multi") multiSubs = true
            var j = i + 1
            // "[Multiple Subtitle] [ENG][SPA]": all of them.
            val apart = (before?.low == "multi" || before?.low == "multiple") && name.getOrNull(w.to) == ']'
            val group = apart || name.startsWith("(", w.to) || name.startsWith(" (", w.to)
            while (j < words.size && (words[j].language != null || (group && words[j].text.length in 2..3)) && (apart || between(words[j - 1], words[j]).none { it == ')' || it == ']' })) { aside += words[j]; j++ }
            // ("English Subs", but not "Ingles+Subs" or "[Hindi English] ESub".)
            if (j == i + 1 && before != null && between(before, w).all { it in " ._-" } && (before.language == "eng" || w.low != "subbed") && !w.low.startsWith("esub") && !w.low.startsWith("msub")) {
                if (before.language != null) aside += before else SHORT[before.text.uppercase()]?.let { code -> before.language = code; aside += before }
            }
        }
        val said = LinkedHashSet<String>(); val low = HashSet<String>(); var germanToo = false; var russian = false; var ukrainian = false
        for ((i, w) in words.withIndex()) {
            if (w.language != null && w !in aside) said += w.language!!
            low += w.low
            if (w.language == "deu" && words.getOrNull(i + 1)?.low.let { it == "dl" || it == "ml" }) germanToo = true
            if (w.low.length >= 3 && w.low.all { it in '\u0400'..'\u04FF' }) { russian = true; if (w.low.any { it in "іїєґ" }) ukrainian = true }
        }
        val several = germanToo || low.any { it in SEVERAL && !(it == "multi" && multiSubs) }
        val asideCodes = aside.mapNotNullTo(HashSet()) { it.language }
        val voices = low.any { it in RUSSIAN_VOICES } || ("dub" in low && ("original" in low || "rus" in asideCodes))
        val named = said.isNotEmpty() || voices
        if ((voices || russian) && "rus" !in said && "ukr" !in said) said += if (russian && ukrainian) "ukr" else "rus"
        // Spanish recorded series: "[HDTV][Cap.305]".
        if (words.zipWithNext().any { (a, b) -> a.low == "cap" && b.low.length in 3..4 && b.low.all(Char::isDigit) } || low.any { it.length in 6..7 && it.startsWith("cap") && it.drop(3).all(Char::isDigit) }) said += "spa"
        // "Dubbed" and no word of the language: into English.
        if (said.isEmpty() && ("dubbed" in low || ("dub" in low && !several))) said += "eng"
        // French scene releases: "MULTi" is the French sound and the original.
        val original = germanToo || low.any { it in ORIGINAL } || ("multi" in low && !multiSubs && words.zipWithNext().none { (a, b) -> a.low == "multi" && b.low == "audio" })
        return Said(said, several, original).also { it.vague = russian && !named; it.subtitles = if (subbed) asideCodes + "?" else asideCodes; it.reading = CopySubtitles.inName(name, words, it) }
    }
}

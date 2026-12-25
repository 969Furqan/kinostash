package app.kinostash.android.data

/**
 * What a copy's subtitles are in, as far as its name says. With a show in a language you don't speak that decides whether
 * you can watch it: a donghua made for Russia has Russian ones, a recording from TV none at all, and often no addon has any either.
 */
object CopySubtitles {
    /**
     * [languages]: those that are named (codes as [app.kinostash.android.player.iso3] has them). [several]: "MultiSub", there are more than are named.
     * [none]: it's as it was broadcast ("raw"). [fans]: from people who translate ("[HuangSubs]"), and it doesn't say into what: nearly always English.
     * [service]: from one that shows it with subtitles in many languages (Crunchyroll).
     */
    data class Said(val languages: Set<String> = emptySet(), val several: Boolean = false, val none: Boolean = false, val fans: Boolean = false, val service: Boolean = false) {
        operator fun plus(o: Said) = Said(languages + o.languages, several || o.several, none || o.none, fans || o.fans, service || o.service)
    }

    private val SUB = setOf("sub", "subs", "subbed", "subtitle", "subtitles", "subtitled", "softsub", "softsubs", "hardsub", "hardsubs", "softsubbed", "hardsubbed", "subforced")
    /** In one word: "EngSubs", "SWESUB", "EngSoftSubs", and "SUBFRENCH", "subita". */
    private val IN = mapOf(
        "e" to "eng", "en" to "eng", "eng" to "eng", "english" to "eng", "swe" to "swe", "nl" to "nld", "dk" to "dan", "dan" to "dan", "no" to "nor", "nor" to "nor", "fi" to "fin", "fin" to "fin", "ro" to "ron", "pl" to "pol",
        "cz" to "ces", "gr" to "ell", "it" to "ita", "ita" to "ita", "fr" to "fra", "fre" to "fra", "french" to "fra", "es" to "spa", "esp" to "spa", "spa" to "spa", "de" to "deu", "ger" to "deu", "pt" to "por", "ptbr" to "por",
        "por" to "por", "hun" to "hun", "tur" to "tur", "kor" to "kor", "rus" to "rus", "heb" to "heb", "ara" to "ara", "vie" to "vie", "viet" to "vie", "indo" to "ind", "thai" to "tha", "chi" to "zho",
    )
    private val JOINED = Regex("(${IN.keys.joinToString("|")})(?:soft|hard)?sub(?:s|bed|titles?)?|subs?(${IN.keys.filter { it.length > 2 }.joinToString("|")})")
    private val SEVERAL = Regex("(?:multi|multiple|m)(?:soft|hard)?subs?")
    /** One word that says both. */
    private val WORDS = mapOf(
        "vostfr" to "fra", "vost" to "fra", "stfr" to "fra", "vosta" to "eng", "vose" to "spa", "subtitulado" to "spa", "subtitulada" to "spa", "subtitulos" to "spa", "subtítulos" to "spa", "legendado" to "por", "legendada" to "por",
        "legendas" to "por", "napisy" to "pol", "titulky" to "ces", "altyazı" to "tur", "altyazili" to "tur", "altyazılı" to "tur", "субтитры" to "rus", "титры" to "rus", "сабы" to "rus", "суб" to "rus", "sottotitoli" to "ita",
        "sottotitolato" to "ita", "untertitel" to "deu", "omu" to "deu", "chs" to "zho", "cht" to "zho", "big5" to "zho", "jpsc" to "zho", "jptc" to "zho",
    )
    /** Who translates into something else, or puts out several, by a word of their name. */
    private val TEAMS = mapOf(
        "puyasubs" to "spa", "cameesp" to "spa", "kashi" to "fra", "t3kashi" to "fra", "kaf" to "fra", "tsundere" to "fra", "kaerizaki" to "fra", "anitsu" to "por", "korsars" to "rus", "lolihouse" to "zho", "lilith" to "zho", "国漫" to "zho", "baha" to "zho", "adn" to "fra", "nakama" to "ell",
    )
    /** Who translates into English and doesn't say so, donghua above all. (Of 4,400 releases of 30 shows, theirs were never anything else.) */
    private val ENGLISH = setOf("shridhuu", "fsp", "tlh1138", "sankyuu", "yuehuang", "animexin", "bullitsect", "bluesilversect", "sav1or", "anozu", "ember", "judas", "asw", "dkb", "yameii", "horriblerips", "mtbb", "subsplease")
    /** TV in Japan, and how it's recorded. */
    private val AS_BROADCAST = setOf("abema", "unext", "bs11", "shincaps", "moozzi2", "reinforce", "mpeg", "mpeg2", "bdmv", "bdiso")

    /** What one name says. [sound]: what it says of the sound. */
    internal fun inName(name: String, words: List<SoundLanguages.Word>, sound: SoundLanguages.Said): Said {
        val languages = HashSet<String>(); var several = false; var none = false; var fans = false; var service = false; var not: String? = null
        fun bracketed(w: SoundLanguages.Word) = name.getOrNull(w.from - 1).let { it == '[' || it == '(' || it == '【' || it == '_' } && name.getOrNull(w.to).let { it == ']' || it == ')' || it == '】' || it == '_' }
        for ((i, w) in words.withIndex()) {
            val low = w.low; val before = words.getOrNull(i - 1); val next = words.getOrNull(i + 1)
            WORDS[low]?.let { languages += it }; TEAMS[low]?.let { languages += it }
            if (low[0] > '\u2E7F') { han(low, languages); continue }
            if (low == "gb" && bracketed(w)) languages += "zho"
            if (low in SUB) {
                when {
                    before?.low == "multi" || before?.low == "multiple" -> several = true
                    // "No-Chi-Hardsub"
                    words.getOrNull(i - 2)?.low == "no" -> before?.let(SoundLanguages::code)?.let { not = it }
                    else -> {
                        // ("CHI+Sub" is the Chinese sound, and subtitles.)
                        val by = before?.takeIf { '+' !in name.substring(it.to, w.from) }
                        val said = listOfNotNull(by, words.getOrNull(i - 2)?.takeIf { by?.low == "hard" || by?.low == "soft" }).firstNotNullOfOrNull { SoundLanguages.code(it) } ?: next?.let { SoundLanguages.code(it) }
                        if (said != null) languages += said else if ("rus" in sound.languages) languages += "rus" else fans = true
                    }
                }
            } else if (low.length > 3 && "sub" in low) {
                if (SEVERAL.matches(low)) several = true
                else JOINED.matchEntire(low)?.let { m -> IN[m.groupValues[1].ifEmpty { m.groupValues[2] }]?.let { languages += it } }
                    ?: run { if (low !in TEAMS && low.endsWith("subs") && !low.endsWith("fansubs")) fans = true }
            }
            if (low == "raws" || low == "raw" || low.endsWith("raws")) when (before?.low.takeIf { low == "raws" }) { "erai" -> several = true; "tsundere", "lilith", "nc" -> Unit; else -> none = true }
            if (low in AS_BROADCAST || (low == "at" && next?.low == "x" && name.getOrNull(w.to) == '-')) none = true
            if (low in ENGLISH || (low == "hall" && next?.low == "of" && words.getOrNull(i + 2)?.low == "c")) fans = true
            if ((w.text == "CR" || w.text == "HIDI" || w.text == "IQ" || low == "iqiyi" || low == "viki" || (low == "global" && before?.text == "B")) && (bracketed(w) || next?.low == "web" || name.getOrNull(w.from - 1) == '(' || name.getOrNull(w.from - 1) == '[')) service = true
        }
        // A list of them: "[Multiple Subtitle] [ENG][SPA]", "Sub (Rus Eng)".
        languages += sound.subtitles - "?" - setOfNotNull(not)
        return Said(languages, several, none, fans, service)
    }

    /** Chinese characters: "简繁内封字幕" (simplified and traditional subtitles), "中英双语" (with English). A title in them says nothing. */
    private fun han(w: String, to: MutableSet<String>) {
        val chinese = w.any { it in "简繁簡" } || "中字" in w || "字幕" in w || "内嵌" in w || "内封" in w || "內嵌" in w || "內封" in w || "招募" in w || "双语" in w || "雙語" in w
        if (chinese) { to += "zho"; if ('英' in w) to += "eng" }
    }
}

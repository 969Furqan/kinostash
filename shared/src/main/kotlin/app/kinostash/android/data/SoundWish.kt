package app.kinostash.android.data

import app.kinostash.android.player.iso3

/**
 * What a film or show should sound like: in the [language] you asked for, or (null) the way it was made, in
 * one of [original] (empty when nobody says). [any]: it doesn't matter. [reads]: the language you need subtitles in when you
 * hear the original; null when you don't need any.
 */
data class SoundWish(val language: String? = null, val original: List<String> = emptyList(), val any: Boolean = false, val reads: String? = null) {
    /** The languages of the sound track to play, the best first. (An Indian film can be in any of a dozen: what its file begins with is right.) */
    val tracks: List<String> get() = listOfNotNull(language, original.singleOrNull()).distinct()

    /**
     * How [s] sounds: [CLEAN] just as wished, [AMONG] as wished, and in other languages, [ORIGINAL] not in the
     * language you asked for but in the original, [FOREIGN] only in others. What isn't said counts as the original.
     */
    fun fit(s: StreamItem): Int = fit(s.sound)

    internal fun fit(said: SoundLanguages.Said): Int {
        if (any) return CLEAN
        val named = said.languages
        val target = if (language != null) setOf(language) else original.toSet()
        // Made in the language you asked for (or that's all we know).
        val asMade = language == null || original.isEmpty() || language in original
        if (named.any { it in target }) return if (named.all { it in target } && !said.several) CLEAN else AMONG
        if (named.isEmpty()) return when {
            asMade -> if (said.several) AMONG else CLEAN
            // "Dual Audio" with nothing more is the original and English, a French "MULTi" the original and French; which others those are, nobody knows.
            said.several && (language == "eng" || (language == "fra" && said.original)) -> AMONG
            else -> ORIGINAL
        }
        // Named, but only others. "Dual Audio Hindi" is Hindi and the original.
        if (asMade && (said.original || said.several)) return AMONG
        if (target.isEmpty()) return if ("eng" in named) AMONG else ORIGINAL
        return if (said.original || said.several || named.any { it in original }) ORIGINAL else FOREIGN
    }

    /** Can you read [s]'s subtitles: [YES], [NO], or [MAYBE] when it doesn't say. (Always [YES] when you don't need any.) */
    fun reading(s: StreamItem): Int = if (any || reads == null) YES else reading(s.sound)

    internal fun reading(said: SoundLanguages.Said): Int {
        val wanted = reads ?: return YES
        val sub = said.reading
        return when {
            // (A copy that's dubbed into it, too, has them for the original.)
            wanted in sub.languages || wanted in said.languages -> YES
            // "MultiSub" with a list: those are all.
            sub.languages.isNotEmpty() -> if (sub.several && sub.languages.size < 2) YES else NO
            sub.several -> YES
            sub.none -> NO
            // Made for people who speak something else. (Not "Dual Audio Hindi": that's for everybody.)
            said.languages.any { it !in original } -> if (said.several && !said.original && "por" !in said.languages) MAYBE else NO
            // ("MULTi" alone is a French one.)
            sub.service && !(said.several && said.original) -> YES
            wanted == "eng" && (sub.fans || (said.several && !said.original)) -> YES
            else -> MAYBE
        }
    }

    /** The more, the less can go wrong with [s]: subtitles you can read, and no other languages in it. */
    fun sureness(s: StreamItem): Int = (if (reading(s) == YES) 2 else 0) + (if (fit(s) == CLEAN) 1 else 0)

    /** What to say of [s]'s subtitles next to it, when you need some: "English subtitles", "Russian subtitles", "No subtitles"; null when it doesn't say. */
    fun subtitles(s: StreamItem): String? {
        val wanted = reads?.takeIf { !any && (language == null || fit(s) < AMONG) } ?: return null
        val sub = s.sound.reading
        return when {
            wanted in sub.languages -> "${name(wanted)} subtitles"
            sub.languages.isNotEmpty() && reading(s) == NO -> "${name(sub.languages.min())} subtitles"
            sub.several || (sub.service && reading(s) == YES) -> "Several subtitles"
            sub.none && reading(s) == NO -> "No subtitles"
            else -> null
        }
    }

    /** [copies] as they come, but those that don't sound as wished after the others. */
    fun order(copies: List<StreamItem>): List<StreamItem> = if (any && copies.none { it.other != null }) copies else copies.sortedBy { -group(it) }

    /** Where [s] stands in such a list: [OTHER] when it seems to be another episode, [AMONG] with those that sound as wished, else [ORIGINAL], [UNREAD] (you'd hear the original, and couldn't read its subtitles) or [FOREIGN]. */
    fun group(s: StreamItem): Int {
        if (s.other != null) return OTHER
        val fit = fit(s)
        val hearsOriginal = fit == ORIGINAL || (language == null && fit > ORIGINAL)
        return if (hearsOriginal && reading(s) == NO) UNREAD else minOf(fit, AMONG)
    }

    /** What to write above those of a [group] that come after the others. */
    fun heading(group: Int): String = if (group == OTHER) "By their names, these are other episodes" else if (group == ORIGINAL && language != null) "With the original sound" else if (group == UNREAD) "With subtitles in other languages, or none" else "In other languages"

    /** What to say of [s]'s sound next to it: "Russian + original", "English + Italian"; null when it's simply the original, or doesn't say. */
    fun label(s: StreamItem): String? {
        val said = s.sound
        if (any || (language == null && fit(said) == CLEAN)) return null
        if (said.languages.isEmpty()) return if (said.several) "Several languages" else null
        val names = said.languages.sortedBy { if (it == language) 0 else if (it in original) 1 else 2 }.map(::name)
        val more = said.original && original.isNotEmpty() && said.languages.none { it in original }
        return if (names.size > 2) "${names[0]} + ${names.size - 1} more" else (names + listOfNotNull("original".takeIf { more })).joinToString(" + ")
    }

    /** When [s], the best there is, isn't what was wished for: what to say about that. */
    fun note(s: StreamItem): String? = when {
        any || s.other != null || group(s) >= AMONG -> null
        group(s) == UNREAD -> "Only found it with " + (subtitles(s)?.takeIf { it != "No subtitles" } ?: if (s.sound.reading.none) "no subtitles" else "subtitles in another language")
        language != null && fit(s) == ORIGINAL -> "No copy in ${name(language)}: this one has the original sound"
        else -> "Only found it in ${label(s) ?: "another language"}"
    }

    companion object {
        private val names = java.util.concurrent.ConcurrentHashMap<String, String>()
        private fun name(code: String) = names.getOrPut(code) { app.kinostash.android.player.languageDisplayName(code) }

        const val OTHER = 0
        const val FOREIGN = 1
        const val UNREAD = 2
        const val ORIGINAL = 3
        const val AMONG = 4
        const val CLEAN = 5
        const val NO = 0
        const val MAYBE = 1
        const val YES = 2
        /** Any copy will do. */
        val ANY = SoundWish(any = true)

        private val ENGLISH = setOf("United States", "United States of America", "USA", "US", "United Kingdom", "UK", "GB", "Great Britain", "Australia", "AU", "New Zealand", "NZ", "Ireland", "IE")
        private val INDIAN = listOf("hin", "tam", "tel", "mal", "kan", "ben", "pan", "mar", "guj", "urd")
        private val SPOKEN: Map<String, List<String>> = mapOf(
            "Canada" to listOf("eng", "fra"), "CA" to listOf("eng", "fra"), "India" to INDIAN, "IN" to INDIAN, "South Africa" to listOf("eng"), "Nigeria" to listOf("eng"),
            "Belgium" to listOf("nld", "fra"), "Switzerland" to listOf("deu", "fra"), "Austria" to listOf("deu"), "West Germany" to listOf("deu"), "East Germany" to listOf("deu"), "Germany" to listOf("deu"), "DE" to listOf("deu"),
            "France" to listOf("fra"), "FR" to listOf("fra"), "Italy" to listOf("ita"), "IT" to listOf("ita"), "Spain" to listOf("spa"), "ES" to listOf("spa"), "Mexico" to listOf("spa"), "Argentina" to listOf("spa"), "Colombia" to listOf("spa"),
            "Chile" to listOf("spa"), "Peru" to listOf("spa"), "Uruguay" to listOf("spa"), "Cuba" to listOf("spa"), "Venezuela" to listOf("spa"), "Portugal" to listOf("por"), "Brazil" to listOf("por"), "BR" to listOf("por"),
            "Japan" to listOf("jpn"), "JP" to listOf("jpn"), "South Korea" to listOf("kor"), "KR" to listOf("kor"), "Korea" to listOf("kor"), "China" to listOf("zho"), "CN" to listOf("zho"), "Hong Kong" to listOf("zho"), "Taiwan" to listOf("zho"),
            "Russia" to listOf("rus"), "Soviet Union" to listOf("rus"), "Ukraine" to listOf("ukr"), "Poland" to listOf("pol"), "Czech Republic" to listOf("ces"), "Czechia" to listOf("ces"), "Czechoslovakia" to listOf("ces"), "Slovakia" to listOf("slk"),
            "Hungary" to listOf("hun"), "Turkey" to listOf("tur"), "Türkiye" to listOf("tur"), "Greece" to listOf("ell"), "Netherlands" to listOf("nld"), "Sweden" to listOf("swe"), "Norway" to listOf("nor"), "Denmark" to listOf("dan"), "Finland" to listOf("fin"),
            "Iceland" to listOf("isl"), "Romania" to listOf("ron"), "Bulgaria" to listOf("bul"), "Serbia" to listOf("srp"), "Croatia" to listOf("hrv"), "Slovenia" to listOf("slv"), "Israel" to listOf("heb"), "Iran" to listOf("fas"), "Egypt" to listOf("ara"),
            "Lebanon" to listOf("ara"), "Saudi Arabia" to listOf("ara"), "Thailand" to listOf("tha"), "Vietnam" to listOf("vie"), "Indonesia" to listOf("ind"), "Malaysia" to listOf("msa"), "Philippines" to listOf("fil"), "Pakistan" to listOf("urd"),
            "Estonia" to listOf("est"), "Latvia" to listOf("lav"), "Lithuania" to listOf("lit"), "Georgia" to listOf("kat"),
        )

        /**
         * What a title from [countries] was made in. A country alone doesn't tell: "The Fifth Element" is from
         * France, "Snowpiercer" from South Korea, and both are in English. Its [copies] do. In 68 films looked
         * at, 14% or more of a foreign one's copies name its language (one of them: 7%), but 9% at most of an
         * English one's name that of another country it's from.
         *
         * [drawn]: it's an animation. Nobody in the East draws one in English, whatever the copies don't say; and when it's
         * from China and Japan, it's a Chinese one that was dubbed.
         */
        fun original(countries: List<String>, copies: List<StreamItem> = emptyList(), drawn: Boolean = false): List<String> {
            val can = countries.flatMap { c -> if (c in ENGLISH) listOf("eng") else SPOKEN[c].orEmpty() }.distinct()
            val said = copies.map { it.sound.languages }
            fun share(l: String) = if (said.isEmpty()) 0.0 else said.count { l in it }.toDouble() / said.size
            // Whatever the countries say (or don't): nearly every third copy names it.
            if (said.size >= MANY) said.flatten().toSet().filter { it != "eng" && it != "rus" }.maxByOrNull(::share)?.takeIf { share(it) >= 0.28 }?.let { return ifIndian(it) }
            val foreign = can.filter { it != "eng" }
            if (foreign.isEmpty()) return can
            if (drawn && "eng" !in can && foreign.any { it in EASTERN }) return listOf(foreign.sortedBy { if (it == "zho") 0 else 1 }.maxByOrNull { if (said.size < FEW) 0.0 else share(it) }!!)
            if (said.size < FEW) return if ("eng" in can) listOf("eng") else ifIndian(foreign.first())
            val most = foreign.maxByOrNull(::share)!!
            return if (share(most) >= if ("eng" in can) 0.12 else 0.05) ifIndian(most) else listOf("eng")
        }

        /** (The Hindi dub of a Telugu film is named more often than its own language.) */
        private fun ifIndian(l: String) = if (l in INDIAN) listOf(l) + (INDIAN - l) else listOf(l)

        private val EASTERN = setOf("jpn", "zho", "kor")
        private const val FEW = 12
        private const val MANY = 25
    }
}

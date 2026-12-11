package app.kinostash.android.data

/**
 * The one place that knows video resolutions: which ones exist, how release names spell them, what
 * to call them, and which is better. Everything that reads, sorts, filters, labels or picks by
 * quality goes through here, on the phone and the desktop alike: [StreamItem.quality], the stream
 * lists ([StreamPicker.LIST_ORDER]), "Play best" and downloads ([StreamPicker.pick]), the
 * "Preferred quality" setting ([QualityPref]), the player's source switcher and the downloads list.
 *
 * **Adding a resolution** is one new entry below, in its place in the order (best first). Parsing,
 * labels, sorting, the setting's choices, its fallback ladder and the settings search all follow
 * from it; VideoQualityTest checks they stay in step.
 *
 * Picture and sound details that aren't a resolution (HDR, Dolby Vision, codecs, Atmos…) are tags,
 * kept in one list too: see [StreamTags].
 *
 * A stream's quality travels as its [key] ("2160p", "1080p"…), the same string stored in saved
 * downloads and compared across the app; null when the stream doesn't say.
 */
enum class VideoQuality(
    /** The canonical form, as stored and compared: "2160p". Release names write it this way most often. */
    val key: String,
    /** What people see: "4K", "1080p". */
    val label: String,
    /** Other ways release names and addons write it, lower case: "4k", "uhd". */
    val aliases: List<String> = emptyList(),
) {
    // Best first: the order of these entries is the quality order everywhere.
    P2160("2160p", "4K", listOf("4k", "uhd")),
    P1440("1440p", "1440p", listOf("2k", "qhd")),
    P1080("1080p", "1080p", listOf("fhd")),
    P720("720p", "720p"),
    P480("480p", "480p");

    /** Its name in the quality setting: "4K (2160p)", or just "1080p" when the label is the key. */
    val settingLabel: String get() = if (label == key) label else "$label ($key)"

    companion object {
        /** The keys, best first: "2160p", "1440p", "1080p", "720p", "480p". */
        val KEYS: List<String> = entries.map { it.key }

        private val byToken: Map<String, VideoQuality> =
            entries.flatMap { q -> (listOf(q.key) + q.aliases).map { it to q } }.toMap()

        // A whole token, not part of a longer word or number ("x2160p", "Y2K"); unlike \b, "_" separates
        // words here, as it does in release names ("Movie_2160p_HDR").
        private fun tokens(words: Collection<String>) =
            Regex("""(?i)(?<![a-z0-9])(${words.joinToString("|") { Regex.escape(it) }})(?![a-z0-9])""")

        private val KEY_TOKEN = tokens(KEYS)
        private val ALIAS_TOKEN = tokens(entries.flatMap { it.aliases })

        /** Every way of writing a quality, as plain words, for search: "2160p 4k uhd 1440p 2k qhd…". */
        val SEARCH_WORDS: String = entries.flatMap { listOf(it.key) + it.aliases }.joinToString(" ")

        /** The quality a key or alias names, in any case ("1080P", "4K", "qhd"); null when it isn't one. */
        fun of(token: String?): VideoQuality? = token?.trim()?.lowercase()?.let(byToken::get)

        /**
         * The quality a stream's name, description or a download's subtitle mentions, or null. A pixel
         * height wins over an alias anywhere in the text, so "Film 2K Remaster 1080p" is 1080p and
         * "1080p UHD BluRay" (a 1080p encode of a UHD disc) stays 1080p.
         */
        fun parse(text: String?): VideoQuality? {
            if (text.isNullOrEmpty()) return null
            return (KEY_TOKEN.find(text) ?: ALIAS_TOKEN.find(text))?.let { of(it.value) }
        }

        /** "4K", "1440p", "1080p"… for a key or alias; null when it isn't a known quality. */
        fun label(token: String?): String? = of(token)?.label

        /** Where a quality sits, best first: 0 for 4K, 1 for 1440p…; unknown qualities after every known one. */
        fun rank(token: String?): Int = of(token)?.ordinal ?: entries.size

        /** Qualities (as keys) best first, unknown ones last. */
        val BEST_FIRST: Comparator<String?> = compareBy { rank(it) }
    }
}

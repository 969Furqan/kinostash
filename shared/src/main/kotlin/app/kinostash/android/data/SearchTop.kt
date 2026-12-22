package app.kinostash.android.data

/** Picks what to put first in search results: titles you already have, and the best match. */
object SearchTop {
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    private val MARKS = Regex("\\p{M}+")
    /** The apostrophe in "Ocean's" and "Don't", which people leave out when typing (the one in "L'Avventura" parts two words). */
    private val APOSTROPHE = Regex("(?<=\\p{L})['’`´](?=(?:s|t|d|m|re|ve|ll)(?![\\p{L}\\p{N}]))")

    fun norm(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(MARKS, "").lowercase().replace(APOSTROPHE, "").replace(NON_WORD, " ").trim()

    /** The words that count: "and" may as well be "&", or missing. */
    private fun words(s: String): List<String> {
        val all = norm(s).split(' ').filter { it.isNotEmpty() }
        return all.filter { it != "and" }.ifEmpty { all }
    }

    /** "Rocky II" and "Rocky 2", "Episode IV" and "Episode 4". */
    private val NUMERALS = listOf("ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x", "xi", "xii", "xiii").mapIndexed { i, n -> n to "${i + 2}" }.toMap()

    private fun key(words: List<String>) = words.joinToString(" ") { NUMERALS[it] ?: it }
    private fun key(s: String) = key(words(s))

    /** Two ways to write one name: case, accents, punctuation, numerals and "&" or "and" aside. */
    fun sameName(a: String, b: String): Boolean = key(a).let { it.isNotEmpty() && it == key(b) }

    private val YEARS = Regex("""((?:18|19|20)\d\d)(?:\s*([-–])\s*((?:19|20)\d\d)?)?""")

    /** Whether a title listed with these years ("2021", "2008–2013", "2022–") came out in [year], or ran then. */
    fun from(year: Int, releaseInfo: String?): Boolean {
        val m = YEARS.find(releaseInfo.orEmpty()) ?: return false
        val start = m.groupValues[1].toInt()
        val end = if (m.groupValues[2].isEmpty()) start else m.groupValues[3].toIntOrNull() ?: Int.MAX_VALUE
        return year in start..end
    }

    /** A search that ends in a year ("dune 2021"), without it, and the year. */
    private fun dated(words: List<String>): Pair<List<String>, Int>? {
        val year = words.lastOrNull()?.takeIf { it.length == 4 }?.toIntOrNull()?.takeIf { it in 1880..2100 } ?: return null
        return words.dropLast(1).takeIf { it.isNotEmpty() }?.let { it to year }
    }

    /** Recent searches that continue what's typed (word starts, accents ignored), newest first, at most [max]. */
    fun recentMatches(query: String, recent: List<String>, max: Int = 5): List<String> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        return recent.filter { r ->
            val n = norm(r)
            n != q && (n.startsWith(q) || n.split(' ').any { it.startsWith(q) })
        }.distinctBy { norm(it) }.take(max)
    }

    /** Library titles whose name holds every word of [query] (as word starts; a year typed after them aside), newest first. */
    fun libraryMatches(query: String, items: List<LibraryItem>, accepts: (LibraryItem) -> Boolean = { true }): List<LibraryItem> {
        val q = words(query)
        if (q.isEmpty()) return emptyList()
        fun holding(all: List<String>) = items.filter { item ->
            val w = norm(item.name.replace("&", " and ")).split(' ') // "deadpool an…" is on its way to "and"
            accepts(item) && all.all { qw -> w.any { it.startsWith(qw) } }
        }.sortedByDescending { it.addedAt }
        return holding(q).ifEmpty { dated(q)?.let { holding(it.first) }.orEmpty() }
    }

    /** A title close to what's searched for: how close (2: that name, 1: starts with it), and how high its catalog put it. */
    private class Hit(val item: MetaPreview, val score: Int) {
        var place = Int.MAX_VALUE
        var catalogs = 0
    }

    private val LIKELIEST = compareByDescending<Hit> { it.score }.thenBy { it.place }.thenByDescending { it.catalogs }
        .thenByDescending { it.item.imdbRating?.toDoubleOrNull() ?: 0.0 }

    /**
     * What the search may have meant, likeliest first: the closest film, the closest series, or both.
     * A name equal to the query (ignoring case, accents and punctuation), or to its words before a year
     * the title is from ("dune 2021"), beats one that starts with it; then it's the one its catalog put
     * higher, the one more catalogs returned, the higher rating.
     * Both are given only when neither is clearly closer (Fargo, Death Note): see [settle]. Empty
     * when nothing matches that closely.
     */
    fun candidates(query: String, sections: List<AddonRepository.SearchSection>): List<MetaPreview> {
        if (norm(query).length < 2) return emptyList()
        val q = key(query)
        val byYear = dated(words(query))?.let { (words, year) -> key(words) to year }
        val hits = LinkedHashMap<String, Hit>()
        for (s in sections) s.items.forEachIndexed { i, m ->
            val n = key(m.name)
            val dated = byYear?.first?.takeIf { from(byYear.second, m.releaseInfo) }
            val score = if (n == q || n == dated) 2 else if (n.startsWith("$q ") || (dated != null && n.startsWith("$dated "))) 1 else return@forEachIndexed
            hits.getOrPut(m.id) { Hit(m, score) }.let { it.place = minOf(it.place, i); it.catalogs++ }
        }
        val (films, series) = hits.values.partition { it.item.type == "movie" }
        val best = listOfNotNull(series.minWithOrNull(LIKELIEST), films.minWithOrNull(LIKELIEST)).sortedWith(LIKELIEST)
        return if (best.size == 2 && (best[0].score != best[1].score || best[1].place - best[0].place > 1)) listOf(best[0].item) else best.map { it.item }
    }

    /** Of [candidates], the one to put first: the one more people watch, else the likelier one. */
    fun settle(candidates: List<MetaPreview>, popularity: (MetaPreview) -> Double): MetaPreview? = candidates.maxByOrNull(popularity)
}

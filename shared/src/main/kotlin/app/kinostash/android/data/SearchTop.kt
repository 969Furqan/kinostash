package app.kinostash.android.data

/** Picks what to put first in search results: titles you already have, and the best match. */
object SearchTop {
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    private val MARKS = Regex("\\p{M}+")

    fun norm(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(MARKS, "").lowercase().replace(NON_WORD, " ").trim()

    private fun words(s: String) = norm(s).split(' ').filter { it.isNotEmpty() }

    /** Recent searches that continue what's typed (word starts, accents ignored), newest first, at most [max]. */
    fun recentMatches(query: String, recent: List<String>, max: Int = 5): List<String> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        return recent.filter { r ->
            val n = norm(r)
            n != q && (n.startsWith(q) || n.split(' ').any { it.startsWith(q) })
        }.distinctBy { norm(it) }.take(max)
    }

    /** Library titles whose name holds every word of [query] (as word starts), newest first. */
    fun libraryMatches(query: String, items: List<LibraryItem>, accepts: (LibraryItem) -> Boolean = { true }): List<LibraryItem> {
        val q = words(query)
        if (q.isEmpty()) return emptyList()
        return items.filter { item ->
            val w = words(item.name)
            accepts(item) && q.all { qw -> w.any { it.startsWith(qw) } }
        }.sortedByDescending { it.addedAt }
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
     * A name equal to the query (ignoring case, accents and punctuation) beats one that starts with
     * it; then it's the one its catalog put higher, the one more catalogs returned, the higher rating.
     * Both are given only when neither is clearly closer (Fargo, Death Note): see [settle]. Empty
     * when nothing matches that closely.
     */
    fun candidates(query: String, sections: List<AddonRepository.SearchSection>): List<MetaPreview> {
        val q = norm(query)
        if (q.length < 2) return emptyList()
        val hits = LinkedHashMap<String, Hit>()
        for (s in sections) s.items.forEachIndexed { i, m ->
            val n = norm(m.name)
            val score = if (n == q) 2 else if (n.startsWith("$q ")) 1 else return@forEachIndexed
            hits.getOrPut(m.id) { Hit(m, score) }.let { it.place = minOf(it.place, i); it.catalogs++ }
        }
        val (films, series) = hits.values.partition { it.item.type == "movie" }
        val best = listOfNotNull(series.minWithOrNull(LIKELIEST), films.minWithOrNull(LIKELIEST)).sortedWith(LIKELIEST)
        return if (best.size == 2 && (best[0].score != best[1].score || best[1].place - best[0].place > 1)) listOf(best[0].item) else best.map { it.item }
    }

    /** Of [candidates], the one to put first: the one more people watch, else the likelier one. */
    fun settle(candidates: List<MetaPreview>, popularity: (MetaPreview) -> Double): MetaPreview? = candidates.maxByOrNull(popularity)
}

package app.kinostash.android.data

/** Picks what to put first in search results: titles you already have, and the best match. */
object SearchTop {
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    fun norm(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase().replace(NON_WORD, " ").trim()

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

    /**
     * The title the search most likely meant: one whose name equals the query (ignoring case,
     * accents and punctuation), else starts with it. Ties go to the title more catalogs returned,
     * then the higher rating. Null when nothing matches that closely.
     */
    fun pick(query: String, sections: List<AddonRepository.SearchSection>): MetaPreview? {
        val q = norm(query)
        if (q.length < 2) return null
        val all = sections.flatMap { it.items }
        val seen = all.groupingBy { it.id }.eachCount()
        fun score(m: MetaPreview): Int {
            val n = norm(m.name)
            return when {
                n == q -> 2
                n.startsWith("$q ") -> 1
                else -> 0
            }
        }
        return all.distinctBy { it.id }
            .filter { score(it) > 0 }
            .sortedWith(
                compareByDescending<MetaPreview> { score(it) }
                    .thenByDescending { seen[it.id] ?: 0 }
                    .thenByDescending { it.imdbRating?.toDoubleOrNull() ?: 0.0 }
            )
            .firstOrNull()
    }
}

package app.kinostash.android.data

/**
 * Search results from many catalogs repeat a lot: an addon with several catalogs of one type
 * ("Trending", "Popular", "Top rated") usually answers a search the same way for each, and other
 * addons often list the same titles. Each title is shown once, in the first section that has it;
 * a section left with nothing new is dropped, and an addon's only section for a type is named for
 * the type and addon ("Movies · Cinemeta") rather than one of its catalogs.
 *
 * A repeat is the same id, or the same kind, name and year under another kind of id (Kitsu's entry
 * for a series IMDb lists too). Two ids of one kind are two titles, however alike: One Piece is a
 * 1999 series and an unrelated film of that year, and 2020 had two films called Alone.
 */
object SearchDedupe {
    private val IMDB = Regex("tt\\d+")

    /** Whose id it is: "tt" (IMDb), "kitsu", "tmdb"… */
    private fun scheme(id: String) = if (IMDB.matches(id)) "tt" else id.substringBefore(':')

    /** Kind, name and year, which tell a title under another kind of id; null when that's not enough to go by. */
    private fun title(m: MetaPreview): String? {
        val year = m.releaseInfo?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) } ?: return null
        val name = m.name.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { return null }
        return "${if (m.type == "movie") "movie" else "series"}|$name|$year"
    }

    /** The addon and type a section's key starts with ("url|type|catalogId"). */
    private fun group(s: AddonRepository.SearchSection) = s.key.substringBeforeLast('|')

    fun apply(sections: List<AddonRepository.SearchSection>): List<AddonRepository.SearchSection> {
        val ids = HashSet<String>()
        // What the sections so far listed: title -> how many entries each kind of id had for it.
        val listed = HashMap<String, HashMap<String, Int>>()
        val out = ArrayList<AddonRepository.SearchSection>()
        for (s in sections) {
            val here = HashMap<String, Int>()
            val fresh = s.items.filter { m ->
                if (m.id in ids) return@filter false
                val t = title(m) ?: return@filter true
                val scheme = scheme(m.id)
                // One for one: a second entry of that name and year here is a second title, unless there were two before.
                val n = (listed[t]?.get(scheme) ?: 0) + (here["$t|$scheme"] ?: 0)
                here["$t|$scheme"] = (here["$t|$scheme"] ?: 0) + 1
                listed[t].orEmpty().none { (other, count) -> other != scheme && count > n }
            }
            s.items.forEach { m -> if (ids.add(m.id)) title(m)?.let { t -> listed.getOrPut(t) { HashMap() }.let { it[scheme(m.id)] = (it[scheme(m.id)] ?: 0) + 1 } } }
            if (fresh.isEmpty()) continue
            out += s.copy(items = fresh)
        }
        return out.map { s ->
            // The only section left for an addon and type ("Popular · Movies · Cinemeta", or Nami's
            // three anime catalogs folded into one) is named for the two: "Movies · Cinemeta".
            if (out.count { group(it) == group(s) } == 1 && s.title.count { it == '·' } >= 2) s.copy(title = s.title.substringAfter(" · "))
            else s
        }
    }
}

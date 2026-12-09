package app.kinostash.android.data

/**
 * Search results from many catalogs repeat a lot: an addon with several catalogs of one type
 * ("Trending", "Popular", "Top rated") usually answers a search the same way for each, and other
 * addons often list the same titles. Each title is shown once, in the first section that has it;
 * a section left with nothing new is dropped, and an addon's only section for a type is named for
 * the type and addon ("Movies · Cinemeta") rather than one of its catalogs.
 */
object SearchDedupe {
    /** Same title across addons and id schemes: by id, and by name plus year. */
    private fun keys(m: MetaPreview): List<String> {
        val year = m.releaseInfo?.take(4)?.takeIf { it.all(Char::isDigit) }
        val name = m.name.lowercase().filter { it.isLetterOrDigit() }
        return listOfNotNull(m.id, if (year != null && name.isNotEmpty()) "$name|$year" else null)
    }

    /** The addon and type a section's key starts with ("url|type|catalogId"). */
    private fun group(s: AddonRepository.SearchSection) = s.key.substringBeforeLast('|')

    fun apply(sections: List<AddonRepository.SearchSection>): List<AddonRepository.SearchSection> {
        val seen = HashSet<String>()
        val out = ArrayList<AddonRepository.SearchSection>()
        for (s in sections) {
            val fresh = s.items.filter { m -> keys(m).none { it in seen } }
            s.items.forEach { m -> seen += keys(m) }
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

package app.kinostash.android.data

/**
 * "Surprise me" for a catalog: a random title from what's loaded, leaving out watched movies, the
 * last pick, and (when there are enough others) poorly rated ones.
 */
object CatalogPick {
    const val GOOD = 6.5

    fun pick(items: List<MetaPreview>, watchedIds: Set<String>, last: String?, random: kotlin.random.Random = kotlin.random.Random): MetaPreview? {
        val fresh = items.filter { !(it.type == "movie" && it.id in watchedIds) && it.id != last }
        val good = fresh.filter { (it.imdbRating?.toDoubleOrNull() ?: 0.0) >= GOOD }
        val pool = if (good.size >= 5) good else fresh
        return pool.randomOrNull(random)
    }
}

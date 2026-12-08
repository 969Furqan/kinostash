package app.kinostash.android.data

/**
 * Lazy-list keys must be unique; a stream's own key can repeat (two addons, same file) or be empty.
 * The first copy keeps its key, later ones get "#2", "#3"…, so rows keep their identity as the list re-sorts.
 */
object UniqueKeys {
    fun <T> of(items: List<T>, keyOf: (T) -> String): List<String> {
        val seen = HashMap<String, Int>()
        return items.map { item ->
            val k = keyOf(item)
            val n = (seen[k] ?: 0) + 1
            seen[k] = n
            if (n == 1) k else "$k#$n"
        }
    }
}

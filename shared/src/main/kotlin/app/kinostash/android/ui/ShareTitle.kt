package app.kinostash.android.ui

/** What to send when sharing a title: its name and year, and a public page for it when there is one. */
object ShareTitle {
    fun link(id: String): String? = when {
        id.startsWith("tt") -> "https://www.imdb.com/title/${id.substringBefore(':')}/"
        id.startsWith("kitsu:") -> "https://kitsu.app/anime/${id.removePrefix("kitsu:").substringBefore(':')}"
        else -> null
    } ?: app.kinostash.android.Core.links.shareable(id)

    fun text(name: String, year: String?, id: String): String =
        listOfNotNull(name + (year?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""), link(id)).joinToString("\n")
}

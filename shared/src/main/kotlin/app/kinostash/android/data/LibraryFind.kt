package app.kinostash.android.data

import java.text.Normalizer

/**
 * "Find in your library": every word you type has to start a word of the title, ignoring case,
 * accents and punctuation ("amelie" finds "Amélie", "spider verse" finds "Spider-Man: Across the
 * Spider-Verse", "bb" doesn't find "Lobby"). A word also matches inside a title word
 * from 3 letters on ("verse" in "Spiderverse").
 */
object LibraryFind {
    private val MARKS = Regex("\\p{M}+")
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

    fun words(s: String): List<String> =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase().split(SPLIT).filter { it.isNotEmpty() }

    fun matches(title: String, query: String): Boolean {
        val q = words(query)
        if (q.isEmpty()) return true
        val t = words(title)
        return q.all { w -> t.any { it.startsWith(w) || (w.length >= 3 && w in it) } }
    }

    fun <T> filter(list: List<T>, query: String, name: (T) -> String): List<T> =
        if (words(query).isEmpty()) list else list.filter { matches(name(it), query) }
}

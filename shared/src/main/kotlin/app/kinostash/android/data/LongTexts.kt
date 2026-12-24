package app.kinostash.android.data

import java.util.regex.Matcher

/*
 * Kotlin's findAll, and replace with a function, make a new matcher for every hit, and on Android each new matcher copies the
 * whole text first. In a line nobody notices; in a text of some megabytes with thousands of hits it keeps a phone busy for
 * minutes. These go through it with a single one.
 */

/** What each hit in [text] is made into by [to], in their order. */
internal fun <T> Regex.inLong(text: String, to: (Matcher) -> T): Sequence<T> = sequence {
    val m = toPattern().matcher(text)
    while (m.find()) yield(to(m))
}

/** [text] with each hit replaced by what [to] makes of it. */
internal fun Regex.rewrite(text: String, to: (Matcher) -> String): String {
    val m = toPattern().matcher(text)
    if (!m.find()) return text
    val out = StringBuilder(text.length + text.length / 8)
    var at = 0
    do { out.append(text, at, m.start()).append(to(m)); at = m.end() } while (m.find())
    return out.append(text, at, text.length).toString()
}

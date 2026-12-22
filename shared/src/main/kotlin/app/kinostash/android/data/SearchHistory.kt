package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.io.File

/** Recent searches (stored on the phone only). */
class SearchHistory(platform: Platform, private val now: () -> Long = System::currentTimeMillis) {
    private val file = File(platform.profileDir, "search_history.json")
    private val _items = MutableStateFlow(runCatching {
        val a = JSONArray(file.readText()); (0 until a.length()).mapNotNull { a.opt(it) as? String }
    }.getOrDefault(emptyList()))
    val items: StateFlow<List<String>> = _items

    /** The last search kept while it was still being typed, and when: the letters that follow replace it. */
    private var typing: String? = null
    private var typingAt = 0L

    /** Remember a search that was asked for: Enter, or a tap on a recent one. */
    @Synchronized fun add(query: String) {
        val q = query.trim()
        if (q.length < 2 || TitleLinks.inSearch(q) != null) return // a pasted link isn't a search to come back to: its title is
        val half = halfTyped()?.takeIf { SearchTop.norm(q).startsWith(SearchTop.norm(it)) }
        typing = null
        commit((listOf(q) + _items.value.filterNot { it.equals(q, ignoreCase = true) || it == half }).take(50))
    }

    /**
     * Remember what's typed after a pause to look at the results. Typing on makes it one search, not
     * several ("bre", "breaking", "breaking bad"), and so does deleting a few letters again.
     */
    @Synchronized fun addTyped(query: String) {
        val q = query.trim()
        if (q.length < 2 || TitleLinks.inSearch(q) != null) return
        val before = halfTyped()
        if (before != null && before.length > q.length && before.startsWith(q, ignoreCase = true)) { typingAt = now(); return }
        // Searched for earlier as well: that one stays when more is typed.
        val known = _items.value.any { it.equals(q, ignoreCase = true) }
        add(q)
        typing = if (known) null else q
        typingAt = now()
    }

    /** A result was opened: remember what it's called when that's what was being typed ("breaki" → "Breaking Bad"), or when it was found by a link. */
    @Synchronized fun addOpened(query: String, title: String) =
        add(if (TitleLinks.inSearch(query) != null || SearchTop.norm(query).let { it.isNotEmpty() && SearchTop.norm(title).startsWith(it) }) title else query)

    private fun halfTyped() = typing?.takeIf { now() - typingAt in 0..TYPING_MS }

    @Synchronized fun remove(query: String) = commit(_items.value - query)
    @Synchronized fun clear() = commit(emptyList())

    private fun commit(list: List<String>) {
        _items.value = list
        runCatching { file.writeAtomic(JSONArray(list).toString()) }
    }

    private companion object {
        /** Letters typed within this long of each other are one search (typing with a remote is slow). */
        const val TYPING_MS = 90_000L
    }
}

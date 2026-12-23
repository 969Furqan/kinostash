package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class LibraryItem(val id: String, val type: String, val name: String, val poster: String?, val addedAt: Long)

/** Your saved movies and series (stored on the phone; can be imported from a Stremio account). */
class Library(platform: Platform) {
    /** Called after a title is added (true) or removed (false) by the user, e.g. to sync with Stremio. */
    var onChange: ((LibraryItem, Boolean) -> Unit)? = null

    private val file = SavedFile(File(platform.profileDir, "library.json"))
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<LibraryItem>> = _items

    private fun load(): List<LibraryItem> = file.load { text ->
        SavedFile.list(text) { arr, i ->
            val o = arr.getJSONObject(i)
            LibraryItem(o.getString("id"), o.getString("type"), o.getString("name"), o.optStr("poster"), o.optLong("addedAt"))
        }
    }.orEmpty()

    fun contains(id: String) = _items.value.any { it.id == id }

    // --- Categories (your own lists, e.g. "Anime", "Watch later") ---------------------------
    private val catFile = SavedFile(File(platform.profileDir, "library_categories.json"))
    private val _categories = MutableStateFlow(loadCategories())
    /** Category name -> ids of titles in it, in creation order. */
    val categories: StateFlow<Map<String, Set<String>>> = _categories

    private fun loadCategories(): Map<String, Set<String>> = catFile.load { text ->
        SavedFile.map(text) { o, k -> o.getJSONArray(k).let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String }.toSet() } }
    }.orEmpty()

    private fun saveCategories(map: Map<String, Set<String>>) {
        _categories.value = map
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, JSONArray(v.toList())) }
        catFile.save(o.toString())
    }

    @Synchronized fun createCategory(name: String) {
        val n = name.trim()
        if (n.isNotEmpty() && n !in _categories.value) saveCategories(_categories.value + (n to emptySet()))
    }
    @Synchronized fun deleteCategory(name: String) = saveCategories(_categories.value - name)
    @Synchronized fun renameCategory(old: String, new: String) {
        val n = new.trim()
        val ids = _categories.value[old] ?: return
        if (n.isEmpty() || n in _categories.value) return
        saveCategories(_categories.value.toList().map { (k, v) -> if (k == old) n to ids else k to v }.toMap())
    }
    /** Put [item] in exactly these categories (adds it to the library too). */
    @Synchronized fun setCategories(item: LibraryItem, names: Set<String>) {
        add(item)
        saveCategories(_categories.value.mapValues { (k, v) -> if (k in names) v + item.id else v - item.id })
    }
    fun categoriesOf(id: String): Set<String> = _categories.value.filterValues { id in it }.keys

    @Synchronized
    fun add(item: LibraryItem) {
        if (contains(item.id)) return
        commit(listOf(item) + _items.value)
        onChange?.invoke(item, true)
        if (item.type == "series") newShow()
    }

    /** From now on there can be new episodes to tell you about. */
    private fun newShow() { runCatching { app.kinostash.android.Core.run { if (settings.episodeNotifications) platform.askToNotify("episodes") } } }

    @Synchronized
    fun remove(id: String) {
        val removed = _items.value.find { it.id == id }
        commit(_items.value.filterNot { it.id == id })
        removed?.let { onChange?.invoke(it, false) }
        if (_categories.value.values.any { id in it }) saveCategories(_categories.value.mapValues { it.value - id })
    }

    /** Undo a [remove]: back in its place (by date added) and in its categories. */
    @Synchronized
    fun restore(item: LibraryItem, categories: Set<String>) {
        if (!contains(item.id)) {
            commit((_items.value + item).sortedByDescending { it.addedAt })
            onChange?.invoke(item, true)
        }
        if (categories.isNotEmpty()) saveCategories(_categories.value.mapValues { (k, v) -> if (k in categories) v + item.id else v })
    }

    /** Merge items (e.g. from a Stremio account), keeping what's already here. */
    @Synchronized
    fun merge(items: List<LibraryItem>): Int {
        val have = _items.value.map { it.id }.toSet()
        val new = items.filter { it.id !in have }
        if (new.isNotEmpty()) { commit(_items.value + new); if (new.any { it.type == "series" }) newShow() }
        return new.size
    }

    /** Apply your Stremio library: add its titles and drop the ones removed there (no push back). */
    @Synchronized
    fun applyRemote(items: List<LibraryItem>, removedIds: Set<String>): Int {
        val added = merge(items)
        if (removedIds.isNotEmpty() && _items.value.any { it.id in removedIds }) commit(_items.value.filterNot { it.id in removedIds })
        return added
    }

    private fun commit(list: List<LibraryItem>) {
        _items.value = list
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("type", it.type).put("name", it.name).put("poster", it.poster).put("addedAt", it.addedAt)) }
        file.save(arr.toString())
    }
}

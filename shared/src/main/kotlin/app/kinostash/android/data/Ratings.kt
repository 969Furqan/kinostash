package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Your own ratings, out of 10 like IMDb (the stars show half of it: 7 is three and a half stars).
 * Kept on this device, in backups, and in list exports ("Your Rating"), and read from IMDb exports.
 */
class Ratings(platform: Platform) {
    private val file = File(platform.profileDir, FILE)
    private val _all = MutableStateFlow(load())
    /** Title id -> rating 1..10. */
    val all: StateFlow<Map<String, Int>> = _all

    private fun load(): Map<String, Int> = runCatching {
        val o = JSONObject(file.readText())
        o.keys().asSequence().mapNotNull { k -> o.optInt(k).takeIf { it in 1..10 }?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    operator fun get(id: String): Int? = _all.value[id]

    /** Rate [id] 1..10, or clear it with null (or 0). */
    @Synchronized fun set(id: String, rating: Int?) {
        val r = rating?.takeIf { it in 1..10 }
        if (_all.value[id] == r) return
        commit(if (r == null) _all.value - id else _all.value + (id to r))
    }

    /** Add ratings from an import, keeping ones you've already given here. Returns how many were new. */
    @Synchronized fun merge(ratings: Map<String, Int>): Int {
        val new = ratings.filter { (k, v) -> v in 1..10 && k !in _all.value }
        if (new.isNotEmpty()) commit(_all.value + new)
        return new.size
    }

    private fun commit(map: Map<String, Int>) {
        _all.value = map
        runCatching { file.writeAtomic(JSONObject(map as Map<*, *>).toString()) }
    }

    companion object {
        const val FILE = "ratings.json"
        /** Stars (0.5 steps) for a rating out of 10. */
        fun stars(rating: Int): Float = rating / 2f
        /** "★ 3.5" style label, or null when unrated. */
        fun label(rating: Int?): String? = rating?.let { r -> "★ " + if (r % 2 == 0) "${r / 2}" else "${r / 2}.5" }
    }
}

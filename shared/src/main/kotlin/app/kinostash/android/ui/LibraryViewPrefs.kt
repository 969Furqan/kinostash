package app.kinostash.android.ui

import app.kinostash.android.Core

/** How you last left the Library (filter, sort), so it opens the same way after a restart. */
object LibraryViewPrefs {
    private val prefs by lazy { Core.platform.prefs("library_view") }

    fun string(key: String): String? = prefs.getString(key, null)
    fun int(key: String, def: Int = 0): Int = prefs.getInt(key, def)

    fun set(key: String, value: String?) {
        if (value == null) prefs.edit().remove(key).apply() else prefs.edit().putString(key, value).apply()
    }
    fun set(key: String, value: Int) = prefs.edit().putInt(key, value).apply()

    /** [saved] if it's still one of [valid], else null (e.g. a category that was deleted since). */
    fun <T> stillValid(saved: T?, valid: Collection<T>): T? = saved?.takeIf { it in valid }
}

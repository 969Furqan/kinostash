package app.kinostash.android.downloads

import app.kinostash.android.Core
import java.io.File

/**
 * Folders of downloads that are deleted, or moved somewhere else, but couldn't go yet: their card is out, or a player has the
 * film open (Windows doesn't delete it then). They're tried again until they're gone.
 */
internal object Leftovers {
    private const val KEY = "leftovers"
    /** (Not the downloads' own settings: those go along with a backup, to other devices.) */
    private val prefs get() = Core.platform.prefs("places")
    private val known: Set<String> get() = prefs.getStringSet(KEY, null).orEmpty()

    /** Deletes [dir] now, or as soon as it can go. */
    @Synchronized fun remove(dir: File) {
        val gone = Core.platform.isThere(dir) && (dir.deleteRecursively() || !dir.exists())
        val now = if (gone) known - dir.path else known + dir.path
        if (now != known) prefs.edit().putStringSet(KEY, now).apply()
    }

    /** [dir] is in use again. */
    @Synchronized fun keep(dir: File) { if (dir.path in known) prefs.edit().putStringSet(KEY, known - dir.path).apply() }

    @Synchronized fun tidy() {
        if (known.isEmpty()) return
        val used = OfflineDownloads.store.items.value.mapTo(HashSet()) { OfflineDownloads.itemDir(it.id).path }
        known.forEach { if (it in used) keep(File(it)) else remove(File(it)) }
    }
}

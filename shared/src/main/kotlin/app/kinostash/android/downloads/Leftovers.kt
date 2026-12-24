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

    /** [dir] is about to go. If that's cut short, it's done the next time. */
    @Synchronized fun expect(dir: File) { if (dir.path !in known) prefs.edit().putStringSet(KEY, known + dir.path).apply() }

    /** [dir] is in use again. */
    @Synchronized fun keep(dir: File) { if (dir.path in known) prefs.edit().putStringSet(KEY, known - dir.path).apply() }

    /**
     * Folders of downloads that aren't in the list any more. Up to 1.21.0, deleting one left it behind when the folder for new ones
     * had been changed since. (Not deleted without asking: the list may be what's lost.)
     */
    fun strays(): List<File> {
        val items = OfflineDownloads.store.items.value; val ids = items.mapTo(HashSet()) { it.id }; val going = known
        val folders = (Core.platform.downloadPlaces().map { it.dir } + items.mapNotNull { d -> d.folder?.let(::File) }).distinct()
        // (One can be on its way out at this very moment.)
        fun File.hasFiles() = runCatching { walkTopDown().any { it.isFile } }.getOrDefault(false)
        return folders.flatMap { at -> at.listFiles { f -> ID.matches(f.name) && f.name !in ids && f.path !in going && f.hasFiles() }.orEmpty().toList() }
    }
    /** What [OfflineDownloads.enqueue] calls them. */
    private val ID = Regex("[0-9a-f]{8}-[0-9a-f]{3}")

    @Synchronized fun tidy() {
        if (known.isEmpty()) return
        val used = OfflineDownloads.store.items.value.mapTo(HashSet()) { OfflineDownloads.itemDir(it.id).path }
        known.forEach { if (it in used) keep(File(it)) else remove(File(it)) }
    }
}

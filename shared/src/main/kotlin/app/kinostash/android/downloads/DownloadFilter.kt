package app.kinostash.android.downloads

/** Filters for the downloads list; a title matches when any of its downloads does. */
enum class DownloadFilter(val label: String) {
    ALL("All"), ACTIVE("Downloading"), READY("Ready"), PROBLEMS("Paused or failed");

    fun matches(items: List<DownloadItem>): Boolean = when (this) {
        ALL -> true
        ACTIVE -> items.any { it.status.isActive }
        READY -> items.any { it.status == DownloadStatus.COMPLETED }
        PROBLEMS -> items.any { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
    }

    companion object {
        /** Chips worth showing for these titles (each with how many titles match); empty when filtering wouldn't help. */
        fun available(groups: List<List<DownloadItem>>): List<Pair<DownloadFilter, Int>> {
            if (groups.size < 4) return emptyList()
            val counts = entries.map { f -> f to groups.count { f.matches(it) } }
            // Only useful when some filter actually narrows the list.
            return if (counts.drop(1).any { (_, n) -> n in 1 until groups.size }) counts.filter { (f, n) -> f == ALL || n > 0 } else emptyList()
        }
    }
}

/** Orders for the downloads list (one entry per title). */
enum class DownloadSort(val label: String) {
    SMART("Downloading first"), NEWEST("Newest"), NAME("A–Z"), SIZE("Largest");

    fun sort(groups: List<List<DownloadItem>>): List<List<DownloadItem>> = when (this) {
        // In sections: downloading now, ready to watch, not finished, failed; newest first within each.
        SMART -> groups.sortedWith(
            compareBy<List<DownloadItem>>(
                { g -> section(g).ordinal },
                { g -> -g.maxOf { it.addedAt } },
            ),
        )
        NEWEST -> groups.sortedByDescending { g -> g.maxOf { it.addedAt } }
        NAME -> groups.sortedBy { g -> g.first().groupName.lowercase().removePrefix("the ") }
        SIZE -> groups.sortedByDescending { g -> g.sumOf { maxOf(it.bytesTotal, it.bytesDone) } }
    }

    /** The headings the "Downloading first" order splits the list into. */
    enum class Section(val label: String) { DOWNLOADING("Downloading"), READY("Ready to watch"), UNFINISHED("Not finished"), FAILED("Failed") }

    companion object {
        /** Which section a title goes in. */
        fun section(g: List<DownloadItem>): Section = when {
            g.any { it.status.isActive } -> Section.DOWNLOADING
            g.all { it.status == DownloadStatus.COMPLETED } -> Section.READY
            g.all { it.status == DownloadStatus.FAILED } -> Section.FAILED
            else -> Section.UNFINISHED
        }

        private val prefs by lazy { app.kinostash.android.Core.platform.prefs("downloads_view") }
        /** The order you picked last time. */
        var saved: DownloadSort
            get() = entries.find { it.name == prefs.getString("sort", null) } ?: SMART
            set(v) { prefs.edit().putString("sort", v.name).apply() }
    }
}

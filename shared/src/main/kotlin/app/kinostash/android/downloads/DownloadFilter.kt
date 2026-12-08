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
        // What's downloading now first, then newest; titles where everything failed last.
        SMART -> groups.sortedWith(
            compareBy<List<DownloadItem>>(
                { g -> if (g.any { it.status.isActive }) 0 else if (g.all { it.status == DownloadStatus.FAILED }) 2 else 1 },
                { g -> -g.maxOf { it.addedAt } },
            ),
        )
        NEWEST -> groups.sortedByDescending { g -> g.maxOf { it.addedAt } }
        NAME -> groups.sortedBy { g -> g.first().groupName.lowercase().removePrefix("the ") }
        SIZE -> groups.sortedByDescending { g -> g.sumOf { maxOf(it.bytesTotal, it.bytesDone) } }
    }

    companion object {
        private val prefs by lazy { app.kinostash.android.Core.platform.prefs("downloads_view") }
        /** The order you picked last time. */
        var saved: DownloadSort
            get() = entries.find { it.name == prefs.getString("sort", null) } ?: SMART
            set(v) { prefs.edit().putString("sort", v.name).apply() }
    }
}

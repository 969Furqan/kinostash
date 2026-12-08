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

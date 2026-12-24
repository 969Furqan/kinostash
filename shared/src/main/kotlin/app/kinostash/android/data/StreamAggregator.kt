package app.kinostash.android.data

/**
 * Turns every addon's streams into one list, the way an aggregator addon (AIOStreams) does, but
 * inside Kinostash with no setup:
 * - the same torrent from several addons becomes one entry, credited to all of them, with all
 *   their trackers (more trackers, more peers, faster start);
 * - camera recordings and telesyncs are dropped (optional);
 * - sorted by quality, then most seeders; direct links stay where their quality puts them. Copies
 *   from links you opened yourself come first, ones this device can't show last.
 */
object StreamAggregator {
    private val JUNK = Regex("""(?i)(?<![a-z])(cam|camrip|hdcam|ts|hdts|telesync|tc|telecine|hdtc|scr|screener|dvdscr)(?![a-z])""")

    // Bonus material and samples, not the film itself.
    private val EXTRAS = Regex("""(?i)(?<![a-z])(featurettes?|sample|bonus disc|special features)(?![a-z])""")

    /** A cam/telesync/screener release, or extras/samples, judged by its name and file name. */
    fun isJunk(s: StreamItem): Boolean {
        // Release names start with the film's own title, which can be a tag word ("Cam" (2018),
        // "Sample"): only what follows the year counts, when there is one.
        val text = listOfNotNull(s.filename, s.description.lineSequence().firstOrNull(), s.name).joinToString(" ") { part ->
            val words = part.replace('.', ' ').replace('_', ' ').replace('-', ' ')
            YEAR.find(words)?.let { words.substring(it.range.last + 1) } ?: words
        }
        return JUNK.containsMatchIn(text) || EXTRAS.containsMatchIn(text)
    }

    private val YEAR = Regex("""(?<![0-9a-z])(19|20)\d\d(?![0-9a-z])""", RegexOption.IGNORE_CASE)

    fun aggregate(streams: List<StreamItem>, hideJunk: Boolean = true): List<StreamItem> {
        val merged = ArrayList<StreamItem>()
        // Torrents: one entry per (infoHash, file). A stream without a file index is the same file
        // as the one other addons name, when they all name the same one.
        streams.filter { it.infoHash != null }.groupBy { it.infoHash }.values.forEach { same ->
            val idxs = same.mapNotNull { it.fileIdx }.distinct()
            val byFile = same.groupBy { it.fileIdx ?: idxs.singleOrNull() }
            byFile.forEach { (idx, copies) -> merged += mergeCopies(copies, idx) }
        }
        streams.filter { it.infoHash == null && it.url != null }.groupBy { it.url }.values.forEach { merged += mergeCopies(it, it.first().fileIdx) }
        val (own, others) = merged.partition { it.own }
        // Yours in the order they came in (the link opened last first).
        return own.sortedBy { o -> streams.indexOfFirst { it.infoHash == o.infoHash && (o.infoHash != null || it.url == o.url) } } +
            others.filter { !hideJunk || !isJunk(it) }.sortedWith(compareBy<StreamItem> { if (DeviceFormats.shows(it)) 0 else 1 }.then(StreamPicker.LIST_ORDER))
    }

    private fun mergeCopies(copies: List<StreamItem>, fileIdx: Int?): StreamItem {
        if (copies.size == 1) return copies[0].let { if (it.fileIdx == fileIdx) it else it.copy(fileIdx = fileIdx) }
        // The copy with the most seeders and a file name tells the most; credit every addon.
        val best = copies.maxWith(compareBy<StreamItem>({ it.seeders ?: -1 }, { if (it.filename != null) 1 else 0 }))
        return best.copy(
            addonName = copies.map { it.addonName }.distinct().sortedByDescending { it == OwnLinks.NAME }.joinToString(" + "),
            fileIdx = fileIdx,
            trackers = copies.flatMap { it.trackers }.distinct(),
            filename = best.filename ?: copies.firstNotNullOfOrNull { it.filename },
            groups = copies.flatMap { it.groups }.distinct(),
            videoSize = best.videoSize ?: copies.firstNotNullOfOrNull { it.videoSize },
            headers = best.headers.ifEmpty { copies.firstOrNull { it.headers.isNotEmpty() }?.headers.orEmpty() },
            subtitles = copies.flatMap { it.subtitles }.distinctBy { it.url },
        )
    }
}

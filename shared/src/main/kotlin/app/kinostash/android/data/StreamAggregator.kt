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
    private val JUNK = Regex("""(?i)(?<![a-z])(cam|camrip|hdcam|hdts|telesync|hdtc|scr|screener|dvdscr)(?![a-z])""")

    /** These can mean something else: the theatrical cut, traditional Chinese, somebody's scan of the film itself … */
    private val PERHAPS = Regex("""(?i)(?<![a-z])(ts|tc|telecine)(?![a-z])""")
    /** … and do when the picture comes from a disc or the web, or the name is Chinese. */
    private val PROPER = Regex("""(?i)(?<![a-z])(blu ?ray|b[dr] ?rip|(bd ?)?remux|uhd|web ?dl(rip)?|web ?rip|35mm|sc|chs|cht|gb|big5)(?![a-z])|[\u4E00-\u9FFF]""")
    /** (How a file ends says nothing about where it's from: "film.ts" is a film like any other.) */
    private val ENDING = Regex("""(?i)\.(m2)?ts$""")

    // Bonus material and samples, not the film itself.
    private val EXTRAS = Regex("""(?i)(?<![a-z])(featurettes?|sample|bonus disc|special features)(?![a-z])""")

    /** A cam/telesync/screener release, or extras/samples, judged by its name and file name. */
    fun isJunk(s: StreamItem): Boolean {
        // Release names start with the film's own title, which can be a tag word ("Cam" (2018),
        // "Sample"): only what follows the year counts, when there is one.
        val whole = listOfNotNull(s.filename, s.description.lineSequence().firstOrNull(), s.name).map { it.trim().replace(ENDING, "").replace('.', ' ').replace('_', ' ').replace('-', ' ') }
        val text = whole.joinToString(" ") { words -> YEAR.find(words)?.let { words.substring(it.range.last + 1) } ?: words }
        return JUNK.containsMatchIn(text) || EXTRAS.containsMatchIn(text) || PERHAPS.containsMatchIn(text) && whole.none(PROPER::containsMatchIn)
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
            others.filter { !hideJunk || !isJunk(it) }.sortedWith(compareBy<StreamItem> { if (DeviceFormats.plays(it)) 0 else 1 }.then(StreamPicker.LIST_ORDER)) +
            // (What can be watched elsewhere goes last, as the addons have it.)
            streams.filter { it.opensElsewhere }.distinctBy { it.page }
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

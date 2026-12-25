package app.kinostash.android.data

/**
 * An addon finds an episode by its number, and now and then it mixes the seasons up: asked for the fifth of the first, it comes with
 * the fifth of the seventh, too (15 of 20 copies of "Stellar Transformation"). Such a one is marked ([StreamItem.other]); it goes to
 * the end of the list, and nothing takes it by itself.
 *
 * Seasons aren't the same everywhere: what's the third of "Demon Slayer" for one is the second for another, or an arc with a first
 * of its own, and many a release counts on through all of them ("S02E070" is the show's 70th). So a copy is only taken for another
 * episode when others are just what was asked for, and it can't be a matter of counting.
 */
object OtherEpisodes {
    /** "tt123:1:5", "tmdb:123:1:5". (Kitsu's and the like have no season.) */
    private val ASKED = Regex("""^(?:tt\d+|\w+:\d+):(\d+):(\d+)$""")
    /** Hardly any season is longer than that; what has a higher number is counted through. */
    private const val LONGEST = 40
    private val FILE = Regex("""(?i)\.(mkv|mp4|avi|webm|ts|m4v)$""")

    /** [title]: what the show is called. */
    fun mark(videoId: String, copies: List<StreamItem>, title: String? = null): List<StreamItem> {
        val (season, episode) = (ASKED.matchEntire(videoId) ?: return copies).destructured.let { (s, e) -> s.toInt() to e.toInt() }
        if (episode > LONGEST || season == 0 || copies.size < 2) return copies
        val said = copies.map { if (it.own || !it.isPlayable) null else seasonOf(it, season, episode) }
        val right = copies.filterIndexed { i, _ -> said[i]?.let { it.first == season } == true }.ifEmpty { return copies }
        // A torrent that has the very file: its other ones are others, whatever anyone counts.
        val whole = right.mapNotNullTo(HashSet()) { it.infoHash }
        fun other(s: StreamItem, its: Int, byFile: Boolean) = when {
            byFile && s.infoHash in whole -> true
            // ("Soul Land 2" is a show of its own, and the second season to some.)
            season == 1 -> title == null || !Regex("(?<!\\d)$its(?!\\d)").containsMatchIn(title)
            // Where two are one for somebody else, the next one is this one to them. Earlier ones: see above.
            else -> its >= season + 2
        }
        return copies.mapIndexed { i, s -> said[i]?.takeIf { (its, byFile) -> its != season && other(s, its, byFile) }?.let { s.copy(other = "S${it.first}E$episode") } ?: s }
    }

    /** The season [s] says it's from, if it's the [episode]th of one, and whether its file does (or only the torrent's name); null when it doesn't say, or isn't clear about it. */
    private fun seasonOf(s: StreamItem, season: Int, episode: Int): Pair<Int, Boolean>? {
        val lines = s.description.lineSequence().map { it.trim() }
        val file = (s.filename ?: lines.firstOrNull(FILE::containsMatchIn) ?: return null).substringAfterLast('/')
        val (own, number) = FileTitle.episode(file) ?: return null
        if (number != episode) return null
        val torrent = lines.firstOrNull { it.isNotEmpty() && !it.endsWith(file) }.orEmpty()
        val folders = lines.firstOrNull { it.endsWith(file) }.orEmpty().removeSuffix(file)
        val said = own ?: FileTitle.seasons(file).singleOrNull() ?: FileTitle.seasons(folders).singleOrNull()
        val whole = FileTitle.seasons(torrent)
        // (Somebody mistyped the file's.)
        if (said != season && FileTitle.episode(torrent) == season to episode) return season to true
        // ("S02E030" counts on through the seasons, "S02E05 (017)" and "S01E05 (005)" don't.)
        fun has(digits: Int) = Regex("(?<!\\d)${"%0${digits}d".format(java.util.Locale.ROOT, episode)}(?!\\d)").containsMatchIn(file)
        fun countsOn() = has(3) && !has(2)
        return when (said) {
            null -> whole.singleOrNull()?.let { it to false }
            season -> season to true
            // "Attack on Titan S2", and in it "s01e05": who knows.
            else -> (said to true).takeIf { whole.singleOrNull() != season }
        }?.takeIf { it.first == season || !countsOn() }
    }
}

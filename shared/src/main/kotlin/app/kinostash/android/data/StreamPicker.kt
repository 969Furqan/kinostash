package app.kinostash.android.data

/**
 * Preferred video quality for "Play best", "Download best" and automatic downloads: most peers,
 * highest quality, or one resolution from [VideoQuality] (one choice per entry there, so a new
 * resolution shows up here by itself).
 *
 * Saved by [name] ("BEST", "HIGHEST", "Q2160", "Q1440", "Q1080"…), the same names the earlier enum
 * used, so saved settings and backups keep working; [valueOf] reads them back.
 */
class QualityPref private constructor(
    val name: String,
    val label: String,
    /** The resolution asked for; null for [BEST] and [HIGHEST]. */
    val target: VideoQuality?,
) {
    override fun toString() = name

    companion object {
        /** The stream with the most peers, whatever its quality: starts fastest and rarely stalls. */
        val BEST = QualityPref("BEST", "Most peers (fastest)", null)
        /** Highest resolution first, then the most peers within it. */
        val HIGHEST = QualityPref("HIGHEST", "Highest quality", null)

        private val byResolution: List<QualityPref> =
            VideoQuality.entries.map { QualityPref("Q" + it.key.removeSuffix("p"), it.settingLabel, it) }

        /** Every choice, in the order the setting shows them. */
        val entries: List<QualityPref> = listOf(BEST, HIGHEST) + byResolution

        /** The choice for one resolution. */
        fun of(q: VideoQuality): QualityPref = byResolution[q.ordinal]

        /** The choice saved as [name]; throws IllegalArgumentException for an unknown name, as an enum would. */
        fun valueOf(name: String): QualityPref =
            entries.firstOrNull { it.name == name } ?: throw IllegalArgumentException("No quality setting called $name")
    }
}

/**
 * Picks streams by quality and peers. Phone and desktop, "Play best", downloads, the player's
 * source switcher and automatic fallback all decide through here, with qualities from [VideoQuality].
 *
 * - [pick]: the one stream to use for a [QualityPref].
 * - [ladder] / [qualityOrder]: which qualities [pick] tries, in order.
 * - [LIST_ORDER]: how stream lists are sorted for people to choose from.
 */
object StreamPicker {
    /**
     * Qualities to try, best match first: the preferred one, then the next lower ones, then higher
     * ones (e.g. 1080p -> 720p -> 480p -> 1440p -> 2160p), then streams of unknown quality (null).
     * "Highest quality" and "Most peers" are simply highest first.
     */
    fun ladder(pref: QualityPref): List<VideoQuality?> {
        val all = VideoQuality.entries
        val target = pref.target ?: return all + listOf(null)
        val i = target.ordinal
        return all.drop(i) + all.take(i).reversed() + listOf(null)
    }

    /** [ladder] as quality keys ("1080p"…), to compare with [StreamItem.quality]. */
    fun qualityOrder(pref: QualityPref): List<String?> = ladder(pref).map { it?.key }

    /**
     * The stream to use. "Most peers" takes the best-seeded stream outright; otherwise the first quality
     * in [ladder] that exists, and within it the one with the most seeders. Only playable streams count.
     * For downloads: not ones that come in pieces (those can only be streamed), and with [maxBytes] only
     * files known to fit (or of unknown size); if none fit, the smallest.
     * A copy from a link you opened yourself is the one you want, whatever it's like. After that one
     * from [release], which the show was last watched in, when it's as good as what would be picked.
     * Copies that don't sound as you want ([sound]) are only for when there's nothing else, and so are those this
     * device can't show ([DeviceFormats]).
     * [room]: how big it may be, on mobile data (see [within]). [hours]: how long the film is, for a download.
     */
    fun pick(
        streams: List<StreamItem>, pref: QualityPref, forDownload: Boolean = false, maxBytes: Long? = null, release: Release? = null, sound: SoundWish = SoundWish.ANY,
        room: Room? = null, hours: Double? = null,
    ): StreamItem? {
        val playable = right(streams.filter { it.isPlayable }).let { all -> if (forDownload) all.filter { !StreamKind.inPieces(it.url) }.ifEmpty { all } else all }
        val can = DeviceFormats.shown(playable)
        val usable = if (!forDownload || maxBytes == null || maxBytes <= 0) can
            else can.filter { hours == null || !Room.wrong(it, hours) }.ifEmpty { can }.let { real ->
                real.filter { (it.sizeBytes ?: 0) <= maxBytes }.ifEmpty { listOfNotNull(real.filter { it.sizeBytes != null }.minByOrNull { it.sizeBytes!! }) }
            }
        (usable.firstOrNull { it.own } ?: playable.firstOrNull { it.own }?.takeIf { !forDownload })?.let { return it }
        val right = sounding(usable, sound).let { if (room != null) within(it, room) else it }
        val best = best(right, pref, sound) ?: return null
        return release?.let { same(if (it.byHand) usable.filter { s -> room?.has(s) != false } else right, it, pref, best) } ?: best
    }

    /** [copies] without those of another episode. */
    private fun right(copies: List<StreamItem>) = copies.filter { it.other == null }.ifEmpty { copies }

    /** Those of [copies] that fit in [room]. When none does that's well shared, the smallest one that is. */
    fun within(copies: List<StreamItem>, room: Room): List<StreamItem> {
        val real = copies.filterNot(room::wrong).ifEmpty { return copies }
        fun shared(s: StreamItem) = !s.isTorrent || (s.seeders ?: THIN_SEEDS) >= THIN_SEEDS
        val fits = real.filter(room::has)
        if (fits.any(::shared)) return fits
        return listOf((real.filter(::shared).ifEmpty { real }).minBy(room::takes))
    }

    /** Those of [copies] that sound as wished (with subtitles you can read, or that don't say); with none (that anybody shares), in the original; else whatever there is. */
    fun sounding(copies: List<StreamItem>, sound: SoundWish): List<StreamItem> {
        val right = right(copies); val by = right.groupBy(sound::group)
        if (by.size < 2) return right
        return by.toSortedMap(reverseOrder()).values.firstOrNull { l -> l.any { !it.isTorrent || it.seeders == null || it.seeders!! >= FEWEST_SEEDS } } ?: right
    }

    /** The copy from [release] to take instead of [best]: in the quality wanted, and not much harder to get. */
    private fun same(usable: List<StreamItem>, release: Release, pref: QualityPref, best: StreamItem): StreamItem? {
        if (release.has(best)) return best
        val right = usable.filter { release.has(it) && (release.byHand || pref == QualityPref.BEST || it.videoQuality == best.videoQuality) }
        // The others who share this torrent are there already.
        right.filter(release::isPack).maxWithOrNull(BY_PEERS)?.let { return it }
        val s = right.maxWithOrNull(BY_PEERS) ?: return null
        val seeds = s.seeders
        val shared = !s.isTorrent || seeds == null || seeds >= GOOD_SEEDS || (seeds >= THIN_SEEDS && seeds * 4 >= (best.seeders ?: 0) && best.isTorrent)
        return s.takeIf { shared }
    }

    /** The one shared best. (One with other languages in it, too, or that doesn't say what its subtitles are in, gives way to one nearly as good that can't go wrong.) */
    private fun top(copies: List<StreamItem>, sound: SoundWish): StreamItem? {
        val best = copies.maxWithOrNull(BY_PEERS) ?: return null
        val sure = sound.sureness(best)
        fun nearly(s: StreamItem) = !s.isTorrent || (s.seeders ?: 0).let { n -> n * 3 >= (best.seeders ?: 0) && n >= if (sound.reading(s) > sound.reading(best)) THIN_SEEDS else GOOD_SEEDS }
        return copies.filter { it.isTorrent == best.isTorrent && VideoQuality.rank(it.quality) <= VideoQuality.rank(best.quality) && sound.sureness(it) > sure && nearly(it) }
            .maxWithOrNull(compareBy<StreamItem> { sound.sureness(it) }.then(BY_PEERS)) ?: best
    }

    private fun best(usable: List<StreamItem>, pref: QualityPref, sound: SoundWish): StreamItem? {
        if (pref == QualityPref.BEST) return top(usable, sound)
        // The first quality in order that exists, unless it's a torrent almost nobody shares: then the
        // next quality that's well shared (a 720p with 300 seeds beats a 1080p with 2 that may never finish).
        var first: StreamItem? = null
        for (q in ladder(pref)) {
            val best = top(usable.filter { it.videoQuality == q }, sound) ?: continue
            val seeds = best.seeders ?: 0
            if (first == null) {
                // No seeder count shown (some addons don't): not known to be thin, so it's taken.
                if (!best.isTorrent || best.seeders == null || seeds >= THIN_SEEDS) return best
                first = best // barely shared: look on for a well-shared quality
            } else if (!best.isTorrent || seeds >= GOOD_SEEDS) return best
        }
        return first ?: top(usable, sound)
    }

    /**
     * One copy for each quality there is, the best quality first, to change to while watching. For the
     * quality that's on it's the copy that's on ([playing]), even when no addon lists it any more; for
     * the others the one shared best, or yours from a link you opened. [broken]: what's on doesn't play,
     * so it isn't among them. Copies that don't say their quality aren't either. In the [sound] you want, where there is one.
     */
    fun perQuality(copies: List<StreamItem>, playing: StreamItem? = null, broken: Boolean = false, sound: SoundWish = SoundWish.ANY): List<StreamItem> {
        val usable = right(copies.filter { it.isPlayable && !(broken && it.key == playing?.key) })
        return VideoQuality.entries.mapNotNull { q ->
            val same = usable.filter { it.videoQuality == q }
            playing?.takeIf { !broken && it.videoQuality == q }?.let { on -> same.firstOrNull { it.key == on.key } ?: on }
                ?: same.firstOrNull { it.own } ?: top(sounding(same, sound), sound)
        }
    }

    /**
     * How long Play gives addons that haven't answered yet when [pick] would take [s] of the copies so
     * far: not long for the quality that was asked for, well shared; longer when a better one may
     * still come in. Null: nothing to play yet. Counted from when the addons were asked, which is
     * when a title's page opens.
     */
    fun patienceMs(s: StreamItem?, pref: QualityPref, release: Release? = null, sound: SoundWish = SoundWish.ANY, room: Room? = null): Long? = when {
        s == null -> null
        s.own || release?.isPack(s) == true -> 0
        isRight(s, pref, sound, room) -> SHORT_WAIT_MS
        else -> LONG_WAIT_MS
    }

    /** [s] is just what was asked for: that quality and sound (or what there's [room] for), and well shared (or a direct link). */
    fun isRight(s: StreamItem, pref: QualityPref, sound: SoundWish = SoundWish.ANY, room: Room? = null): Boolean = s.own || sound.group(s) >= SoundWish.AMONG &&
        (if (room != null) room.has(s) else pref == QualityPref.BEST || s.videoQuality == ladder(pref).first()) && (!s.isTorrent || (s.seeders ?: GOOD_SEEDS) >= GOOD_SEEDS)

    const val SHORT_WAIT_MS = 3_000L
    const val LONG_WAIT_MS = 8_000L

    /** With fewer it may well be that nobody has all of it. */
    private const val FEWEST_SEEDS = 2
    /** A torrent with fewer seeders than this is barely shared… */
    const val THIN_SEEDS = 5
    /** …and is passed over for another quality with at least this many. */
    const val GOOD_SEEDS = 20

    /** Stream lists: best quality first (unknown last), then most seeders. */
    val LIST_ORDER: Comparator<StreamItem> = compareBy<StreamItem>({ VideoQuality.rank(it.quality) }, { -(it.seeders ?: 0) })

    /** The fastest to start is the "biggest": direct (debrid) links are instant, then most seeders, ties to the higher quality. */
    private val BY_PEERS = compareBy<StreamItem>(
        { if (!it.isTorrent) 1 else 0 },
        { it.seeders ?: 0 },
        { -VideoQuality.rank(it.quality) },
    )
}

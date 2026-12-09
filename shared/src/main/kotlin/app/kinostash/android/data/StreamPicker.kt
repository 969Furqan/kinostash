package app.kinostash.android.data

/** Preferred video quality for "play best" and automatic downloads. */
enum class QualityPref(val label: String, val value: String?) {
    /** The stream with the most peers, whatever its quality: starts fastest and rarely stalls. */
    BEST("Most peers (fastest)", null),
    /** Highest resolution first, then the most peers within it. */
    HIGHEST("Highest quality", "highest"),
    Q2160("4K (2160p)", "2160p"), Q1440("1440p", "1440p"), Q1080("1080p", "1080p"), Q720("720p", "720p"), Q480("480p", "480p"),
}

object StreamPicker {
    private val ORDER = StreamLabels.ORDER

    /**
     * Qualities to try, best match first: the preferred one, then the next lower ones, then higher
     * ones (e.g. 1080p -> 720p -> 480p -> 2160p). "Highest quality" is simply highest first.
     */
    fun qualityOrder(pref: QualityPref): List<String?> {
        val p = pref.value
        if (p == null || p == "highest") return ORDER + listOf(null)
        val i = ORDER.indexOf(p)
        return ORDER.drop(i) + ORDER.take(i).reversed() + listOf(null)
    }

    /**
     * The stream to use. "Most peers" takes the best-seeded stream outright; otherwise the first quality
     * in [qualityOrder] that exists, and within it the one with the most seeders.
     */
    fun pick(streams: List<StreamItem>, pref: QualityPref, forDownload: Boolean = false, maxBytes: Long? = null): StreamItem? {
        val playable = streams.filter { it.isPlayable }
        // Downloads with a size limit: only files known to fit (or of unknown size); if none fit, the smallest.
        val usable = if (!forDownload || maxBytes == null || maxBytes <= 0) playable
            else playable.filter { (it.sizeBytes ?: 0) <= maxBytes }.ifEmpty {
                listOfNotNull(playable.filter { it.sizeBytes != null }.minByOrNull { it.sizeBytes!! })
            }
        if (pref == QualityPref.BEST) return usable.maxWithOrNull(byPeers)
        // The first quality in order that exists, unless it's a torrent almost nobody shares: then the
        // next quality that's well shared (a 720p with 300 seeds beats a 1080p with 2 that may never finish).
        var first: StreamItem? = null
        for (q in qualityOrder(pref)) {
            val best = usable.filter { it.quality == q }.maxWithOrNull(byPeers) ?: continue
            val seeds = best.seeders ?: 0
            if (first == null) {
                if (!best.isTorrent || seeds >= THIN_SEEDS) return best
                first = best // barely shared: look on for a well-shared quality
            } else if (!best.isTorrent || seeds >= GOOD_SEEDS) return best
        }
        return first ?: usable.maxWithOrNull(byPeers)
    }

    /** A torrent with fewer seeders than this is barely shared… */
    const val THIN_SEEDS = 5
    /** …and is passed over for another quality with at least this many. */
    const val GOOD_SEEDS = 20

    // Direct (debrid) links are instant; otherwise most seeders = fastest. Ties go to the higher quality.
    private val byPeers = compareBy<StreamItem>(
        { if (!it.isTorrent) 1 else 0 },
        { it.seeders ?: 0 },
        { ORDER.size - ORDER.indexOf(it.quality).let { i -> if (i < 0) ORDER.size else i } },
    )
}

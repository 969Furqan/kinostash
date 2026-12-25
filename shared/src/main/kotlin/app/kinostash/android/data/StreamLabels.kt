package app.kinostash.android.data

/**
 * Plain-language labels for a stream, so a list of torrents reads without knowing the jargon: how
 * quickly it will likely start instead of a bare seed count. Quality names ("4K" for 2160p) come
 * from [VideoQuality.label].
 */
object StreamLabels {
    enum class Health { FAST, GOOD, SLOW, POOR }

    /** How well-seeded a torrent is; null for direct links and streams that don't say. */
    fun health(seeders: Int?): Health? = when {
        seeders == null -> null
        seeders >= 100 -> Health.FAST
        seeders >= 20 -> Health.GOOD
        seeders >= 5 -> Health.SLOW
        else -> Health.POOR
    }

    /** "Fast · 596 seeds", "Few sources · 2 seeds"; null when the stream doesn't say. */
    fun healthLabel(seeders: Int?): String? {
        val h = health(seeders) ?: return null
        return "${word(h)} · $seeders ${if (seeders == 1) "seed" else "seeds"}"
    }

    private fun word(h: Health) = when (h) {
        Health.FAST -> "Fast"
        Health.GOOD -> "Good"
        Health.SLOW -> "Slow"
        Health.POOR -> "Few sources"
    }

    /** What to know before changing to [s], in a few words: "3.00 GB · fast", "Russian · 24.6 GB · few sources"; else where it's from. */
    fun brief(s: StreamItem, sound: SoundWish = SoundWish.ANY): String =
        listOfNotNull(if (sound.fit(s) < SoundWish.AMONG) sound.label(s) else if (sound.group(s) == SoundWish.UNREAD) sound.subtitles(s) ?: sound.label(s) else null, s.sizeLabel, health(s.seeders)?.let { word(it).lowercase() }).joinToString(" · ").ifBlank { s.sourceLabel }
}

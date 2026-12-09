package app.kinostash.android.data

/**
 * Plain-language labels for a stream, so a list of torrents reads without knowing the jargon:
 * "4K" instead of "2160P", and how quickly it will likely start instead of a bare seed count.
 */
object StreamLabels {
    /** Video qualities we recognise, best first. */
    val ORDER = listOf("2160p", "1440p", "1080p", "720p", "480p")
    /** A quality in a stream's name or a download's subtitle ("4K" counts as 2160p, "2K"/"QHD" as 1440p). */
    val QUALITY = Regex("""(?i)\b(2160p|4k|1440p|2k|qhd|1080p|720p|480p)\b""")

    /** "2160p", "1440p"… for a match of [QUALITY]. */
    fun normalize(q: String): String = when (q.lowercase()) {
        "4k" -> "2160p"
        "2k", "qhd" -> "1440p"
        else -> q.lowercase()
    }

    enum class Health { FAST, GOOD, SLOW, POOR }

    /** "4K", "1440p", "1080p", "720p", "480p"; null when the quality is unknown. */
    fun quality(q: String?): String? = when (q?.lowercase()) {
        null -> null
        "2160p", "4k" -> "4K"
        "2k", "qhd" -> "1440p"
        else -> q.lowercase()
    }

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
        val word = when (h) {
            Health.FAST -> "Fast"
            Health.GOOD -> "Good"
            Health.SLOW -> "Slow"
            Health.POOR -> "Few sources"
        }
        return "$word · $seeders ${if (seeders == 1) "seed" else "seeds"}"
    }
}

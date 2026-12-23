package app.kinostash.android.data

/** How much watching may take on a connection that's paid for by the gigabyte: mobile data, or a phone's hotspot. */
enum class DataUse(
    val label: String,
    val hint: String,
    /** Megabytes for an hour of film; null: whatever it takes. */
    val mbPerHour: Int?,
) {
    AS_ON_WIFI("As on Wi‑Fi", "The same copies as on Wi‑Fi.", null),
    GB_1("Up to 1 GB an hour", "Mostly 1080p, in smaller files.", 1024),
    MB_500("Up to 500 MB an hour", "Mostly 720p.", 512),
    LEAST("As little as possible", "About 350 MB an hour, in 720p or 480p.", 300);

    /** The room it leaves for a film that's [hours] long. */
    fun room(hours: Double): Room? = mbPerHour?.let { Room((it * hours * MB).toLong(), hours) }

    internal companion object { const val MB = 1024.0 * 1024 }
}

/** How big a copy of something that's [hours] long may be: at most [most] bytes. */
class Room(val most: Long, private val hours: Double) {
    /** What [s] takes: as its addon says, else what copies of its quality usually take. */
    fun takes(s: StreamItem): Long = s.sizeBytes ?: (USUAL.getValue(s.videoQuality) * hours * DataUse.MB).toLong()

    fun has(s: StreamItem): Boolean = takes(s) <= most

    /** Far too small to be all of it: the lists have other films' files in them (a cartoon of 10 MB under "Mad Max"). */
    fun wrong(s: StreamItem): Boolean = wrong(s, hours)

    companion object {
        /** Megabytes an hour, when the addon doesn't say. */
        private val USUAL: Map<VideoQuality?, Double> = mapOf(
            VideoQuality.P2160 to 8192.0, VideoQuality.P1440 to 4096.0, VideoQuality.P1080 to 2048.0, VideoQuality.P720 to 1024.0, VideoQuality.P480 to 450.0, null to 1536.0,
        )
        private const val LEAST_MB = 80.0

        fun wrong(s: StreamItem, hours: Double): Boolean = (s.sizeBytes ?: Long.MAX_VALUE) < LEAST_MB * hours * DataUse.MB

        /** "148 min", "2h 28min", "24m", "1 h", "45": in minutes. */
        fun minutes(runtime: String?): Int? {
            val t = runtime?.lowercase() ?: return null
            val hours = HOURS.find(t)?.groupValues?.get(1)?.toIntOrNull()
            val rest = if (hours == null) t else t.substring(HOURS.find(t)!!.range.last + 1)
            val minutes = NUMBER.find(rest)?.value?.toIntOrNull()
            return ((hours ?: 0) * 60 + (minutes ?: 0)).takeIf { it in 1..900 }
        }

        private val HOURS = Regex("""(\d{1,2})\s*h""")
        private val NUMBER = Regex("""\d{1,3}""")
    }
}

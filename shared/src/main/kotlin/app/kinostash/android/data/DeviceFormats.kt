package app.kinostash.android.data

import app.kinostash.android.platform.Prefs
import java.util.concurrent.ConcurrentHashMap

/** How a copy's picture is packed, as far as its names say. [deep]: ten bits a colour instead of eight; null when they don't say. */
data class Look(val codec: Codec?, val deep: Boolean?, val quality: VideoQuality?) {
    enum class Codec(val label: String) { AVC("H.264"), HEVC("HEVC"), AV1("AV1"), VP9("VP9") }

    /** "HEVC 10-bit in 4K", for people. */
    val label: String get() = listOfNotNull(codec?.label, "10-bit".takeIf { deep == true }, if (quality == VideoQuality.P2160) "in 4K" else null).joinToString(" ").ifEmpty { "this format" }

    companion object {
        private val CODECS = listOf(
            Codec.AV1 to Regex("""(?i)(?<![a-z0-9])av1(?![a-z0-9])"""),
            Codec.HEVC to Regex("""(?i)(?<![a-z0-9])(?:hevc|[xh][ .]?265)(?![a-z0-9])"""),
            Codec.AVC to Regex("""(?i)(?<![a-z0-9])(?:avc|[xh][ .]?264|hi10p?)(?![a-z0-9])"""),
            Codec.VP9 to Regex("""(?i)(?<![a-z0-9])vp9(?![a-z0-9])"""),
        )
        private val DEEP = Regex("""(?i)(?<![0-9])10[ .\-]?bits?(?![a-z0-9])|(?<![a-z0-9])(?:hi10p?|main ?10|hdr(?:10)?(?:\+|plus)?|hlg|dv|dovi|dolby[ .]?vision)(?![a-z0-9])""")
        private val NOT_DEEP = Regex("""(?i)(?<![0-9])8[ .\-]?bits?(?![a-z0-9])""")

        /** Of the [names] a copy has, the ones that say the most about it first (its file's; a pack's own can be about all that's in it). */
        fun read(quality: VideoQuality?, vararg names: String?): Look {
            val all = names.filterNotNull().filter { it.isNotBlank() }
            // (One that names two, "x264 & x265", says nothing.)
            fun codecs(s: String) = CODECS.filter { (_, re) -> re.containsMatchIn(s) }.map { it.first }
            val said = all.firstOrNull { codecs(it).size == 1 }
            fun deep(s: String) = if (NOT_DEEP.containsMatchIn(s)) false else if (DEEP.containsMatchIn(s)) true else null
            return Look(said?.let { codecs(it).single() }, all.firstNotNullOfOrNull(::deep), quality)
        }
    }
}

/**
 * Which copies this device can show. Phones and TVs decode video with a chip, and not every chip knows every format: most
 * donghua and much of today's anime is HEVC with ten bits a colour, which many can't, and then there's no picture at all.
 * So those copies are only for when there's nothing else, and one that didn't work is a lesson for the next.
 */
object DeviceFormats {
    /** What the device's decoders say. Null where everything plays (on Windows VLC brings its own). */
    @Volatile var decoders: ((Look) -> Boolean)? = null
        set(v) { field = v; answers.clear() }
    /** Where [notHere] is kept. */
    var prefs: Prefs? = null

    private val answers = ConcurrentHashMap<Look, Boolean>()
    /** Formats that failed although the device said it could, since the app was opened. (Not for good: it may have been one bad copy.) */
    private val failed = ConcurrentHashMap.newKeySet<Look>()

    /** The torrents whose picture this device couldn't show. A pack's other episodes are no different. */
    private val torrents: MutableSet<String> by lazy {
        java.util.Collections.synchronizedSet(LinkedHashSet(prefs?.getString("torrents", null)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()))
    }

    fun shows(s: StreamItem): Boolean = !(s.infoHash != null && s.infoHash.lowercase() in torrents) && shows(s.look)

    fun shows(l: Look): Boolean {
        // (When a name doesn't say, it's mostly the format everything can show.)
        if (l.codec == null) return true
        if (failed.any { f -> f.codec == l.codec && (f.deep != true || l.deep != false) && (f.quality == null || l.quality == null || l.quality <= f.quality) }) return false
        val ask = decoders ?: return true
        return answers.getOrPut(l) { runCatching { ask(l) }.getOrDefault(true) }
    }

    /** Those of [copies] that can be shown here; all of them when none can. */
    fun shown(copies: List<StreamItem>): List<StreamItem> = if (decoders == null && failed.isEmpty() && torrents.isEmpty()) copies else copies.filter(::shows).ifEmpty { copies }

    /** [s] has no picture here. [look]: what its file really is, when that's known. */
    fun notHere(s: StreamItem?, look: Look?) {
        look?.takeIf { it.codec != null }?.let { failed += it }
        val hash = s?.infoHash?.lowercase() ?: return
        synchronized(torrents) {
            if (!torrents.add(hash)) return
            while (torrents.size > MOST) torrents.remove(torrents.first())
            prefs?.edit()?.putString("torrents", torrents.joinToString(" "))?.apply()
        }
    }

    /** (For tests.) */
    internal fun forget() { failed.clear(); answers.clear(); torrents.clear(); prefs?.edit()?.clear()?.apply() }

    private const val MOST = 300
}

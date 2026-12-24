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
 * The app can do it by itself ([own]), on the processor: that takes more power, and more than some have. So those copies are for
 * when there's nothing better, and one that didn't work is a lesson for the next.
 */
object DeviceFormats {
    /** What the device's decoders say. Null where everything plays (on Windows VLC brings its own). */
    @Volatile var decoders: ((Look) -> Boolean)? = null
        set(v) { field = v; answers.clear() }
    /** What the app itself decodes where the device can't. Null: nothing. */
    @Volatile var own: ((Look) -> Boolean)? = null
    /** Where [notHere] is kept. */
    var prefs: Prefs? = null

    private val answers = ConcurrentHashMap<Look, Boolean>()
    /** Formats that failed although the device said it could, since the app was opened. (Not for good: it may have been one bad copy.) */
    private val failed = ConcurrentHashMap.newKeySet<Look>()

    /** The smallest picture that was too much for the processor, when the app decoded it itself. (For a month: it may have been busy with something else.) */
    private val tooMuch: VideoQuality? get() {
        val (q, day) = prefs?.getString("too_much", null)?.split('|')?.takeIf { it.size == 2 } ?: return null
        return VideoQuality.of(q)?.takeIf { (day.toLongOrNull() ?: 0) + 30 > today() }
    }
    private fun today() = System.currentTimeMillis() / 86_400_000

    /** The app decoded [l] itself, and couldn't keep up. */
    fun tooSlow(l: Look?) {
        val q = l?.quality ?: return
        if (tooMuch?.let { it > q } != true) prefs?.edit()?.putString("too_much", "${q.key}|${today()}")?.apply()
    }

    /** The torrents whose picture this device couldn't show. A pack's other episodes are no different. */
    private val torrents: MutableSet<String> by lazy {
        java.util.Collections.synchronizedSet(LinkedHashSet(prefs?.getString("torrents", null)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()))
    }

    private fun known(s: StreamItem) = s.infoHash != null && s.infoHash.lowercase() in torrents

    /** The device shows it by its own means, as far as anyone can say. */
    fun shows(s: StreamItem): Boolean = !known(s) && shows(s.look)
    /** There'll be a picture, one way or the other. */
    fun plays(s: StreamItem): Boolean = !known(s) && (shows(s.look) || (own?.invoke(s.look) == true && tooMuch?.let { (s.look.quality ?: VideoQuality.P1080) > it } != false))

    fun shows(l: Look): Boolean {
        // (When a name doesn't say, it's mostly the format everything can show.)
        if (l.codec == null) return true
        if (hasFailed(l)) return false
        val ask = decoders ?: return true
        return answers.getOrPut(l) { runCatching { ask(l) }.getOrDefault(true) }
    }

    /**
     * Those of [copies] that can be shown here; all of them when none can. The ones the app has to decode itself
     * only count when they're in a better quality than any other that's shared to speak of.
     */
    fun shown(copies: List<StreamItem>): List<StreamItem> {
        if (decoders == null && failed.isEmpty() && torrents.isEmpty()) return copies
        val easy = copies.filter(::shows)
        val best = easy.filter { !it.isTorrent || (it.seeders ?: ENOUGH) >= ENOUGH }.minOfOrNull { VideoQuality.rank(it.quality) }
        return copies.filter { shows(it) || (plays(it) && (best == null || VideoQuality.rank(it.quality) < best)) }.ifEmpty { copies }
    }

    /** It couldn't show one like that, whatever it says. */
    fun hasFailed(l: Look): Boolean = failed.any { f -> f.codec == l.codec && (f.deep != true || l.deep != false) && (f.quality == null || l.quality == null || l.quality <= f.quality) }

    /** The device said it could show this, and couldn't. True: that's news. */
    fun deviceFails(look: Look): Boolean = look.codec != null && failed.add(look)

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
    private const val ENOUGH = 5
}

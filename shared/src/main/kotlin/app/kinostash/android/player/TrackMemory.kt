package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.Release
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality

/**
 * The audio and subtitle language you picked for a show (or movie), so its next episodes start
 * with the same ones, e.g. Japanese audio with English subtitles for one anime, the dub for another.
 * Also its speed, and how its picture fills the screen.
 */
object TrackMemory {
    /** Subtitles switched off for this show. */
    const val OFF = "off"
    /** The picture fills the screen, its edges cut off. */
    const val CROP = "crop"
    /** The picture is pulled to the screen's shape. */
    const val STRETCH = "stretch"

    private val prefs by lazy { Core.platform.prefs("track_memory") }

    /** Shows with a remembered choice (tracked since this list was added). */
    fun shows(): Set<String> = prefs.getStringSet("shows", null).orEmpty()

    /** Forget every show's audio, subtitle, speed and picture choice. */
    fun forgetAll() { prefs.edit().clear().apply(); forgetQuality() }

    private fun put(metaId: String, key: String, value: String) {
        prefs.edit().putString(key, value).putStringSet("shows", shows() + metaId).apply()
    }

    fun audio(metaId: String): String? = prefs.getString("audio:$metaId", null)
    fun subtitles(metaId: String): String? = prefs.getString("sub:$metaId", null)

    fun rememberAudio(metaId: String, language: String?) {
        if (language.isNullOrBlank() || language == "und") return
        put(metaId, "audio:$metaId", language)
    }

    fun forgetAudio(metaId: String) { if (audio(metaId) != null) prefs.edit().remove("audio:$metaId").apply() }

    /** What this film or show was made in (see [Sound]), and how many copies told that. */
    fun original(metaId: String): Pair<List<String>, Int>? = prefs.getString("made:$metaId", null)?.split('|')?.let { p -> p[0].split(',').filter { it.isNotEmpty() } to (p.getOrNull(1)?.toIntOrNull() ?: 0) }

    fun rememberOriginal(metaId: String, languages: List<String>, copies: Int) { prefs.edit().remove("orig:$metaId").putString("made:$metaId", languages.joinToString(",") + "|" + copies).apply() }

    /** The playback speed you set for this show, or null for normal speed. */
    fun speed(metaId: String): Float? = prefs.getString("speed:$metaId", null)?.toFloatOrNull()?.let(::validSpeed)

    /** Normal speed (1×) forgets the setting. */
    fun rememberSpeed(metaId: String, speed: Float) {
        if (validSpeed(speed) == null) prefs.edit().remove("speed:$metaId").apply()
        else put(metaId, "speed:$metaId", speed.toString())
    }

    /** A speed worth restoring: in range and not 1×. */
    fun validSpeed(v: Float): Float? = v.takeIf { it in 0.25f..4f && kotlin.math.abs(it - 1f) > 0.01f }

    /** How the picture fills the screen for this show: [CROP], [STRETCH], or null for all of it with bars. */
    fun fit(metaId: String): String? = prefs.getString("fit:$metaId", null)?.takeIf { it == CROP || it == STRETCH }

    fun rememberFit(metaId: String, fit: String?) {
        if (fit == null) prefs.edit().remove("fit:$metaId").apply() else put(metaId, "fit:$metaId", fit)
    }

    /** The release this show was last watched in. */
    fun release(metaId: String): Release? = prefs.getString("rel:$metaId", null)?.let(Release::fromJson)?.let { r ->
        // (The quality setting changed since: that counts now, not what you picked before.)
        if (r.byHand && prefs.getInt("rel_said:$metaId", 0) != prefs.getInt("rel_said", 0)) r.copy(byHand = false) else r
    }

    /** [stream] is what this show is watched in now. Carrying on with the same release, it stays your own choice if it was. */
    fun rememberRelease(metaId: String, stream: StreamItem, byHand: Boolean) {
        val now = Release.of(stream, byHand) ?: return
        val before = release(metaId)
        val hand = byHand || (before?.byHand == true && before.has(stream))
        prefs.edit().putString("rel:$metaId", now.copy(byHand = hand).toJson()).putInt("rel_said:$metaId", prefs.getInt("rel_said", 0)).apply()
    }

    /** The quality you changed to while watching, and in what. Only while the app runs: it has more to do with the connection you're on than with the show. */
    @Volatile private var changedTo: Pair<String, VideoQuality>? = null

    /** The quality to look for: the one you changed this show (or movie) to while watching, else your setting. */
    fun quality(metaId: String): QualityPref = changedTo?.takeIf { it.first == metaId }?.let { QualityPref.of(it.second) } ?: Core.settings.quality

    fun rememberQuality(metaId: String, quality: VideoQuality?) { if (metaId.isNotBlank() && quality != null) changedTo = metaId to quality }

    fun forgetQuality() { changedTo = null }

    /** You chose another quality in Settings: what you picked for a show before doesn't count any more. */
    fun qualitySaid() { forgetQuality(); prefs.edit().putInt("rel_said", prefs.getInt("rel_said", 0) + 1).apply() }

    /** [language] null means subtitles were turned off. */
    fun rememberSubtitles(metaId: String, language: String?) {
        val v = language?.takeIf { it.isNotBlank() && it != "und" } ?: if (language == null) OFF else return
        put(metaId, "sub:$metaId", v)
    }
}

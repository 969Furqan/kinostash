package app.kinostash.android.player

import app.kinostash.android.Core

/**
 * The audio and subtitle language you picked for a show (or movie), so its next episodes start
 * with the same ones, e.g. Japanese audio with English subtitles for one anime, the dub for another.
 */
object TrackMemory {
    /** Subtitles switched off for this show. */
    const val OFF = "off"

    private val prefs by lazy { Core.platform.prefs("track_memory") }

    fun audio(metaId: String): String? = prefs.getString("audio:$metaId", null)
    fun subtitles(metaId: String): String? = prefs.getString("sub:$metaId", null)

    fun rememberAudio(metaId: String, language: String?) {
        if (language.isNullOrBlank() || language == "und") return
        prefs.edit().putString("audio:$metaId", language).apply()
    }

    /** The playback speed you set for this show, or null for normal speed. */
    fun speed(metaId: String): Float? = prefs.getString("speed:$metaId", null)?.toFloatOrNull()?.let(::validSpeed)

    /** Normal speed (1×) forgets the setting. */
    fun rememberSpeed(metaId: String, speed: Float) {
        if (validSpeed(speed) == null) prefs.edit().remove("speed:$metaId").apply()
        else prefs.edit().putString("speed:$metaId", speed.toString()).apply()
    }

    /** A speed worth restoring: in range and not 1×. */
    fun validSpeed(v: Float): Float? = v.takeIf { it in 0.25f..4f && kotlin.math.abs(it - 1f) > 0.01f }

    /** [language] null means subtitles were turned off. */
    fun rememberSubtitles(metaId: String, language: String?) {
        val v = language?.takeIf { it.isNotBlank() && it != "und" } ?: if (language == null) OFF else return
        prefs.edit().putString("sub:$metaId", v).apply()
    }
}

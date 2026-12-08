package app.kinostash.android.player

/**
 * A crash inside the player's subtitle parsing (e.g. a subtitle line it can't decode). The player
 * reports these as a generic IO error that stops the video; since it's only the subtitles, the
 * caller retries once with subtitles off instead of showing an error.
 */
object SubtitleCrash {
    private val textPackages = listOf("androidx.media3.extractor.text.", "androidx.media3.exoplayer.text.")

    fun isSubtitleCrash(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(8).any { t ->
            t !is java.io.IOException && t.stackTrace.any { f -> textPackages.any { f.className.startsWith(it) } }
        }
}

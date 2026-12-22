package app.kinostash.android.player

import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs

/**
 * Buttons away from the screen: on headphones, a watch or in the car, a TV remote's, and the
 * assistant ("pause", "go forward two minutes"). They reach the player through Android's own media
 * session, which is on only while the player is on screen.
 */
class MediaButtons(private val a: PlayerActivity) {
    // Handy, but never a reason not to play.
    private val session: MediaSession? = runCatching { MediaSession(a, "Kinostash") }.getOrNull()

    private val buttons = object : MediaSession.Callback() {
        override fun onPlay() = a.play()
        override fun onPause() = a.pause()
        override fun onStop() = a.pause()
        override fun onSkipToNext() = a.pressedNext()
        override fun onSkipToPrevious() = a.pressedBack()
        override fun onFastForward() = a.pressedForward()
        override fun onRewind() = a.pressedBack()
        override fun onSeekTo(pos: Long) { a.skip.value?.appSeek(); a.seekTo(pos) }
    }

    init {
        session?.apply {
            setCallback(buttons, Handler(Looper.getMainLooper()))
            setPlaybackToLocal(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            // While the player is in front, its buttons and the volume keys belong to it.
            a.mediaController = controller
        }
    }

    /** Listen while the player is on screen. */
    fun on(active: Boolean) { session?.isActive = active }

    fun release() { session?.release() }

    private var title: String? = null
    private var length = -1L
    private var going: Boolean? = null
    private var rate = 0f
    private var position = 0L
    private var at = 0L

    /**
     * Say what's playing. [going]: playing, or about to (loading). [moving]: the picture runs right now.
     * Cheap to call often: only a real change is passed on.
     */
    fun update(going: Boolean, moving: Boolean, positionMs: Long, lengthMs: Long, speed: Float) {
        val s = session ?: return
        val req = a.req
        if (title != req.title || length != lengthMs) {
            title = req.title
            length = lengthMs
            s.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, req.label ?: req.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, req.metaName.takeIf { req.label != null })
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, req.metaName.ifBlank { req.title })
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, req.label)
                    .putString(MediaMetadata.METADATA_KEY_ART_URI, req.poster?.takeIf { it.startsWith("https://") })
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, if (lengthMs > 0) lengthMs else -1)
                    .build(),
            )
        }
        val now = SystemClock.elapsedRealtime()
        val r = if (moving) speed else 0f
        // Android counts on from the last report by itself; only a jump needs telling.
        val counted = position + ((now - at) * rate).toLong()
        if (going == this.going && r == rate && abs(counted - positionMs) < 1_500) return
        this.going = going; rate = r; position = positionMs; at = now
        s.setPlaybackState(
            PlaybackState.Builder().setActions(ACTIONS)
                .setState(if (going) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, positionMs, r, now).build(),
        )
    }

    private companion object {
        const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
    }
}

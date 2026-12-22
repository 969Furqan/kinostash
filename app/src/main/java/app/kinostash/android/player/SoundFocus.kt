package app.kinostash.android.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Shares the device's sound with other apps: music stops when a film starts, the film waits while the
 * phone rings or a call, an alarm or the assistant has the sound, and stops when you play something
 * elsewhere.
 *
 * During a call you can still press play: the film then plays along with it (friends who watch
 * together often talk on a call meanwhile), and the call isn't disturbed.
 */
class SoundFocus(
    context: Context,
    /** Another app needs the sound for a moment: wait while this is true, then carry on. */
    private val onHeld: (Boolean) -> Unit,
    /** Something else started playing: stop, as if you had pressed pause. */
    private val onTaken: () -> Unit,
    /** Be quieter while another app says something, such as directions (Android mostly does this itself). */
    private val onQuieter: (Boolean) -> Unit,
) {
    private enum class State { NONE, OURS, WAITING }

    private val audio = context.getSystemService(AudioManager::class.java)
    private var state = State.NONE
    /** The film started during a call: the sound is asked for once that's over. */
    private var owed = false
    private var callAt = 0L

    /** A call is going on: on the phone itself, or in an app like WhatsApp. */
    val inCall: Boolean get() = audio.mode >= AudioManager.MODE_IN_CALL

    /** The phone is ringing, or a call is going on. */
    val callOrRinging: Boolean get() = audio.mode >= AudioManager.MODE_RINGTONE

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setAcceptsDelayedFocusGain(true) // asked while it rings: ours once that's over
        .setOnAudioFocusChangeListener(::changed, Handler(Looper.getMainLooper()))
        .build()

    /**
     * The film is about to play. [asked]: you pressed play, which also ends waiting for another app
     * (unless the phone is ringing).
     */
    fun take(asked: Boolean) {
        if (state == State.OURS || (state == State.WAITING && !asked)) return
        // Asking for the sound in a call could silence the call: just play along.
        if (inCall) { owed = state == State.NONE; callAt = SystemClock.elapsedRealtime(); onHeld(false); return }
        owed = false
        when (audio.requestAudioFocus(request)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> { state = State.OURS; onHeld(false) }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> { state = State.WAITING; onHeld(true) }
            else -> { state = State.NONE; onHeld(false) } // refused: you asked for the film, so it plays
        }
    }

    /** Called now and then while the film plays: one that played along with a call shares the sound from its end on. */
    fun afterCall() {
        if (!owed) return
        val now = SystemClock.elapsedRealtime()
        if (inCall) callAt = now else if (now - callAt >= 1_000) take(asked = false) // (the call lets go of it a moment later)
    }

    /** The film is closed or out of sight: other apps can have the sound. */
    fun letGo() {
        owed = false
        if (state != State.NONE) audio.abandonAudioFocusRequest(request)
        state = State.NONE
        onQuieter(false)
        onHeld(false)
    }

    private fun changed(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> { state = State.OURS; onQuieter(false); onHeld(false) }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { state = State.WAITING; onHeld(true) }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> onQuieter(true)
            AudioManager.AUDIOFOCUS_LOSS -> {
                audio.abandonAudioFocusRequest(request)
                state = State.NONE
                onQuieter(false)
                onHeld(false)
                onTaken()
            }
        }
    }
}

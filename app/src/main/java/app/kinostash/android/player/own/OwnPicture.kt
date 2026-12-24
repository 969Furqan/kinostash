package app.kinostash.android.player.own

import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.kinostash.android.data.Look
import app.kinostash.android.data.VideoQuality

/**
 * Pictures the phone's chip can't decode, above all those with ten bits a colour: most donghua and much of today's anime
 * (HEVC), and a good deal of older anime (H.264). The processor does it, which takes more power and doesn't do for 4K everywhere.
 *
 * [leaveIt]: the device may well manage a format itself, so it goes first. [tooSlow]: this one can't keep up, whatever it leaves
 * out (said on the player's own thread, once a film).
 */
@UnstableApi
class OwnPicture(
    joiningMs: Long, handler: Handler?, listener: VideoRendererEventListener?, dropped: Int, private val leaveIt: (Format) -> Boolean, private val tooSlow: () -> Unit,
) : DecoderVideoRenderer(joiningMs, handler, listener, dropped) {
    private val screen = Screen()
    private var decoder: PictureDecoder? = null

    override fun getName() = "OwnPicture"

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
        if (!can(format)) C.FORMAT_UNSUPPORTED_TYPE
        else if (format.cryptoType != C.CRYPTO_TYPE_NONE) C.FORMAT_UNSUPPORTED_DRM
        else if (leaveIt(format)) C.FORMAT_EXCEEDS_CAPABILITIES
        else C.FORMAT_HANDLED,
        RendererCapabilities.ADAPTIVE_NOT_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED,
    )

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = PictureDecoder(format).also { decoder = it; pace = Pace() }
    override fun canReuseDecoder(name: String, old: Format, new: Format) =
        DecoderReuseEvaluation(name, old, new, if (old.initializationDataEquals(new)) DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION else DecoderReuseEvaluation.REUSE_RESULT_NO, if (old.initializationDataEquals(new)) 0 else DecoderReuseEvaluation.DISCARD_REASON_INITIALIZATION_DATA_CHANGED)

    override fun setDecoderOutputMode(mode: Int) = Unit
    override fun renderOutputBufferToSurface(picture: VideoDecoderOutputBuffer, surface: Surface) {
        try { screen.show(picture as Picture, surface) } catch (e: IllegalStateException) { throw DecoderException("Can't draw", e) } finally { picture.release() }
        lastShown = SystemClock.elapsedRealtime()
        paced(1, if (early > -LATE_US) 1 else 0)
    }

    // --- When it can't keep up ---

    private var early = 0L
    private var lastShown = 0L
    private var pace = Pace()

    // Far behind, what helps is the last key picture that's due already: that's looked for first. Without one a late picture is
    // shown now and then all the same, so that there's something. (By itself Media3 goes on showing late ones, further and further behind the sound.)
    override fun shouldForceRenderOutputBuffer(earlyUs: Long, sinceUs: Long): Boolean { early = earlyUs; return earlyUs in -FAR_US..-LATE_US && sinceUs > 100_000 }
    override fun shouldDropBuffersToKeyframe(earlyUs: Long, elapsedUs: Long) = earlyUs < -FAR_US
    override fun shouldDropOutputBuffer(earlyUs: Long, elapsedUs: Long): Boolean {
        early = earlyUs
        return earlyUs < -LATE_US && (earlyUs >= -FAR_US || SystemClock.elapsedRealtime() - lastShown < 250)
    }
    override fun updateDroppedBufferCounters(notDecoded: Int, decoded: Int) { super.updateDroppedBufferCounters(notDecoded, decoded); paced(notDecoded + decoded, 0) }
    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) { super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame); pace.again() }
    override fun onStarted() { super.onStarted(); pace.again() }

    private fun paced(pictures: Int, onTime: Int) {
        val was = pace.hurry
        pace.add(pictures, onTime, SystemClock.elapsedRealtime())
        if (pace.hurry != was) decoder?.hurry(pace.hurry)
        if (pace.hopeless) { pace.hopeless = false; tooSlow() }
    }

    /** Every two seconds: how many of the film's pictures were there in time, and what follows from it. */
    internal class Pace {
        /** The shortcuts it takes (see [PictureDecoder.hurry]): 0 none … 3 all. */
        var hurry = 0
            private set
        /** Even with all of them most come too late. (Once.) */
        var hopeless = false
        private var said = false
        private var pictures = 0
        private var onTime = 0
        private var since = 0L
        private var calm = 0
        private var bad = 0

        /** After a jump, or a pause: it has to get going first. */
        fun again() { pictures = 0; onTime = 0; since = 0; bad = 0 }

        fun add(n: Int, inTime: Int, now: Long) {
            if (since == 0L) since = now
            pictures += n; onTime += inTime
            if (now - since < WINDOW_MS || pictures < 10) return
            val good = onTime.toDouble() / pictures
            if (hurry == 3 && good < 0.5) { if (++bad == HOPELESS && !said) { said = true; hopeless = true } } else bad = 0
            if (good < 0.9) { calm = 0; hurry = minOf(3, hurry + if (good < 0.5) 3 else 1) }
            else if (good < 1) calm = 0
            else if (hurry > 0 && ++calm >= CALM) { calm = 0; hurry-- }
            pictures = 0; onTime = 0; since = now
        }

        private companion object {
            const val WINDOW_MS = 2_000L
            const val CALM = 5
            const val HOPELESS = 3
        }
    }

    override fun handleMessage(messageType: Int, message: Any?) {
        // (Whoever draws next, a chip's decoder for one, can't as long as this one holds on to the surface.)
        if (messageType == Renderer.MSG_SET_VIDEO_OUTPUT) screen.leave()
        super.handleMessage(messageType, message)
    }
    override fun onDisabled() { super.onDisabled(); decoder = null; screen.release() }
    override fun onReset() { super.onReset(); screen.release() }

    companion object {
        private const val LATE_US = 30_000L
        private const val FAR_US = 500_000L

        fun can(format: Format?): Boolean = Native.knows(PictureDecoder.kind(format?.sampleMimeType))

        /** Which copies that's good enough for: 4K is too much for a phone's processor. */
        fun can(l: Look): Boolean = l.quality != VideoQuality.P2160 && l.quality != VideoQuality.P1440 &&
            Native.knows(when (l.codec) { Look.Codec.AVC -> PictureDecoder.kind(MimeTypes.VIDEO_H264); Look.Codec.HEVC -> PictureDecoder.kind(MimeTypes.VIDEO_H265); else -> 0 })
    }
}

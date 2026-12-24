package app.kinostash.android.player.own

import android.os.Handler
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
 */
@UnstableApi
class OwnPicture(joiningMs: Long, handler: Handler?, listener: VideoRendererEventListener?, dropped: Int, /** The device may well manage: it goes first. */ private val leaveIt: (Format) -> Boolean, /** It can't keep up, whatever it leaves out. (Said on the player's own thread, once a film.) */ private val tooSlow: () -> Unit) :
    DecoderVideoRenderer(joiningMs, handler, listener, dropped) {
    private val screen = Screen()
    private var decoder: PictureDecoder? = null
    private var shown = 0
    private var late = 0
    private var hurry = 0
    private var calm = 0
    private var hopeless = 0

    override fun getName() = "OwnPicture"

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
        if (!can(format)) C.FORMAT_UNSUPPORTED_TYPE
        else if (format.cryptoType != C.CRYPTO_TYPE_NONE) C.FORMAT_UNSUPPORTED_DRM
        else if (leaveIt(format)) C.FORMAT_EXCEEDS_CAPABILITIES
        else C.FORMAT_HANDLED,
        RendererCapabilities.ADAPTIVE_NOT_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED,
    )

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = PictureDecoder(format).also { decoder = it; shown = 0; late = 0; hurry = 0; calm = 0; hopeless = 0 }
    override fun canReuseDecoder(name: String, old: Format, new: Format) =
        DecoderReuseEvaluation(name, old, new, if (old.initializationDataEquals(new)) DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION else DecoderReuseEvaluation.REUSE_RESULT_NO, if (old.initializationDataEquals(new)) 0 else DecoderReuseEvaluation.DISCARD_REASON_INITIALIZATION_DATA_CHANGED)

    override fun setDecoderOutputMode(mode: Int) = Unit
    override fun renderOutputBufferToSurface(picture: VideoDecoderOutputBuffer, surface: Surface) {
        try { screen.show(picture as Picture, surface) } catch (e: IllegalStateException) { throw DecoderException("Can't draw", e) } finally { picture.release() }
        pace(false)
    }
    override fun dropOutputBuffer(picture: VideoDecoderOutputBuffer) { super.dropOutputBuffer(picture); pace(true) }
    /** So far behind that it left out everything up to the next key picture. */
    override fun updateDroppedBufferCounters(notDecoded: Int, decoded: Int) { super.updateDroppedBufferCounters(notDecoded, decoded); if (notDecoded > 0) late = maxOf(late, WINDOW / 2) }

    /** Too many come too late: take shortcuts, one more at a time. Once it copes with ease again, one less. */
    private fun pace(dropped: Boolean) {
        if (dropped) late++ else shown++
        if (shown + late < WINDOW) return
        val next = when { late > WINDOW / 8 -> minOf(hurry + 1, 3); late == 0 && hurry > 0 && ++calm >= CALM -> hurry - 1; else -> hurry }
        if (late > 0) calm = 0
        if (hurry == 3 && late > WINDOW / 3) { if (++hopeless == HOPELESS) tooSlow() } else hopeless = minOf(hopeless, HOPELESS - 1)
        if (next != hurry) { hurry = next; calm = 0; decoder?.hurry(next) }
        shown = 0; late = 0
    }

    override fun handleMessage(messageType: Int, message: Any?) {
        // (Whoever draws next, a chip's decoder for one, can't as long as this one holds on to the surface.)
        if (messageType == Renderer.MSG_SET_VIDEO_OUTPUT) screen.leave()
        super.handleMessage(messageType, message)
    }
    override fun onDisabled() { super.onDisabled(); decoder = null; screen.release() }
    override fun onReset() { super.onReset(); screen.release() }

    companion object {
        private const val WINDOW = 48
        private const val CALM = 10
        private const val HOPELESS = 4

        fun can(format: Format?): Boolean = Native.knows(PictureDecoder.kind(format?.sampleMimeType))

        /** Which copies that's good enough for: 4K is too much for a phone's processor. */
        fun can(l: Look): Boolean = l.quality != VideoQuality.P2160 && l.quality != VideoQuality.P1440 &&
            Native.knows(when (l.codec) { Look.Codec.AVC -> PictureDecoder.kind(MimeTypes.VIDEO_H264); Look.Codec.HEVC -> PictureDecoder.kind(MimeTypes.VIDEO_H265); else -> 0 })
    }
}

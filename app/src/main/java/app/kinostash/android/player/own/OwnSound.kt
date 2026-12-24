package app.kinostash.android.player.own

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import java.nio.ByteBuffer

/**
 * Sound the phone has no decoder for: Dolby Digital (Plus), DTS, TrueHD. Most films from streaming services have
 * Dolby Digital Plus and nothing else, and many phones play those without a sound.
 */
@UnstableApi
class OwnSound(handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink) : DecoderAudioRenderer<SoundDecoder>(handler, listener, sink) {
    override fun getName() = "OwnSound"

    override fun supportsFormatInternal(format: Format): Int = when {
        !Native.knows(SoundDecoder.kind(format.sampleMimeType)) -> C.FORMAT_UNSUPPORTED_TYPE
        !sinkSupportsFormat(pcm(format.channelCount.takeIf { it > 0 } ?: 2, format.sampleRate.takeIf { it > 0 } ?: 48_000)) -> C.FORMAT_UNSUPPORTED_SUBTYPE
        format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
        else -> C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = SoundDecoder(format)
    override fun getOutputFormat(decoder: SoundDecoder): Format = pcm(decoder.channels, decoder.rate)

    private fun pcm(channels: Int, rate: Int) = Util.getPcmFormat(C.ENCODING_PCM_16BIT, channels, rate)
}

@UnstableApi
class SoundDecoder(format: Format) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>(arrayOfNulls(16), arrayOfNulls(16)) {
    private val at = Native.begin(kind(format.sampleMimeType), extra(format), format.channelCount, format.sampleRate)
    private var room = ROOM
    /** What came out last. (The file may say otherwise.) */
    @Volatile var channels = format.channelCount; private set
    @Volatile var rate = format.sampleRate; private set

    init {
        if (at == 0L) throw DecoderException("No decoder for ${format.sampleMimeType}")
        setInitialInputBufferSize(format.maxInputSize.takeIf { it > 0 } ?: 8_192)
    }

    override fun getName() = "ffmpeg"
    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer() = SimpleDecoderOutputBuffer(::releaseOutputBuffer)
    override fun createUnexpectedDecodeException(error: Throwable) = DecoderException("Unexpected decode error", error)

    override fun decode(input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean): DecoderException? {
        if (reset) Native.flush(at)
        val data = input.data!!
        val out: ByteBuffer = output.init(input.timeUs, room)
        val n = Native.sound(at, data, data.limit(), out)
        when {
            n > 0 -> { channels = Native.channels(at); rate = Native.rate(at); out.position(0); out.limit(n) }
            // (A damaged piece is a moment of silence, not the end of the film.)
            n == 0 || n == Native.BAD -> output.shouldBeSkipped = true
            n == Native.SMALL -> { room *= 2; output.shouldBeSkipped = true }
            else -> return DecoderException("The sound can't be decoded")
        }
        return null
    }

    override fun release() { super.release(); Native.close(at) }

    companion object {
        /** Enough for a piece of any of them, but the largest of ALAC's. */
        private const val ROOM = 1 shl 16

        fun kind(mime: String?): Int = when (mime) {
            MimeTypes.AUDIO_AC3 -> Native.AC3
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> Native.EAC3
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> Native.DTS
            MimeTypes.AUDIO_TRUEHD -> Native.TRUEHD
            MimeTypes.AUDIO_MPEG_L2 -> Native.MP2
            MimeTypes.AUDIO_ALAC -> Native.ALAC
            else -> 0
        }

        /** What the file says about the whole track. (FFmpeg wants ALAC's with its box around it.) */
        private fun extra(f: Format): ByteArray? {
            val said = f.initializationData.firstOrNull() ?: return null
            if (f.sampleMimeType != MimeTypes.AUDIO_ALAC) return null
            return ByteBuffer.allocate(12 + said.size).putInt(12 + said.size).putInt(0x616c6163).putInt(0).put(said).array()
        }
    }
}

package app.kinostash.android.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.kinostash.android.data.DeviceFormats
import app.kinostash.android.player.own.OwnPicture
import app.kinostash.android.player.own.OwnSound
import app.kinostash.android.player.styled.RetimedText
import app.kinostash.android.player.styled.StyledRenderer
import app.kinostash.android.player.styled.StyledSubtitles

/**
 * What plays a film. Its picture and sound are the device's own to decode; where it can't, the app does ([OwnPicture], [OwnSound]).
 *
 * Subtitles: ASS ones are drawn as they were made ([styled]), all others by Media3, [laterMs] later. That with
 * "legacy" decoding enabled: Media3 parses most subtitles while extracting, but some reach the text renderer
 * unparsed (ASS when it isn't to keep its look, for one); without it the player fails with ERROR_CODE_FAILED_RUNTIME_CHECK.
 */
@UnstableApi
class KinostashRenderers(context: Context, private val styled: StyledSubtitles, private val tooSlow: () -> Unit, private val laterMs: () -> Int) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
    }

    // (Of two that can play something equally well, the first one does; one that surely can goes before one that may not.)
    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, selector: MediaCodecSelector, enableDecoderFallback: Boolean,
        handler: Handler, listener: VideoRendererEventListener, joiningMs: Long, out: ArrayList<Renderer>,
    ) {
        val by = MediaCodecVideoRenderer.Builder(context).setCodecAdapterFactory(codecAdapterFactory).setMediaCodecSelector(selector).setAllowedJoiningTimeMs(joiningMs)
            .setEnableDecoderFallback(enableDecoderFallback).setEventHandler(handler).setEventListener(listener).setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        out += object : MediaCodecVideoRenderer(by) {
            // What the device said it could and couldn't isn't tried again.
            override fun supportsFormat(selector: MediaCodecSelector, format: Format): Int =
                if (OwnPicture.can(format) && Decoders.look(format)?.let(DeviceFormats::hasFailed) == true) RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES) else super.supportsFormat(selector, format)
        }
        out += OwnPicture(joiningMs, handler, listener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY, { Decoders.may(context, it) }, tooSlow)
    }

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, selector: MediaCodecSelector, enableDecoderFallback: Boolean,
        sink: AudioSink, handler: Handler, listener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(context, extensionRendererMode, selector, enableDecoderFallback, sink, handler, listener, out)
        out += OwnSound(handler, listener, sink)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        out.add(StyledRenderer(styled)) // (of two that can show the same subtitles, the first one does)
        out.add(RetimedText(TextRenderer(output, outputLooper).apply { experimentalSetLegacyDecodingEnabled(true) }, laterMs))
    }
}

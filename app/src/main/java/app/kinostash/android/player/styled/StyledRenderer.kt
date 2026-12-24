package app.kinostash.android.player.styled

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextRenderer

/** Hands the film's own ASS subtitles to [subtitles], line by line as they're read. (When that can't draw them, Media3's own renderer shows their words.) */
@UnstableApi
internal class StyledRenderer(private val subtitles: StyledSubtitles) : BaseRenderer(C.TRACK_TYPE_TEXT) {
    private val line = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
    private var ended = false

    init { subtitles.changed = ::onRendererCapabilitiesChanged }

    override fun getName() = "StyledRenderer"

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
        if (format.sampleMimeType == MimeTypes.TEXT_SSA && subtitles.can) C.FORMAT_HANDLED
        else if (MimeTypes.isText(format.sampleMimeType)) C.FORMAT_UNSUPPORTED_SUBTYPE else C.FORMAT_UNSUPPORTED_TYPE,
    )

    override fun onStreamChanged(formats: Array<Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        ended = false
        begin(formats[0])
    }

    // (What it's like: the second of two parts; the first says how a line is laid out, and that's always the same.)
    private fun begin(f: Format) = subtitles.begin(f.initializationData.getOrNull(1) ?: f.initializationData.lastOrNull() ?: ByteArray(0), f.customData as? FilmFonts)

    /** (After a jump the lines there were stay: those that come again are known.) */
    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) { ended = false }

    override fun onDisabled() = subtitles.end()

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // All that's here already: they're drawn when it's their time.
        while (!ended) {
            line.clear()
            when (readSource(formatHolder, line, 0)) {
                C.RESULT_FORMAT_READ -> continue // (the one it began with)
                C.RESULT_BUFFER_READ -> {
                    if (line.isEndOfStream) { ended = true; return }
                    line.flip()
                    val d = line.data ?: continue
                    val length = length(d.array(), d.arrayOffset(), d.limit()) ?: continue
                    subtitles.line(d.array().copyOfRange(d.arrayOffset() + BEFORE, d.arrayOffset() + d.limit()), (line.timeUs - streamOffsetUs + 500) / 1000, length)
                }
                else -> return
            }
        }
    }

    override fun isReady() = true
    override fun isEnded() = ended

    internal companion object {
        /** Media3 puts "Dialogue: 0:00:00:00,0:00:02:30," before each line, with how long it stays as its end; the time is the sample's. */
        private const val BEFORE = 32
        private const val END = 21

        /** That length, in ms. */
        fun length(b: ByteArray, from: Int, size: Int): Long? {
            if (size <= BEFORE || b[from + BEFORE - 1] != ','.code.toByte()) return null
            val (h, m, s, cs) = String(b, from + END, BEFORE - 1 - END, Charsets.US_ASCII).split(':').map { it.toLongOrNull() ?: return null }.takeIf { it.size == 4 } ?: return null
            return ((h * 60 + m) * 60 + s) * 1000 + cs * 10
        }
    }
}

/** Media3's renderer for all the other subtitles in films, [laterMs] later (or earlier, when that's below zero). */
@UnstableApi
internal class RetimedText(private val text: TextRenderer, private val laterMs: () -> Int) : Renderer by text {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = text.render(positionUs - laterMs() * 1000L, elapsedRealtimeUs)

    /** (A line that would stay longer than the film doesn't keep the film from ending.) */
    override fun isEnded() = text.isEnded || text.hasReadStreamToEnd()

    // (Those that have something to say by themselves in the interface: Kotlin doesn't hand them on.)
    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long) = text.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
    override fun supportsResetPositionWithoutKeyFrameReset(positionUs: Long) = text.supportsResetPositionWithoutKeyFrameReset(positionUs)
    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) = text.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    override fun enableMayRenderStartOfStream() = text.enableMayRenderStartOfStream()
    override fun release() = text.release()
}

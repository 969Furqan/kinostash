package app.kinostash.android.player.styled

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextRenderer

/** Media3's renderer for all the other subtitles in films, [laterMs] later (or earlier, when that's below zero). */
@UnstableApi
internal class RetimedText(private val text: TextRenderer, private val laterMs: () -> Int) : Renderer by text {
    private var lately: Lately? = null

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // (It reads one line each time. All that's here is read at once: after a jump, or when they're to come earlier, they're known then.)
        var n = 0
        do {
            val before = lately?.count
            text.render(positionUs - laterMs() * 1000L, elapsedRealtimeUs)
        } while (lately?.count != before && ++n < 200)
    }

    /** (A line that would stay longer than the film doesn't keep the film from ending.) */
    override fun isEnded() = text.isEnded || text.hasReadStreamToEnd()

    override fun enable(
        configuration: RendererConfiguration, formats: Array<Format>, stream: SampleStream, positionUs: Long, joining: Boolean, mayRenderStartOfStream: Boolean,
        startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId,
    ) = text.enable(configuration, formats, reading(formats, stream), positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)

    override fun replaceStream(formats: Array<Format>, stream: SampleStream, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) =
        text.replaceStream(formats, reading(formats, stream), startPositionUs, offsetUs, mediaPeriodId)

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) { lately?.jumped(); text.resetPosition(positionUs, sampleStreamIsResetToKeyFrame) }
    override fun disable() { text.disable(); lately = null }

    /** (The player asks whether it's still the one it gave.) */
    override fun getStream(): SampleStream? = lately?.stream ?: text.stream

    private fun reading(formats: Array<Format>, stream: SampleStream): SampleStream {
        // (Not those of TV channels: what one of their pieces says depends on the ones before.)
        lately = if (formats[0].sampleMimeType in LINES) Lately(stream, formats[0]) { laterMs() * 1000L } else null
        return lately ?: stream
    }

    // (Those that have something to say by themselves in the interface: Kotlin doesn't hand them on.)
    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long) = text.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
    override fun supportsResetPositionWithoutKeyFrameReset(positionUs: Long) = text.supportsResetPositionWithoutKeyFrameReset(positionUs)
    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) = text.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    override fun enableMayRenderStartOfStream() = text.enableMayRenderStartOfStream()
    override fun release() = text.release()

    private companion object { val LINES = setOf(MimeTypes.APPLICATION_MEDIA3_CUES, MimeTypes.TEXT_SSA) }
}

/**
 * A track's lines, and those read lately once more: after a jump the player reads on from where you are, but when subtitles are to come
 * [laterUs] later, the ones from just before that are to be seen there.
 */
@UnstableApi
internal class Lately(val stream: SampleStream, private val format: Format, private val laterUs: () -> Long) : SampleStream {
    /** What kind of track it is has been said. (The stream itself says so only to the first one that reads it, and Media3's renderer waits for it.) */
    private var said = false
    private class Line(val timeUs: Long, val flags: Int, val data: ByteArray)

    private val read = ArrayDeque<Line>()
    private var size = 0
    private var jumped = false
    /** What's to be read next, before the stream goes on. */
    private val again = ArrayDeque<Line>()
    /** How many lines were read so far. */
    var count = 0
        private set

    fun jumped() { jumped = true; again.clear() }

    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
        val plain = readFlags and (SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA or SampleStream.FLAG_REQUIRE_FORMAT) == 0
        if (!said) { said = true; formatHolder.format = format; return C.RESULT_FORMAT_READ }
        if (plain) again.removeFirstOrNull()?.let { count++; return give(it, buffer) }
        val result = stream.readData(formatHolder, buffer, readFlags)
        if (!plain || result != C.RESULT_BUFFER_READ) return result
        count++
        val now = if (buffer.isEndOfStream) null else keep(buffer)
        if (!jumped) return result
        jumped = false
        // The first one after a jump: those from before it are to come first.
        val until = now?.timeUs ?: return result
        val before = read.filter { it.timeUs < until && it.timeUs > until - laterUs() - LONGEST_US }
        if (laterUs() <= 0 || before.isEmpty()) return result
        again.addAll(before); again.add(now)
        buffer.clear()
        return give(again.removeFirst(), buffer)
    }

    private fun give(l: Line, to: DecoderInputBuffer): Int {
        to.setFlags(l.flags); to.timeUs = l.timeUs
        to.ensureSpaceForWrite(l.data.size); to.data!!.put(l.data)
        return C.RESULT_BUFFER_READ
    }

    private fun keep(b: DecoderInputBuffer): Line {
        val d = b.data?.duplicate()?.apply { flip() }
        val l = Line(b.timeUs, (if (b.isKeyFrame) C.BUFFER_FLAG_KEY_FRAME else 0) or (if (b.isLastSample) C.BUFFER_FLAG_LAST_SAMPLE else 0), ByteArray(d?.remaining() ?: 0).also { d?.get(it) })
        val at = read.binarySearchBy(l.timeUs) { it.timeUs }
        // (After a jump back they come again.)
        if (at >= 0 && read.any { it.timeUs == l.timeUs && it.data.contentEquals(l.data) }) return l
        read.add(if (at >= 0) at + 1 else -at - 1, l); size += l.data.size
        while (read.size > 1 && (size > MOST || read.first().timeUs < read.last().timeUs - KEPT_US)) size -= (if (l.timeUs == read.first().timeUs && read.size > 1) read.removeLast() else read.removeFirst()).data.size
        return l
    }

    override fun isReady() = again.isNotEmpty() || stream.isReady
    override fun maybeThrowError() = stream.maybeThrowError()
    override fun skipData(positionUs: Long): Int = stream.skipData(positionUs)

    private companion object {
        /** Hardly any line stays longer than this. */
        const val LONGEST_US = 10_000_000L
        const val KEPT_US = 180_000_000L
        const val MOST = 4 * 1024 * 1024
    }
}

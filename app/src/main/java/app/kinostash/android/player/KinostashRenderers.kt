package app.kinostash.android.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import app.kinostash.android.player.styled.RetimedText
import app.kinostash.android.player.styled.StyledRenderer
import app.kinostash.android.player.styled.StyledSubtitles

/**
 * Subtitles: ASS ones are drawn as they were made ([styled]), all others by Media3, [laterMs] later. That with
 * "legacy" decoding enabled: Media3 parses most subtitles while extracting, but some reach the text renderer
 * unparsed (ASS when it isn't to keep its look, for one); without it the player fails with ERROR_CODE_FAILED_RUNTIME_CHECK.
 */
@UnstableApi
class KinostashRenderers(context: Context, private val styled: StyledSubtitles, private val laterMs: () -> Int) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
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

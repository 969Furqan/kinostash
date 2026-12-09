package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.kinostash.android.Core
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A colour taken from a title's artwork, for its page: the most vivid hue that covers a fair part
 * of the poster, lifted to a brightness that reads on the dark background. Grey or black artwork
 * gives none (the page keeps your accent colour).
 */
object TitleTint {
    private const val W = 24
    private const val H = 36
    private val cache = java.util.Collections.synchronizedMap(HashMap<String, Color?>())

    /** [pixels] as ARGB ints. */
    fun pick(pixels: IntArray): Color? {
        val buckets = 12
        val weight = FloatArray(buckets); val r = FloatArray(buckets); val g = FloatArray(buckets); val b = FloatArray(buckets)
        var counted = 0
        for (p in pixels) {
            if ((p ushr 24) < 128) continue
            counted++
            val pr = (p shr 16) and 0xFF; val pg = (p shr 8) and 0xFF; val pb = p and 0xFF
            val max = maxOf(pr, pg, pb); val min = minOf(pr, pg, pb)
            val v = max / 255f
            val sat = if (max == 0) 0f else (max - min).toFloat() / max
            if (sat < 0.25f || v < 0.2f) continue
            val hue = hueOf(pr, pg, pb, max, min)
            val i = ((hue / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
            val w = sat * v
            weight[i] += w; r[i] += pr * w; g[i] += pg * w; b[i] += pb * w
        }
        if (counted == 0) return null
        // A colour often straddles two neighbouring hue buckets (yellow at 55-65°): score each
        // bucket together with its neighbours, and average the colour over all three.
        fun around(i: Int) = listOf((i + buckets - 1) % buckets, i, (i + 1) % buckets)
        val best = weight.indices.maxBy { i -> around(i).sumOf { weight[it].toDouble() } }
        val w = around(best).sumOf { weight[it].toDouble() }.toFloat()
        // Too little colour to be the poster's character (mostly grey/black art): no tint.
        if (w < counted * 0.04f) return null
        val cr = (around(best).sumOf { r[it].toDouble() } / w).toInt()
        val cg = (around(best).sumOf { g[it].toDouble() } / w).toInt()
        val cb = (around(best).sumOf { b[it].toDouble() } / w).toInt()
        val max = maxOf(cr, cg, cb); val min = minOf(cr, cg, cb)
        val hue = hueOf(cr, cg, cb, max, min)
        val sat = if (max == 0) 0f else (max - min).toFloat() / max
        // Bright and colourful enough for a button, never neon.
        return Color.hsv(hue, sat.coerceIn(0.45f, 0.8f), 0.93f)
    }

    private fun hueOf(r: Int, g: Int, b: Int, max: Int, min: Int): Float {
        val d = (max - min).toFloat().takeIf { it > 0 } ?: return 0f
        val h = when (max) {
            r -> ((g - b) / d) % 6f
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        return if (h < 0) h + 360f else h
    }

    /** The tint for [url] (null while loading, when off, or when the art has no clear colour). */
    @Composable
    fun remember(url: String?): Color? {
        if (url == null || !Appearance.titleTint) return null
        val ctx = LocalPlatformContext.current
        var tint by androidx.compose.runtime.remember(url) { mutableStateOf(cache[url]) }
        LaunchedEffect(url) {
            if (cache.containsKey(url)) { tint = cache[url]; return@LaunchedEffect }
            val picked = runCatching {
                val req = Core.platform.readableImage(ImageRequest.Builder(ctx).data(url).size(W * 4, H * 4)).build()
                val result = SingletonImageLoader.get(ctx).execute(req) as? SuccessResult ?: return@runCatching null
                withContext(Dispatchers.Default) {
                    val painter = result.image.asPainter(ctx)
                    val bmp = ImageBitmap(W, H)
                    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(bmp), Size(W.toFloat(), H.toFloat())) {
                        with(painter) { draw(size) }
                    }
                    val px = IntArray(W * H)
                    bmp.readPixels(px)
                    pick(px)
                }
            }.getOrNull()
            cache[url] = picked
            tint = picked
        }
        return tint
    }
}

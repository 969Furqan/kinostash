package app.kinostash.android.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A soft highlight that sweeps across a placeholder, so a loading page reads as "on its way"
 * rather than empty. The sweep is slow and faint on purpose.
 */
fun Modifier.shimmer(): Modifier = composed {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "sweep")
    drawWithContent {
        drawContent()
        val w = size.width.coerceAtLeast(1f)
        val centre = x * w
        drawRect(
            Brush.linearGradient(
                0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.07f), 1f to Color.Transparent,
                start = Offset(centre - w * 0.4f, 0f), end = Offset(centre + w * 0.4f, size.height * 0.3f),
            ),
        )
    }
}

/** A rounded grey block for skeleton layouts. */
@Composable
fun Bone(modifier: Modifier, radius: Dp = 8.dp) {
    Box(modifier.clip(RoundedCornerShape(radius)).background(Surface2).shimmer())
}

/**
 * The shape of a title's page while it loads: backdrop, title, details, buttons and a few lines
 * of description, in the places the real page puts them. [wide] is the Windows layout
 * (info on the left over the backdrop); otherwise the phone's stacked layout.
 */
@Composable
fun DetailSkeleton(wide: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().semantics { contentDescription = "Loading" }) {
        if (wide) {
            Box(Modifier.fillMaxSize().background(Surface1).shimmer())
            Column(Modifier.padding(start = 40.dp, top = 56.dp).width(460.dp)) {
                Bone(Modifier.fillMaxWidth(0.75f).height(40.dp))
                Spacer(Modifier.height(16.dp))
                Bone(Modifier.fillMaxWidth(0.5f).height(16.dp), 6.dp)
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Bone(Modifier.width(150.dp).height(44.dp), 22.dp)
                    Bone(Modifier.width(120.dp).height(44.dp), 22.dp)
                }
                Spacer(Modifier.height(28.dp))
                listOf(1f, 0.96f, 0.9f, 0.6f).forEach { Bone(Modifier.fillMaxWidth(it).height(14.dp), 6.dp); Spacer(Modifier.height(10.dp)) }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(Surface1).shimmer())
                Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                    Bone(Modifier.fillMaxWidth(0.7f).height(28.dp))
                    Spacer(Modifier.height(12.dp))
                    Bone(Modifier.fillMaxWidth(0.45f).height(14.dp), 6.dp)
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Bone(Modifier.weight(1f).height(48.dp), 24.dp)
                        Bone(Modifier.width(48.dp).height(48.dp), 24.dp)
                    }
                    Spacer(Modifier.height(24.dp))
                    listOf(1f, 0.95f, 0.88f, 0.55f).forEach { Bone(Modifier.fillMaxWidth(it).height(13.dp), 6.dp); Spacer(Modifier.height(9.dp)) }
                }
            }
        }
    }
}

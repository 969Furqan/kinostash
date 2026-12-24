package app.kinostash.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.player.Glances

/** What the film shows at the place you're about to go to, as far as that's known by now, and [time], when that is. */
@Composable
fun GlanceCard(glances: Glances, time: String?, width: Dp, modifier: Modifier = Modifier) {
    val g = glances.now.value; val shape = glances.shape.value
    if (g == null && shape == null && time == null) return
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        val round = RoundedCornerShape(8.dp)
        // (The room stays while the next one is on its way, so that nothing jumps about.)
        if (shape != null) Box(Modifier.width(if (shape < 1.2f) width * 0.6f else width).aspectRatio(shape).clip(round).background(Color(0xCC15161B)).border(1.dp, Color(0x59FFFFFF), round)) {
            if (g != null) Image(g.picture, null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium)
        }
        if (time != null) Text(
            time, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            modifier = Modifier.padding(top = 5.dp).background(Color(0xE6101114), RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

/**
 * Puts [card] above a bar, over the place at [at] (0 to 1) of it, but no further to the sides than [beyond] the bar's own ends.
 * It takes no room itself. [ends]: how far from the bar's ends its first and last place are.
 */
@Composable
fun AboveBar(at: Float, ends: Dp, beyond: Dp, gap: Dp, modifier: Modifier = Modifier, card: @Composable () -> Unit) = Layout(card, modifier) { all, room ->
    val p = all.firstOrNull()?.measure(Constraints())
    val w = room.maxWidth
    layout(w, 0) {
        if (p != null) {
            val x = ends.toPx() + (w - 2 * ends.toPx()) * at - p.width / 2f
            val most = w + beyond.toPx() - p.width
            p.place((if (most < -beyond.toPx()) (w - p.width) / 2f else x.coerceIn(-beyond.toPx(), most)).toInt(), -p.height - gap.roundToPx())
        }
    }
}

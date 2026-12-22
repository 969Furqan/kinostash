package app.kinostash.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.MetaDetail
import kotlinx.coroutines.delay

/** Where loading has got to, as steps the loading screen can show. */
object LoadStage {
    /** The steps for this kind of source: a torrent has to find peers first; a file on the device only opens. */
    fun steps(torrent: Boolean, local: Boolean): List<String> = when {
        local -> listOf("Opening")
        torrent -> listOf("Connecting", "Finding peers", "Buffering")
        else -> listOf("Connecting", "Buffering")
    }

    /** Which of [steps] the player's [status] line means (no status while loading = buffering, the last step). */
    fun of(status: String?, steps: List<String>): Int {
        val s = status?.lowercase() ?: return steps.lastIndex
        val peersStep = steps.indexOf("Finding peers").coerceAtLeast(0)
        return when {
            "buffer" in s || "paused" in s -> steps.lastIndex
            // Data is arriving ("22 connected · 32 KB/s"): that's filling the buffer, not connecting.
            Regex("""\d+ connected ·""").containsMatchIn(s) -> steps.lastIndex
            "peers" in s || "sharing" in s || "people" in s || "waiting for data" in s || "reconnecting" in s -> peersStep
            else -> 0
        }
    }

    /** How far the curtain is open, 0..1: a little at the start, almost fully at the last step. */
    fun opening(stage: Int, count: Int): Float = 0.25f + 0.6f * (stage + 1) / count.coerceAtLeast(1)

    /** Things worth reading while you wait, from the title's details. */
    fun facts(meta: MetaDetail?, resumeMs: Long): List<String> {
        val out = mutableListOf<String>()
        if (resumeMs > 60_000) out += "Picking up at ${clock(resumeMs)}"
        if (meta != null) {
            listOfNotNull(meta.releaseInfo, meta.runtime, meta.genres.take(3).joinToString(", ").ifBlank { null })
                .joinToString(" · ").takeIf { it.isNotBlank() }?.let { out += it }
            meta.imdbRating?.takeIf { it.isNotBlank() }?.let { out += "★ $it on IMDb" }
            if (meta.director.isNotEmpty()) out += "Directed by " + meta.director.take(2).joinToString(" & ")
            if (meta.cast.isNotEmpty()) out += "With " + meta.cast.take(3).joinToString(", ")
        }
        return out
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}

/**
 * The loading screen: the title's artwork drifting slowly behind a cinema curtain (letterbox bars)
 * that opens a little more with each step (connecting, finding peers, buffering) until the picture
 * takes over. The steps are named, and facts about the title rotate underneath while you wait.
 */
@Composable
fun CinemaLoader(
    art: String?,
    logo: String?,
    name: String,
    label: String?,
    steps: List<String>,
    stage: Int,
    status: String?,
    facts: List<String>,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val glow = rememberInfiniteTransition(label = "loader")
    val drift by glow.animateFloat(1f, 1.12f, infiniteRepeatable(tween(18_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift")
    val pulse by glow.animateFloat(0.25f, 0.9f, infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    val open by animateFloatAsState(LoadStage.opening(stage, steps.size), spring(stiffness = 40f), label = "open")
    var fact by remember(facts) { mutableIntStateOf(0) }
    LaunchedEffect(facts) { while (facts.size > 1) { delay(3_800); fact = (fact + 1) % facts.size } }

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        if (art != null) coil3.compose.AsyncImage(
            art, null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = drift; scaleY = drift; alpha = 0.6f },
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x66000000), Color(0x99000000), Color(0x66000000)))))

        // The curtain: black bars that draw back as loading gets further, with light leaking at the edge.
        val bar = maxHeight * ((1f - open) / 2f)
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(bar).background(Color.Black))
            Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, Accent.copy(alpha = pulse), Color.Transparent))))
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, Accent.copy(alpha = pulse), Color.Transparent))))
            Box(Modifier.fillMaxWidth().height(bar).background(Color.Black))
        }

        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 32.dp).widthIn(max = 640.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (logo != null) coil3.compose.AsyncImage(logo, name, contentScale = ContentScale.Fit, modifier = Modifier.heightIn(max = 84.dp).widthIn(max = 340.dp))
            else Text(name, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            label?.let { Text(it, color = Color(0xFFDDE0E6).orWhiteInContrast, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)) }
            Spacer(Modifier.height(22.dp))
            // The steps, named: done ones in the accent colour, the current one pulsing.
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                steps.forEachIndexed { i, step ->
                    val color = when {
                        i < stage -> Accent
                        i == stage -> Color.White
                        else -> Color.White.copy(alpha = 0.35f)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(8.dp).clip(CircleShape)
                                .background(if (i == stage) Accent.copy(alpha = pulse) else if (i < stage) Accent else Color.White.copy(alpha = 0.25f)),
                        )
                        Text(step, color = color, fontSize = 13.sp, fontWeight = if (i == stage) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
            // A status that says more than the step (a retry, a subtitle problem) shows under it.
            status?.takeIf { s -> steps.none { s.lowercase().startsWith(it.lowercase()) } && !s.startsWith("Loading") }?.let {
                Text(it, color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(18.dp))
            Box(Modifier.height(22.dp), contentAlignment = Alignment.Center) {
                if (facts.isNotEmpty()) AnimatedContent(fact, transitionSpec = { fadeIn(tween(600)) togetherWith fadeOut(tween(600)) }, label = "fact") { i ->
                    Text(facts[i % facts.size], color = Color(0xFFC9CDD6).orWhiteInContrast, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
            if (onCancel != null) TextButton(onClick = onCancel, modifier = Modifier.padding(top = 10.dp)) { Text("Cancel", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

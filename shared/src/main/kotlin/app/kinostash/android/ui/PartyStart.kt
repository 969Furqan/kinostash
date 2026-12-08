package app.kinostash.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.groups.PartySession

/**
 * The start of a watch party: while everyone loads, a card says how many are ready and who
 * it's waiting for; then a 3-2-1 countdown (a ring sweeping like a film leader) and everyone
 * starts at the same moment.
 */
@Composable
fun BoxScope.PartyStartOverlay(s: PartySession) {
    val lobby by s.lobby.collectAsState()
    val count by s.countdown.collectAsState()
    val status by s.status.collectAsState()
    PartyStartView(lobby, count, s.isHost)
    // Someone is buffering: say who the party is waiting for, on screen (not only in the top bar).
    status?.takeIf { lobby == null && count == null && it.startsWith("Waiting for") }?.let { PartyWaitingPill(it) }
}

@Composable
fun BoxScope.PartyWaitingPill(text: String) {
    androidx.compose.foundation.layout.Row(
        Modifier.align(Alignment.TopCenter).padding(top = 72.dp).clip(RoundedCornerShape(50)).background(Color(0xDD101218))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
        Text("  $text", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BoxScope.PartyStartView(l: PartySession.LobbyState?, n: Int?, host: Boolean) {
    if (n != null) {
        Box(Modifier.fillMaxSize().background(Color(0xD9000000)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                    // The ring sweeps once per second, like an old film countdown.
                    val sweep = remember(n) { Animatable(0f) }
                    LaunchedEffect(n) { sweep.animateTo(1f, tween(1_000, easing = LinearEasing)) }
                    val accent = Accent
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(Color.White.copy(alpha = 0.15f), style = Stroke(6.dp.toPx()))
                        drawArc(accent, -90f, 360f * sweep.value, false, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                    }
                    AnimatedContent(n, transitionSpec = { (scaleIn(initialScale = 1.6f) + fadeIn()) togetherWith fadeOut() }, label = "count") { v ->
                        Text("$v", color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Black)
                    }
                }
                Text("Starting together", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
            }
        }
    } else if (l != null) {
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 72.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xDD101218))
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Getting everyone ready", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "${l.ready} of ${l.total} ready" + (if (l.waitingFor.isNotEmpty()) " · waiting for ${l.waitingFor.take(3).joinToString(", ")}" else ""),
                color = Accent, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                if (host) "Starts by itself when everyone's ready" else "The video starts for everyone at once",
                color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

package app.kinostash.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.PlaybackProblem
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.OfflineDownloads

/** A playback failure in plain words, with the buttons that help; the raw code is one tap away. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ProblemView(p: PlaybackProblem, onFix: (PlaybackProblem.Fix) -> Unit, modifier: Modifier = Modifier, fixes: List<PlaybackProblem.Fix> = p.fixes) {
    var details by remember(p) { mutableStateOf(false) }
    Column(modifier.widthIn(max = 520.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(p.title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(p.detail, color = Color(0xFFD9DCE3), fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
        p.repairs?.let { RepairProgress(it) }
        Spacer(Modifier.height(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            fixes.forEachIndexed { i, f ->
                if (i == 0) Button(onClick = { onFix(f) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1C1300))) { Text(f.label, maxLines = 1) }
                else OutlinedButton(onClick = { onFix(f) }) { Text(f.label, color = Color.White, maxLines = 1) }
            }
        }
        TextButton(onClick = { details = !details }) {
            Text(if (details) p.code else "Details", color = Color(0xFF9AA0AA), fontSize = 12.sp, textAlign = TextAlign.Center)
        }
    }
}

/** How far the repair is that the player waits for, and how long it still takes. */
@Composable
private fun RepairProgress(id: String) {
    val all by OfflineDownloads.store.items.collectAsState()
    val d = all.firstOrNull { it.id == id && it.repair } ?: return
    val m = d.mending
    Spacer(Modifier.height(14.dp))
    m?.percent?.let { GlidingBar(it / 100f, Accent, Color(0x33FFFFFF), Modifier.width(280.dp).height(4.dp).clip(RoundedCornerShape(2.dp))); Spacer(Modifier.height(8.dp)) }
    Text(
        if (m != null) "${DownloadStatusText.verb(m)}: ${DownloadStatusText.mending(m.copy(speed = 0)).replaceFirstChar { it.lowercase() }}" else DownloadStatusText.damage(d).orEmpty(),
        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
    )
}

/** Under the title in the player, while the download that's on ([id]) is being repaired: how long that still takes. */
@Composable
fun RepairLine(id: String?) {
    if (id == null) return // (it streams)
    val words by OfflineDownloads.store.items.collectDerived(id) { all -> all.firstOrNull { it.id == id }?.let(DownloadStatusText::whileItPlays) }
    words?.let { Text(it, color = Accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

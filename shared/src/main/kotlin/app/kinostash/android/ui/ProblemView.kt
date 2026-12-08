package app.kinostash.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.PlaybackProblem

/** A playback failure in plain words, with the buttons that help; the raw code is one tap away. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ProblemView(p: PlaybackProblem, onFix: (PlaybackProblem.Fix) -> Unit, modifier: Modifier = Modifier, fixes: List<PlaybackProblem.Fix> = p.fixes) {
    var details by remember(p) { mutableStateOf(false) }
    Column(modifier.widthIn(max = 520.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(p.title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(p.detail, color = Color(0xFFD9DCE3), fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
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

package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.DataUse
import app.kinostash.android.player.MobileData

/** The question that comes once, when something is played on mobile data for the first time: how much it may take, with what that means for this film. */
@Composable
fun MobileDataQuestion() {
    DisposableEffect(Unit) { MobileData.hosts.incrementAndGet(); onDispose { MobileData.hosts.decrementAndGet() } }
    val q = MobileData.question ?: return
    AlertDialog(
        onDismissRequest = { MobileData.answer(null) }, containerColor = Surface1,
        title = { Text("You're on ${Core.platform.meteredName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("How much may films and shows take without Wi‑Fi? You can change it in Settings → General.", color = Muted, fontSize = 14.sp)
                q.offers.forEach { o ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Surface2).clickable { MobileData.answer(o.use) }.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(o.use.label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(o.copy?.let { "This one: " + MobileData.about(it) } ?: o.use.hint, color = Muted, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { MobileData.answer(null) }) { Text("Don't play it now", color = Muted, maxLines = 1) } },
    )
}

/** Settings → General: the same choice. */
@Composable
internal fun MobileDataSection() {
    var use by remember { mutableStateOf(Core.settings.mobileData ?: DataUse.AS_ON_WIFI) }
    val phone = Core.platform.runsWhenClosed
    Section(if (phone) "On mobile data" else "On a metered connection") {
        Text(
            if (phone) "How much films and shows may take without Wi‑Fi. Play and the next episode choose a copy that fits, and nothing of a torrent is passed on to others."
            else "How much films and shows may take when Windows says the connection is metered, as with a phone's hotspot. Play and the next episode choose a copy that fits, " +
                "a torrent is fetched a few minutes ahead instead of all at once, and nothing of it is passed on to others.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(DataUse.entries.map { it to it.label }, use) { use = it; Core.settings.mobileData = it }
        Text(use.hint, color = Muted, fontSize = 12.sp)
    }
}

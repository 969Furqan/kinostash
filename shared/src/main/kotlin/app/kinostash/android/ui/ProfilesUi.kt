package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Profile

/** A profile's round badge: their initial on their colour. */
@Composable
fun ProfileAvatar(p: Profile, size: Dp = 40.dp, ring: Boolean = false) {
    Box(
        Modifier.size(size).clip(CircleShape).background(Color(p.color))
            .then(if (ring) Modifier.border(3.dp, Color.White, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { Text(p.initial, color = Color(0xFF111111), fontWeight = FontWeight.Black, fontSize = (size.value * 0.45f).sp) }
}

/** Decides once per app start whether to ask "Who's watching?". */
object ProfileGate {
    private var decided = false
    var show by appState { mutableStateOf(false) }

    fun decideOnce() {
        if (decided) return
        decided = true
        val p = Core.profiles
        val justSwitched = p.takeJustSwitched() // the app restarted for the person just picked
        show = p.several && p.askAtStart && !justSwitched
    }
}

/** Shows "Who's watching?" over the app when it opens, if this device has more than one profile. */
@Composable
fun WhoIsWatchingGate() {
    LaunchedEffect(Unit) { ProfileGate.decideOnce() }
    if (ProfileGate.show) WhoIsWatching(onDone = { ProfileGate.show = false })
}

/** Pick who's watching: the same person carries on; someone else restarts the app with their things. */
@Composable
fun WhoIsWatching(onDone: () -> Unit) {
    val profiles = Core.profiles
    val current = profiles.current
    Box(Modifier.fillMaxSize().background(Bg).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text("Who's watching?", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(28.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                profiles.all.forEach { p ->
                    Column(
                        Modifier.width(96.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .clickable { if (p.id == current.id) onDone() else { Incoming.keepForRestart(); profiles.switchTo(p.id) } }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ProfileAvatar(p, 72.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(p.name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text("Each person has their own Continue watching, history, library and Stremio account.", color = Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }
}

/** Settings › Stremio account: the people who use this device. */
@Composable
internal fun ProfilesCard() {
    val profiles = Core.profiles
    var tick by remember { mutableIntStateOf(0) }
    val list = remember(tick) { profiles.all }
    val current = remember(tick) { profiles.current }
    var newName by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    var editName by remember { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    Section("Profiles") {
        Text(
            "Everyone gets their own Continue watching, history, watched marks, library, ratings and Stremio account. Addons, settings and downloads are shared. Switching restarts Kinostash.",
            color = Muted, fontSize = 13.sp,
        )
        list.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(p, 36.dp, ring = p.id == current.id)
                Spacer(Modifier.width(12.dp))
                if (editing == p.id) {
                    val save = { profiles.rename(p.id, editName); editing = null; tick++ }
                    OutlinedTextField(editName, { editName = it.take(20) }, singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = lastField(), keyboardActions = submit(true) { save() })
                    TextButton(onClick = { save() }) { Text("Save", color = Accent) }
                } else {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = if (p.id == current.id) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p.id == current.id) Text("Using now", color = Muted, fontSize = 12.sp)
                    }
                    if (p.id != current.id) TextButton(onClick = { profiles.switchTo(p.id) }) { Text("Switch", color = Accent, maxLines = 1) }
                    TextButton(onClick = { editing = p.id; editName = p.name }) { Text("Rename", color = Muted, maxLines = 1) }
                    if (p.id != current.id && p.id != app.kinostash.android.data.Profiles.MAIN) {
                        if (confirmRemove == p.id) TextButton(onClick = { profiles.remove(p.id); confirmRemove = null; tick++ }) { Text("Remove all their data", color = Color(0xFFEF5350), maxLines = 1) }
                        else TextButton(onClick = { confirmRemove = p.id }) { Text("Remove", color = Muted, maxLines = 1) }
                    }
                }
            }
        }
        val add = {
            val p = profiles.add(newName); newName = ""; tick++
            Core.platform.toast("Added ${p.name}. Switch to them here, or pick them when Kinostash opens.")
        }
        MainWithAction(minMain = 160.dp, main = {
            OutlinedTextField(newName, { newName = it.take(20) }, singleLine = true, placeholder = { Text("New person's name", maxLines = 1) }, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = lastField(), keyboardActions = submit(newName.isNotBlank(), add))
        }) {
            Button(enabled = newName.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Accent), onClick = add) { Text("Add", maxLines = 1) }
        }
        if (list.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ask who's watching when Kinostash opens", modifier = Modifier.weight(1f))
            var ask by remember { mutableStateOf(profiles.askAtStart) }
            Switch(ask, { ask = it; profiles.askAtStart = it }, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
        }
    }
}

package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.groups.Ep
import app.kinostash.android.groups.TogetherShow
import kotlinx.coroutines.launch

/**
 * On a show's page: for each group you watch it with, where the group is together, where you are on
 * your own, and the next episode to watch together (now, or planned). Watching ahead on your own is
 * fine: the together point only moves when an episode is watched in that group's party.
 */
@Composable
fun TogetherCard(m: MetaDetail, modifier: Modifier = Modifier) {
    val live by Core.groups.live.collectAsState()
    val groups by Core.groups.groups.collectAsState()
    val history by Core.history.entries.collectAsState()
    val shows = live.mapNotNull { (gid, l) -> l.together.find { it.metaId == m.id }?.let { gid to it } }
    // Your progress (marking episodes watched by hand included) goes to the group.
    LaunchedEffect(m.id, history.size, shows.size) {
        val mine = Core.groups.myFurthest(m.id) ?: return@LaunchedEffect
        shows.forEach { (gid, t) -> if (t.members[Core.groups.myId] != mine) Core.groups.publishProgress(gid, m.id, mine) }
    }
    var pick by remember { mutableStateOf(false) }
    if (pick) PickGroupDialog("Watch ${m.name} together with…", onlyHosted = false) { g ->
        pick = false
        if (g != null) { Core.groups.startTogether(g.id, m.type, m.id, m.name, m.poster); Core.platform.toast("Tracking ${m.name} with ${live[g.id]?.name ?: g.name}") }
    }
    if (shows.isEmpty()) {
        if (groups.isNotEmpty() && !app.kinostash.android.data.OwnLinks.isOwn(m.id)) TextButton(onClick = { pick = true }, modifier = modifier) {
            Icon(Icons.Outlined.Groups, null, tint = Accent, modifier = Modifier.size(18.dp))
            Text("  Watching this with friends? Keep track together", color = Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        shows.forEach { (gid, t) -> TogetherGroupCard(m, gid, live[gid]?.name ?: groups.find { it.id == gid }?.name ?: "Group", t, live[gid]?.members.orEmpty().associate { it.id to it.name }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TogetherGroupCard(m: MetaDetail, groupId: String, groupName: String, t: TogetherShow, names: Map<String, String>) {
    val me = Core.groups.myId
    val scope = rememberCoroutineScope()
    val next = remember(t.point, m.videos) { t.nextTogether(TitleActions.aired(m)) }
    var plan by remember { mutableStateOf(false) }
    if (plan && next != null) PlanNightDialog(m.type, m.id, next.id, groupId) { plan = false }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface1).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Groups, null, tint = Accent, modifier = Modifier.size(18.dp))
            Text("  Watching with $groupName", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            TextButton(modifier = Modifier.capWidth(), onClick = { Core.groups.stopTogether(groupId, m.id) }) { Text("Stop", color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text(
            t.point?.let { "Together you're at ${it.label}" } ?: "Not started together yet",
            color = Color.White, fontSize = 14.sp,
        )
        t.yourPosition(me)?.let { Text(it, color = Muted, fontSize = 13.sp) }
        // Missed some while the group watched on: what to catch up on, and a way to start.
        val missed = remember(t, m.videos) { t.catchUp(TitleActions.aired(m), me) }
        if (missed.isNotEmpty()) {
            Text(
                "To catch up: ${if (missed.size == 1) "1 episode" else "${missed.size} episodes"} (${t.rangeLabel(missed)})",
                color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp),
            )
            TextButton(
                onClick = { scope.launch { TitleActions.playBest(m, missed.first())?.let { Core.platform.toast(it) } } },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp),
            ) { Text("Watch ${Ep.of(missed.first())?.label ?: "it"} on your own", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        // Everyone else, furthest first.
        val others = t.members.filterKeys { it != me }.entries.sortedByDescending { it.value }
        if (others.isNotEmpty()) Text(
            others.joinToString(" · ") { (id, ep) -> "${names[id] ?: "Someone"}: ${ep.label}" },
            color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (next != null) {
            val nextEp = Ep.of(next)
            Text(
                "Next together: ${TitleActions.label(next)}" + (if (nextEp != null && t.members[me]?.let { it >= nextEp } == true) " (you've seen it)" else ""),
                color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                Button(
                    onClick = { scope.launch { Core.platform.toast(TitleActions.watchTogetherNow(m, next, groupId) ?: return@launch) } },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                ) { Text("Watch together now", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(onClick = { plan = true }) { Text("Plan a night", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                // Watched it together without a party (same couch, another app): move the group along.
                TextButton(onClick = { Ep.of(next)?.let { Core.groups.setTogetherPoint(groupId, m.id, it) } }) { Text("We watched it", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        } else Text("You're all caught up together.", color = Muted, fontSize = 13.sp)
    }
}

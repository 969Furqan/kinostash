package app.kinostash.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.groups.Group
import app.kinostash.android.groups.PartySession
import app.kinostash.android.groups.WatchParties
import kotlinx.coroutines.delay

/** Groups: the list, or one group's page. Used on Android (a tab) and desktop (a page). */
@Composable
fun GroupsScreen(wide: Boolean = false) {
    val groups by Core.groups.groups.collectAsState()
    var open by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) } // "create" | "join" | "name" | "relay"
    PlatformBackHandler(enabled = open != null) { open = null }
    val current = groups.firstOrNull { it.id == open }
    if (current != null) { GroupPage(current, wide) { open = null }; return }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (wide) 32.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Groups", fontSize = if (wide) 28.sp else 24.sp, fontWeight = FontWeight.ExtraBold)
        Text(
            "Watch together and share downloads. When a group's host downloads something, it downloads on every member's device too, " +
                "so watch parties can play everyone's own copy. Everything is end-to-end encrypted with the group's key.",
            color = Muted, fontSize = 13.sp, modifier = Modifier.widthIn(max = 760.dp),
        )
        if (Core.groups.relayUrl.isBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Surface1)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Groups need a relay server", fontWeight = FontWeight.Bold)
                    Text("The Kinostash relay isn't set up yet. If you run your own (see relay/ in the source), enter its address.", color = Muted, fontSize = 13.sp)
                    TextButton(onClick = { dialog = "relay" }) { Text("Set relay address", color = Accent) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { dialog = "create" }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) { Text("Create a group", fontWeight = FontWeight.Bold) }
            OutlinedButton(onClick = { dialog = "join" }) { Text("Join with a code", color = Color.White) }
            TextButton(onClick = { dialog = "name" }) { Text("Your name: ${Core.groups.myName}", color = Muted) }
        }
        val live by Core.groups.live.collectAsState()
        if (groups.isEmpty()) Text("You're not in any group yet.", color = Muted)
        groups.forEach { g ->
            val l = live[g.id]
            Card(colors = CardDefaults.cardColors(containerColor = Surface1), modifier = Modifier.fillMaxWidth().widthIn(max = 900.dp).clickable { open = g.id }) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Groups, null, tint = Accent, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(l?.name ?: g.name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        val online = l?.members?.count { Core.groups.relayNow() - it.seen < 5 * 60_000 } ?: 0
                        Text(
                            listOfNotNull(
                                "${l?.members?.size ?: 0} members · $online online",
                                "${l?.downloads?.size ?: 0} shared downloads",
                                if (l?.hostId == Core.groups.myId) "you host" else null,
                                if (l?.connected != true) "offline" else null,
                            ).joinToString(" · "),
                            color = Muted, fontSize = 12.sp,
                        )
                    }
                    l?.party?.let { p ->
                        Button(onClick = { WatchParties.join(g.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) {
                            Icon(Icons.Outlined.Celebration, null); Spacer(Modifier.width(6.dp)); Text("Join party: ${p.title}".take(40), maxLines = 1)
                        }
                    }
                }
            }
        }
    }
    when (dialog) {
        "create" -> TextDialog("New group", "Group name", "", "Create") { v -> dialog = null; if (v != null) open = Core.groups.create(v).id }
        "join" -> TextDialog("Join a group", "Invite code (KS-…)", "", "Join") { v ->
            dialog = null
            if (v != null) { val g = Core.groups.join(v); if (g == null) Core.platform.toast("That code isn't valid") else open = g.id }
        }
        "name" -> TextDialog("Your name", "Shown to your groups", Core.groups.myName, "Save") { v -> dialog = null; if (!v.isNullOrBlank()) Core.groups.myName = v }
        "relay" -> TextDialog("Relay address", "https://…", Core.settings.relayUrl, "Save") { v -> dialog = null; if (v != null) { Core.settings.relayUrl = v; Core.groups.start() } }
    }
}

@Composable
private fun GroupPage(g: Group, wide: Boolean, onBack: () -> Unit) {
    val live by Core.groups.live.collectAsState()
    val downloads by OfflineDownloads.store.items.collectAsState()
    val l = live[g.id]
    val host = l?.hostId == Core.groups.myId
    val clipboard = LocalClipboardManager.current
    var confirmLeave by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (wide) 32.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text(l?.name ?: g.name, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            if (host) TextButton(onClick = { rename = true }) { Text("Rename", color = Muted) }
            Text(if (l?.connected == true) "● connected" else "○ connecting…", color = if (l?.connected == true) Accent else Muted, fontSize = 12.sp)
        }
        l?.party?.let { p ->
            Card(colors = CardDefaults.cardColors(containerColor = AccentDim)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Celebration, null, tint = Color.White)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Watch party: ${p.title}", fontWeight = FontWeight.Bold)
                        Text("Hosted by ${p.hostName} · ${if (p.playing) "playing" else "paused"}", fontSize = 12.sp)
                    }
                    Button(onClick = { WatchParties.join(g.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) { Text("Join", fontWeight = FontWeight.Bold) }
                }
            }
        }
        Section("Invite") {
            Text("Anyone with this code can join and read the group. Share it privately.", color = Muted, fontSize = 12.sp)
            Text(g.inviteCode, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Surface2).padding(10.dp))
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(g.inviteCode)); Core.platform.toast("Invite code copied") }) {
                    Icon(Icons.Outlined.ContentCopy, null, tint = Accent); Text("  Copy", color = Accent)
                }
                TextButton(onClick = { Core.platform.shareText("Join my Kinostash group", "Join my Kinostash group \"${l?.name ?: g.name}\": open Kinostash → Groups → Join with a code, and paste:\n${g.inviteCode}") }) { Text("Share", color = Accent) }
            }
        }
        Section("Members") {
            val now = Core.groups.relayNow()
            l?.members.orEmpty().forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (now - m.seen < 5 * 60_000) Color(0xFF7CFC9A) else Muted))
                    Spacer(Modifier.width(10.dp))
                    Text(m.name + (if (m.id == Core.groups.myId) " (you)" else "") + (if (m.id == l?.hostId) " · host" else ""), modifier = Modifier.weight(1f))
                    Text(if (now - m.seen < 5 * 60_000) "online" else "seen ${dayLabel(m.seen)}", color = Muted, fontSize = 12.sp)
                }
            }
        }
        Section("Shared downloads") {
            Text(
                if (host) "Use “Download for group” on a title's streams or episodes: it downloads here and on every member's device."
                else "What the host shares downloads to this device automatically while Kinostash is open.",
                color = Muted, fontSize = 12.sp,
            )
            ToggleRow("Download what this group shares", "Off: shared items are listed here but not downloaded.", g.autoDownload) { Core.groups.setAutoDownload(g.id, it) }
            val list = l?.downloads.orEmpty()
            if (list.isEmpty()) Text("Nothing shared yet.", color = Muted, fontSize = 13.sp)
            list.reversed().forEach { d ->
                val mine = downloads.firstOrNull { it.videoId == d.meta.videoId }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.meta.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when {
                                mine == null -> "Not on this device"
                                mine.status == DownloadStatus.COMPLETED -> "Downloaded here"
                                else -> "Downloading here · ${(mine.progress * 100).toInt()}%"
                            },
                            color = if (mine?.status == DownloadStatus.COMPLETED) Accent else Muted, fontSize = 12.sp,
                        )
                    }
                    if (mine == null) TextButton(onClick = { OfflineDownloads.enqueue(d.stream, d.meta) }) { Text("Download", color = Accent) }
                    else if (mine.status == DownloadStatus.COMPLETED) IconButton(onClick = { Core.player.playDownload(mine) }) { Icon(Icons.Outlined.PlayArrow, "Play", tint = Accent) }
                    if (host) IconButton(onClick = { Core.groups.unshareDownload(g.id, d.id) }) { Icon(Icons.Outlined.Delete, "Stop sharing", tint = Muted) }
                }
            }
        }
        Section("Watch party") {
            Text("Start one from the player: open anything, then use the party button at the top. Everyone in the group can join; " +
                "people who downloaded it play their own copy, others stream it.", color = Muted, fontSize = 12.sp)
        }
        TextButton(onClick = { confirmLeave = true }) { Text("Leave group", color = Color(0xFFFF8A80)) }
    }
    if (rename) TextDialog("Rename group", "Group name", l?.name ?: g.name, "Save") { v -> rename = false; if (!v.isNullOrBlank()) Core.groups.rename(g.id, v) }
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text("Leave ${l?.name ?: g.name}?") },
        text = { Text("Downloads you already have stay on this device. You can rejoin with the invite code.") },
        confirmButton = { TextButton(onClick = { confirmLeave = false; Core.groups.leave(g.id); onBack() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
    )
}

@Composable
fun TextDialog(title: String, label: String, initial: String, action: String, onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = {
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            OutlinedTextField(
                text, { text = it }, label = { Text(label) }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (text.isNotBlank()) onDone(text.trim()) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                    if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.Enter && text.isNotBlank()) { onDone(text.trim()); true } else false
                },
            )
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onDone(text.trim()) }) { Text(action) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}

/** Pick one of your groups (e.g. to start a party or share a download). Hosts-only lists can be requested. */
@Composable
fun PickGroupDialog(title: String, onlyHosted: Boolean, onPick: (Group?) -> Unit) {
    val groups by Core.groups.groups.collectAsState()
    val live by Core.groups.live.collectAsState()
    val list = groups.filter { !onlyHosted || live[it.id]?.hostId == Core.groups.myId }
    AlertDialog(
        onDismissRequest = { onPick(null) },
        title = { Text(title) },
        text = {
            Column {
                if (list.isEmpty()) Text(if (onlyHosted) "You don't host any group. Create one in Groups." else "You're not in any group. Create or join one in Groups.", color = Muted)
                list.forEach { g -> MenuItem(live[g.id]?.name ?: g.name) { onPick(g) } }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(null) }) { Text("Cancel") } },
    )
}

/** "X started a watch party — Join" for parties you're not in yet. */
@Composable
fun PartyInvites(modifier: Modifier = Modifier, inPartyId: String? = null) {
    val live by Core.groups.live.collectAsState()
    val groups by Core.groups.groups.collectAsState()
    var dismissed by remember { mutableStateOf(setOf<String>()) }
    val invite = groups.firstNotNullOfOrNull { g ->
        live[g.id]?.party?.takeIf { it.id !in dismissed && it.id != inPartyId && it.hostId != Core.groups.myId }?.let { g to it }
    } ?: return
    val (g, p) = invite
    Card(colors = CardDefaults.cardColors(containerColor = AccentDim), modifier = modifier.widthIn(max = 560.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Celebration, null, tint = Color.White)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("${p.hostName} started a watch party", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("${live[g.id]?.name ?: g.name} · ${p.title}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = { dismissed = dismissed + p.id }) { Text("Later", color = Color.White) }
            Button(onClick = { dismissed = dismissed + p.id; WatchParties.join(g.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) { Text("Join") }
        }
    }
}

private val EMOJIS = listOf("😂", "😮", "😍", "👏", "🔥", "😱", "😢", "👀")

/** Over the video during a party: who's watching, chat, reactions. [chatOpen] toggles the side panel. */
@Composable
fun BoxScope.PartyOverlay(s: PartySession, chatOpen: Boolean, onToggleChat: () -> Unit, controlsVisible: Boolean) {
    val chat by s.chat.collectAsState()
    val reactions by s.reactions.collectAsState()
    val status by s.status.collectAsState()
    val watching by s.watching.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(500); now = System.currentTimeMillis() } }

    // Badge
    AnimatedVisibility(controlsVisible || status != null, modifier = Modifier.align(Alignment.TopStart).padding(top = 64.dp, start = 16.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xAA000000)).clickable(onClick = onToggleChat).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Celebration, null, tint = Accent, modifier = Modifier.size(18.dp))
            Text("  Party · $watching watching" + (status?.let { " · $it" } ?: "") + if (s.isHost) " · you host" else "", color = Color.White, fontSize = 13.sp)
        }
    }
    // Recent chat lines + reactions float bottom-left when the panel is closed.
    if (!chatOpen) Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 110.dp).widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        chat.filter { now - it.at < 8_000 }.takeLast(4).forEach { c -> ChatBubble(c.name, c.text, c.mine) }
    }
    Row(Modifier.align(Alignment.CenterEnd).padding(end = if (chatOpen) 340.dp else 24.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        reactions.filter { now - it.at < 3_000 }.takeLast(6).forEach { r ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(r.emoji, fontSize = 40.sp)
                Text(r.name, color = Color.White, fontSize = 10.sp)
            }
        }
    }
    if (chatOpen) {
        var text by remember { mutableStateOf("") }
        val listState = rememberLazyListState()
        LaunchedEffect(chat.size) { if (chat.isNotEmpty()) listState.animateScrollToItem(chat.size - 1) }
        Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(320.dp).background(Color(0xEE101218)).clickable(enabled = false) {}.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Party chat", fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = onToggleChat) { Text("Close", color = Accent) }
            }
            if (s.isHost) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Everyone can control playback", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                var on by remember { mutableStateOf(s.everyoneCanControl()) }
                Switch(on, { on = it; s.setEveryoneCanControl(it) }, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(chat) { c -> if (c.name.isEmpty()) Text(c.text, color = Muted, fontSize = 12.sp) else ChatBubble(c.name, c.text, c.mine) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                EMOJIS.forEach { e -> Text(e, fontSize = 22.sp, modifier = Modifier.clip(CircleShape).clickable { s.react(e) }.padding(4.dp)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(text, { text = it }, placeholder = { Text("Message") }, singleLine = true, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
                IconButton(onClick = { s.sendChat(text); text = "" }, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = Accent) }
            }
        }
    }
}

@Composable
private fun ChatBubble(name: String, text: String, mine: Boolean) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).background(if (mine) AccentDim else Color(0xCC20232B)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(name, color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(text, color = Color.White, fontSize = 13.sp)
    }
}


/** For callers that hold a BoxScope instance rather than being inside one. */
@Composable
fun PartyOverlayHost(scope: BoxScope, s: PartySession, chatOpen: Boolean, onToggleChat: () -> Unit, controlsVisible: Boolean) =
    with(scope) { PartyOverlay(s, chatOpen, onToggleChat, controlsVisible) }

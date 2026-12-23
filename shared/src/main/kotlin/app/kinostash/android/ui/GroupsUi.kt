package app.kinostash.android.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import androidx.compose.material.icons.outlined.ThumbUp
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
import kotlinx.coroutines.launch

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
                    TextButton(onClick = { dialog = "relay" }) { Text("Set relay address", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        ButtonPair(Modifier.widthIn(max = 560.dp), gap = 10.dp) {
            Button(onClick = { dialog = "create" }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) { Text("Create a group", fontWeight = FontWeight.Bold, maxLines = 1) }
            OutlinedButton(onClick = { dialog = "join" }) { Text("Join a group", color = Color.White, maxLines = 1) }
        }
        // How you appear to your groups, on its own row (it was squeezed beside the buttons).
        Row(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { dialog = "name" }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(Core.groups.myName)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(Core.groups.myName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Your name in groups", color = Muted, fontSize = 12.sp)
            }
            Text("Edit", color = Accent, fontSize = 14.sp)
        }
        val live by Core.groups.live.collectAsState()
        if (groups.isEmpty()) EmptyState(
            Icons.Outlined.Groups, "No groups yet",
            "Create one for friends or family (pick a group username and password), or join one with its username and password.",
        )
        groups.forEach { g ->
            val l = live[g.id]
            Card(colors = CardDefaults.cardColors(containerColor = Surface1), modifier = Modifier.fillMaxWidth().widthIn(max = 900.dp).clickable { open = g.id }) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(l?.name ?: g.name, 44.dp)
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
                        val members = l?.members.orEmpty()
                        if (members.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                members.sortedByDescending { it.seen }.take(6).forEachIndexed { i, m ->
                                    Box(Modifier.offset(x = (-8 * i).dp)) {
                                        Box(Modifier.clip(CircleShape).background(Surface1).padding(2.dp)) { Avatar(m.name, 24.dp) }
                                    }
                                }
                                if (members.size > 6) Text("+${members.size - 6}", color = Muted, fontSize = 12.sp, modifier = Modifier.offset(x = (-8 * 6 + 4).dp))
                            }
                        }
                        // Under the details, so a long title doesn't squeeze them.
                        l?.partyOn(Core.groups.relayNow())?.let { p ->
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { WatchParties.join(g.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) {
                                Icon(Icons.Outlined.Celebration, null); Spacer(Modifier.width(6.dp))
                                Text("Join party: ${p.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Muted)
                }
            }
        }
    }
    when (dialog) {
        "create" -> CredentialsDialog(create = true, onCancel = { dialog = null }) { g -> dialog = null; open = g.id }
        "join" -> CredentialsDialog(create = false, onCancel = { dialog = null }, onInviteCode = { dialog = "code" }) { g -> dialog = null; open = g.id }
        "code" -> TextDialog("Join with an invite code", "Invite code (KS-…)", "", "Join") { v ->
            dialog = null
            if (v != null) { val g = Core.groups.joinWithCode(v); if (g == null) Core.platform.toast("That code isn't valid") else open = g.id }
        }
        "name" -> TextDialog("Your name", "Shown to your groups", Core.groups.myName, "Save") { v -> dialog = null; if (!v.isNullOrBlank()) Core.groups.myName = v }
        "relay" -> TextDialog("Relay address", "https://…", Core.settings.relayUrl, "Save") { v -> dialog = null; if (v != null) { Core.settings.relayUrl = v; Core.groups.start() } }
    }
}

@Composable
private fun GroupPage(g: Group, wide: Boolean, onBack: () -> Unit) {
    val live by Core.groups.live.collectAsState()
    // Per video: status and whole-percent progress, so the page redraws on a percent, not every byte tick.
    val downloads by OfflineDownloads.store.items.collectDerived { items ->
        items.associate { it.videoId to Triple(it.status, (it.progress * 100).toInt(), it.id) }
    }
    val l = live[g.id]
    val host = l?.hostId == Core.groups.myId
    // A party is already running: opening the group joins it (once per party).
    val running = l?.partyOn(Core.groups.relayNow())
    val runningParty = running?.takeIf { it.hostId != Core.groups.myId }
    LaunchedEffect(runningParty?.id) { if (runningParty != null && WatchParties.isNew(runningParty)) WatchParties.join(g.id) }
    val clipboard = LocalClipboardManager.current
    var confirmLeave by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (wide) 32.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text(l?.name ?: g.name, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            if (host) TextButton(modifier = Modifier.capWidth(), onClick = { rename = true }) { Text("Rename", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(if (l?.connected == true) "● connected" else "○ connecting…", color = if (l?.connected == true) Accent else Muted, fontSize = 12.sp)
        }
        l?.error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp) }
        running?.let { p ->
            Card(colors = CardDefaults.cardColors(containerColor = AccentDim)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Celebration, null, tint = Color.White)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Watch party: ${p.title}", fontWeight = FontWeight.Bold)
                        Text("Hosted by ${p.hostName} · ${if (p.playing) "playing" else "paused"}", fontSize = 12.sp)
                    }
                    Button(modifier = Modifier.capWidth(), onClick = { WatchParties.join(g.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) { Text("Join", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        MovieNightsSection(g.id, l?.nights.orEmpty(), host, downloads.mapValues { (_, v) -> v.first to v.second })
        WatchlistSection(g.id, l?.watchlist.orEmpty(), host)
        val together = l?.together.orEmpty()
        if (together.isNotEmpty()) Section("Shows you're watching together") {
            val names = l?.members.orEmpty().associate { it.id to it.name }
            together.forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    coil3.compose.AsyncImage(
                        t.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.width(40.dp).height(60.dp).clip(RoundedCornerShape(6.dp)).background(Surface2),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.point?.let { "Together at ${it.label}" } ?: "Not started together", color = Accent, fontSize = 12.sp)
                        Text(
                            t.members.entries.sortedByDescending { it.value }.joinToString(" · ") { (id, ep) -> (if (id == Core.groups.myId) "You" else names[id] ?: "Someone") + " ${ep.label}" },
                            color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Text("Open a show to watch its next episode together or plan a night. Watching ahead on your own is fine: " +
                "the together point only moves when you watch in this group's party (or tap “We watched it”).", color = Muted, fontSize = 12.sp)
        }
        if (g.handle != null) Section("Invite") {
            Text("People join with the group username and its password (Groups → Join a group). Tell them the password privately.", color = Muted, fontSize = 12.sp)
            Text("Group username: ${g.handle}", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Surface2).padding(10.dp))
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(g.handle)); Core.platform.toast("Group username copied") }) {
                    Icon(Icons.Outlined.ContentCopy, null, tint = Accent); Text("  Copy username", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = {
                    Core.platform.shareText("Join my Kinostash group", "Join my Kinostash group: open Kinostash → Groups → Join a group.\nGroup username: ${g.handle}\n(I'll send you the password separately.)")
                }) { Text("Share", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        } else Section("Invite") {
            Text("Anyone with this code can join and read the group. Share it privately.", color = Muted, fontSize = 12.sp)
            Text(g.inviteCode, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Surface2).padding(10.dp))
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(g.inviteCode)); Core.platform.toast("Invite code copied") }) {
                    Icon(Icons.Outlined.ContentCopy, null, tint = Accent); Text("  Copy", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { Core.platform.shareText("Join my Kinostash group", "Join my Kinostash group \"${l?.name ?: g.name}\": open Kinostash → Groups → Join with a code, and paste:\n${g.inviteCode}") }) { Text("Share", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        val now = Core.groups.relayNow()
        val members = l?.members.orEmpty()
        // Online first, then the host, then whoever was around most recently.
        val sorted = remember(members, now / 60_000) {
            members.sortedWith(compareByDescending<app.kinostash.android.groups.Member> { now - it.seen < SeenLabel.ONLINE_MS }.thenByDescending { it.id == l?.hostId }.thenByDescending { it.seen })
        }
        val onlineCount = members.count { now - it.seen < SeenLabel.ONLINE_MS }
        Section(if (members.isEmpty()) "Members" else "Members · $onlineCount of ${members.size} online") {
            sorted.forEach { m ->
                val online = now - m.seen < SeenLabel.ONLINE_MS
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Avatar(m.name, 32.dp, online = online)
                    Spacer(Modifier.width(12.dp))
                    Text(m.name + (if (m.id == Core.groups.myId) " (you)" else if (Core.groups.isMyOtherDevice(m)) " (your other device)" else "") + (if (m.id == l?.hostId) " · host" else ""), modifier = Modifier.weight(1f))
                    Text(SeenLabel.of(m.seen, now), color = if (online) Accent else Muted, fontSize = 12.sp)
                }
            }
        }
        Section("Shared downloads") {
            Text(
                (if (host) "Use “Download for group” on a title's streams or episodes: it downloads here and on every member's device."
                else "What the host shares downloads to this device automatically while Kinostash is open.") +
                    " Your own devices (signed in to the same Stremio account) keep separate downloads: what one shares isn't downloaded on the others.",
                color = Muted, fontSize = 12.sp,
            )
            ToggleRow("Download what this group shares", "Off: shared items are listed here but not downloaded.", g.autoDownload) { Core.groups.setAutoDownload(g.id, it) }
            val list = l?.downloads.orEmpty()
            if (list.isEmpty()) Text("Nothing shared yet.", color = Muted, fontSize = 13.sp)
            val missing = list.filter { downloads[it.meta.videoId] == null && !Core.groups.fromMyOtherDevice(it) }
            if (missing.size > 1) TextButton(onClick = { missing.forEach { OfflineDownloads.enqueue(it.stream, it.meta) } }) {
                Text("Download all ${missing.size} missing", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            list.reversed().forEach { d ->
                val mine = downloads[d.meta.videoId]?.let { (st, pct, id) -> MineDl(st, pct, id) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    coil3.compose.AsyncImage(
                        d.meta.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.width(40.dp).height(60.dp).clip(RoundedCornerShape(6.dp)).background(Surface2),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.meta.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when {
                                mine == null && Core.groups.fromMyOtherDevice(d) -> "Shared from your other device · not on this one"
                                mine == null -> "Not on this device"
                                mine.status == DownloadStatus.COMPLETED -> "Downloaded here"
                                mine.status == DownloadStatus.FAILED -> "Download failed here"
                                mine.status == DownloadStatus.PAUSED -> "Paused here · ${mine.pct}%"
                                else -> "Downloading here · ${mine.pct}%"
                            },
                            color = when (mine?.status) { DownloadStatus.COMPLETED -> Accent; DownloadStatus.FAILED -> Color(0xFFFF8A80); else -> Muted }, fontSize = 12.sp,
                        )
                        if (mine != null && mine.status != DownloadStatus.COMPLETED) {
                            Spacer(Modifier.height(4.dp))
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { mine.pct / 100f }, modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                                color = if (mine.status.isActive) Accent else Muted, trackColor = Surface2, gapSize = 0.dp, drawStopIndicator = {},
                            )
                        }
                    }
                    if (mine == null) TextButton(modifier = Modifier.capWidth(), onClick = { OfflineDownloads.enqueue(d.stream, d.meta) }) { Text("Download", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    else if (mine.status == DownloadStatus.FAILED || mine.status == DownloadStatus.PAUSED) TextButton(onClick = { OfflineDownloads.resume(mine.id) }) { Text(if (mine.status == DownloadStatus.FAILED) "Retry" else "Resume", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    else if (mine.status == DownloadStatus.COMPLETED) IconButton(onClick = {
                        OfflineDownloads.store.items.value.firstOrNull { it.id == mine.id }?.let { Core.player.playDownload(it) }
                    }) { Icon(Icons.Outlined.PlayArrow, "Play", tint = Accent) }
                    if (host) IconButton(onClick = { Core.groups.unshareDownload(g.id, d.id) }) { Icon(Icons.Outlined.Delete, "Stop sharing", tint = Muted) }
                }
            }
        }
        Section("Watch party") {
            ToggleRow(
                "Join watch parties automatically",
                "When someone starts a party in this group (or one is running when you open Kinostash), you join right away.",
                g.autoJoin,
            ) { Core.groups.setAutoJoin(g.id, it) }
            Text("Start one from the player: open anything, then use the party button at the top. Everyone in the group can join; " +
                "people who downloaded it play their own copy, others stream it.", color = Muted, fontSize = 12.sp)
        }
        TextButton(onClick = { confirmLeave = true }) { Text("Leave group", color = Color(0xFFFF8A80), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (rename) TextDialog("Rename group", "Group name", l?.name ?: g.name, "Save") { v -> rename = false; if (!v.isNullOrBlank()) Core.groups.rename(g.id, v) }
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text("Leave ${l?.name ?: g.name}?") },
        text = { Text("Downloads you already have stay on this device. You can rejoin with the invite code.") },
        confirmButton = { TextButton(onClick = { confirmLeave = false; Core.groups.leave(g.id); onBack() }) { Text("Leave", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** Create (username, display name, password ×2) or join (username, password) a group. */
@Composable
fun CredentialsDialog(create: Boolean, onCancel: () -> Unit, onInviteCode: (() -> Unit)? = null, onDone: (Group) -> Unit) {
    var handle by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pw = androidx.compose.ui.text.input.PasswordVisualTransformation()
    val valid = handle.isNotBlank() && pass.isNotEmpty() && (!create || pass == pass2)
    fun go() {
        if (!valid || busy) return
        busy = true; error = null
        scope.launch {
            val r = if (create) Core.groups.create(handle, pass, name) else Core.groups.join(handle, pass)
            busy = false
            when (r) {
                is app.kinostash.android.groups.Groups.Access.Ok -> onDone(r.group)
                is app.kinostash.android.groups.Groups.Access.Error -> error = r.message
            }
        }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (create) "Create a group" else "Join a group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(handle, { handle = it.lowercase().filter { c -> c.isLetterOrDigit() || c in "._-" }.take(32) }, label = { Text("Group username") },
                    supportingText = { if (create) Text("Unique, like movie-night. Members join with this.") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (create) OutlinedTextField(name, { name = it.take(40) }, label = { Text("Display name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, visualTransformation = pw, modifier = Modifier.fillMaxWidth(),
                    supportingText = { if (create) Text("At least 8 characters. It also encrypts the group, so it can't be reset: keep it safe.") })
                if (create) OutlinedTextField(pass2, { pass2 = it }, label = { Text("Repeat password") }, singleLine = true, visualTransformation = pw,
                    isError = pass2.isNotEmpty() && pass2 != pass, modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                        if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.Enter) { go(); true } else false
                    })
                if (busy) Text(if (create) "Creating…" else "Checking…", color = Accent, fontSize = 13.sp)
                error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp) }
                if (onInviteCode != null) TextButton(onClick = onInviteCode) { Text("Have an old invite code instead?", color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        },
        confirmButton = { TextButton(enabled = valid && !busy, onClick = { go() }) { Text(if (create) "Create" else "Join", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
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
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onDone(text.trim()) }) { Text(action, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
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
        confirmButton = { TextButton(onClick = { onPick(null) }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** "X started a watch party — Join" for parties you're not in yet. */
@Composable
fun PartyInvites(modifier: Modifier = Modifier) {
    val live by Core.groups.live.collectAsState()
    val groups by Core.groups.groups.collectAsState()
    var dismissed by remember { mutableStateOf(setOf<String>()) }
    val invite = groups.firstNotNullOfOrNull { g ->
        live[g.id]?.partyOn(Core.groups.relayNow())
            // (While you're in one, your player goes on with the next episode by itself.)
            ?.takeIf { it.id !in dismissed && WatchParties.isNew(it) && it.hostId != Core.groups.myId }?.let { g to it }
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
            TextButton(modifier = Modifier.capWidth(), onClick = { dismissed = dismissed + p.id }) { Text("Later", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Button(modifier = Modifier.capWidth(), onClick = { dismissed = dismissed + p.id; WatchParties.join(g.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) { Text("Join", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private val EMOJIS = listOf("😂", "😮", "😍", "👏", "🔥", "😱", "😢", "👀")

/** Short party status for the player's top bar, e.g. "Party · 3 watching · Waiting for Sam…". */
@Composable
fun partyLabel(s: PartySession): String {
    val status by s.status.collectAsState()
    val watching by s.watching.collectAsState()
    return "Party · $watching watching" + (if (s.isHost) " · you host" else "") + (status?.let { " · $it" } ?: "")
}

/** Unread chat messages and reactions while the chat panel is closed. */
@Composable
fun partyUnread(s: PartySession): Int = s.unread.collectAsState().value

/**
 * The party's chat, reactions and settings. Shown beside the video (the video shrinks to make room),
 * never on top of it.
 */
@Composable
fun PartyChatPanel(s: PartySession, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val chat by s.chat.collectAsState()
    val reactions by s.reactions.collectAsState()
    var text by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { s.markRead() }
    LaunchedEffect(chat.size, reactions.size) { s.markRead(); if (chat.isNotEmpty()) listState.animateScrollToItem(chat.size - 1) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(500); now = System.currentTimeMillis() } }
    Column(modifier.fillMaxHeight().width(300.dp).background(Color(0xFF101218)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Celebration, null, tint = Accent, modifier = Modifier.size(18.dp))
            Text("  ${partyLabel(s)}", color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 2)
            TextButton(modifier = Modifier.capWidth(), onClick = onClose) { Text("Hide", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (s.isHost) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Everyone can control playback", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            var on by remember { mutableStateOf(s.everyoneCanControl()) }
            Switch(on, { on = it; s.setEveryoneCanControl(it) }, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
        }
        // Recent reactions, inside the panel.
        val recent = reactions.filter { now - it.at < 4_000 }.takeLast(6)
        Row(Modifier.height(if (recent.isEmpty()) 0.dp else 52.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            recent.forEach { r -> Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(r.emoji, fontSize = 26.sp); Text(r.name, color = Muted, fontSize = 9.sp) } }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(chat) { c -> if (c.name.isEmpty()) Text(c.text, color = Muted, fontSize = 12.sp) else ChatBubble(c.name, c.text, c.mine) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            EMOJIS.forEach { e -> Text(e, fontSize = 22.sp, modifier = Modifier.clip(CircleShape).clickable { s.react(e) }.padding(4.dp)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                text, { text = it }, placeholder = { Text("Message", maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = true,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).onPreviewKeyEvent { e ->
                    if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.Enter && text.isNotBlank()) { s.sendChat(text); text = ""; true } else false
                },
            )
            IconButton(onClick = { s.sendChat(text); text = "" }, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = Accent) }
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

/**
 * A button that downloads [stream] for one of your groups (it downloads on every member's device).
 * Shown only if you host a group; with several, you pick which one.
 */
@Composable
fun ShareStreamButton(stream: app.kinostash.android.data.StreamItem, meta: app.kinostash.android.downloads.DownloadMeta, tint: Color = Accent) {
    val live by Core.groups.live.collectAsState()
    @Suppress("UNUSED_VARIABLE") val l = live
    val hosted = meta.metaId?.let(Core.groups::hostedFor) ?: Core.groups.hostedGroups()
    if (hosted.isEmpty()) return
    var pick by remember { mutableStateOf(false) }
    fun share(g: Group) {
        Core.groups.shareDownload(g.id, stream, meta)
        Core.platform.toast("Downloading for ${Core.groups.live.value[g.id]?.name ?: g.name}")
    }
    IconButton(onClick = { if (hosted.size == 1) share(hosted.single()) else pick = true }) {
        Icon(Icons.Outlined.Groups, "Download for a group", tint = tint)
    }
    if (pick) PickGroupDialog("Download for which group?", onlyHosted = true) { g -> pick = false; if (g != null) share(g) }
}

/** A round initial for a person or group, coloured from the name so each one is recognisable. */
@Composable
internal fun Avatar(name: String, size: androidx.compose.ui.unit.Dp = 36.dp, online: Boolean? = null) {
    val palette = listOf(0xFF8E6A2E, 0xFF2E6A8E, 0xFF6A2E8E, 0xFF2E8E5A, 0xFF8E2E4A, 0xFF5A5A8E)
    val bg = Color(palette[(name.hashCode() and 0x7fffffff) % palette.size])
    Box {
        Box(Modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
            Text(name.trim().split(' ').filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase().ifEmpty { "?" },
                fontWeight = FontWeight.Bold, fontSize = (size.value * 0.38f).sp, color = Color.White)
        }
        if (online != null) Box(
            Modifier.align(Alignment.BottomEnd).size(size * 0.3f).clip(CircleShape).background(Bg).padding(2.dp)
                .clip(CircleShape).background(if (online) Color(0xFF7CFC9A) else Muted),
        )
    }
}

private data class MineDl(val status: DownloadStatus, val pct: Int, val id: String)

/** "online", "seen 12m ago", "seen 3h ago", "seen yesterday", "seen 4 days ago", then a date. */
object SeenLabel {
    const val ONLINE_MS = 5 * 60_000L
    fun of(seen: Long, now: Long): String {
        val ago = now - seen
        return when {
            ago < ONLINE_MS -> "online"
            ago < 3_600_000 -> "seen ${ago / 60_000}m ago"
            ago < 86_400_000 -> "seen ${ago / 3_600_000}h ago"
            ago < 2 * 86_400_000 -> "seen yesterday"
            ago < 7 * 86_400_000 -> "seen ${ago / 86_400_000} days ago"
            else -> "seen ${dayLabel(seen)}"
        }
    }
}

/** Upcoming movie nights: what, when, whether it's downloaded here, and Start party when it's time. */
@Composable
internal fun MovieNightsSection(groupId: String, nights: List<app.kinostash.android.groups.MovieNight>, host: Boolean, mine: Map<String?, Pair<DownloadStatus, Int>>) {
    // Re-read the clock every 30 s so "in 12 min" and the Start button keep up.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(30_000); now = System.currentTimeMillis() } }
    Section("Movie & watch nights") {
        if (nights.isEmpty()) {
            Text("Plan one from any movie, show or episode: long-press it (right-click on desktop) → Plan a movie night / watch night. Everyone gets a reminder, " +
                "and it downloads to their devices beforehand so nobody streams live.", color = Muted, fontSize = 12.sp)
        }
        nights.forEach { n ->
            Card(colors = CardDefaults.cardColors(containerColor = if (n.canStart(now)) AccentDim else Surface2)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    coil3.compose.AsyncImage(
                        n.meta.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.width(44.dp).height(66.dp).clip(RoundedCornerShape(6.dp)).background(Surface1),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(n.meta.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${app.kinostash.android.groups.NightTimes.label(n.at, now)} · ${app.kinostash.android.groups.NightTimes.until(n.at, now)}",
                            color = Color.White, fontSize = 13.sp,
                        )
                        val st = mine[n.meta.videoId]
                        Text(
                            when {
                                st == null -> if (n.stream == null) "Planned by ${n.byName} · will stream" else "Planned by ${n.byName} · not downloaded here yet"
                                st.first == DownloadStatus.COMPLETED -> "Ready on this device"
                                st.first == DownloadStatus.FAILED -> "Download failed here"
                                else -> "Downloading here · ${st.second}%"
                            },
                            color = if (st?.first == DownloadStatus.COMPLETED) Accent else Muted, fontSize = 12.sp,
                        )
                        // Under the text, so a phone keeps the title and time on one line each.
                        if (n.canStart(now)) Button(
                            onClick = { WatchParties.startNight(groupId, n) },
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                            modifier = Modifier.padding(top = 8.dp),
                        ) { Icon(Icons.Outlined.Celebration, null, modifier = Modifier.size(18.dp)); Text("  Start party", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if (host || n.by == Core.groups.myId) IconButton(onClick = { Core.groups.cancelNight(groupId, n.id) }) { Icon(Icons.Outlined.Delete, "Cancel movie night", tint = Muted) }
                }
            }
        }
    }
}

/** The group's watchlist: suggestions with votes, most wanted first; plan a night straight from one. */
@Composable
internal fun WatchlistSection(groupId: String, items: List<app.kinostash.android.groups.WatchItem>, host: Boolean) {
    var plan by remember { mutableStateOf<app.kinostash.android.groups.WatchItem?>(null) }
    plan?.let { w -> PlanNightDialog(w.metaType, w.metaId, groupId = groupId) { plan = null } }
    val me = Core.groups.myId
    Section(if (items.isEmpty()) "Watchlist" else "Watchlist · ${items.size}") {
        if (items.isEmpty()) {
            Text("Suggest what to watch together: long-press any title (right-click on desktop) → Suggest to a group's watchlist. " +
                "Everyone can vote; the most wanted is on top.", color = Muted, fontSize = 12.sp)
        }
        items.forEachIndexed { i, w ->
            val voted = me in w.votes
            Row(verticalAlignment = Alignment.CenterVertically) {
                coil3.compose.AsyncImage(
                    w.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.width(40.dp).height(60.dp).clip(RoundedCornerShape(6.dp)).background(Surface2),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(w.name, color = Color.White, fontSize = 14.sp, fontWeight = if (i == 0 && w.votes.size > 1) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (i == 0 && w.votes.size > 1) "★ Most wanted" else "Suggested by " + (if (w.by == me) "you" else w.byName),
                        color = if (i == 0 && w.votes.size > 1) Accent else Muted, fontSize = 12.sp, maxLines = 1,
                    )
                }
                // Vote: a pill with the count, filled when you've voted.
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(if (voted) AccentDim else Surface2)
                        .clickable { Core.groups.vote(groupId, w.metaId, !voted) }.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.ThumbUp, if (voted) "Remove your vote" else "Vote", tint = if (voted) Color.White else Muted, modifier = Modifier.size(16.dp))
                    Text("  ${w.votes.size}", color = if (voted) Color.White else Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                TextButton(modifier = Modifier.capWidth(), onClick = { plan = w }) { Text("Plan", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (host || w.by == me) IconButton(onClick = { Core.groups.removeFromWatchlist(groupId, w.metaId) }) { Icon(Icons.Outlined.Delete, "Remove from watchlist", tint = Muted, modifier = Modifier.size(20.dp)) }
            }
        }
    }
}

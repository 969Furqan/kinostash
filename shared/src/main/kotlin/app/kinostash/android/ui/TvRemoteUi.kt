package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.DeviceLink
import app.kinostash.android.data.TvLink
import app.kinostash.android.player.PlayRequest
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Which TV's remote is showing (null: none). */
object TvRemote {
    var open by appState { mutableStateOf<DeviceLink?>(null) }
    /** Choosing a TV for this request (several are linked). */
    var choosing by appState { mutableStateOf<Pair<PlayRequest, Long?>?>(null) }

    /** Send [req] to your TV (asking which one when there are several), then show the remote. */
    fun send(req: PlayRequest, resumeMs: Long? = null) {
        val tvs = TvLink.links.value
        when (tvs.size) {
            0 -> Core.platform.toast("No TV linked yet: Settings › Profiles & Stremio account › Your TV")
            1 -> sendTo(tvs[0], req, resumeMs)
            else -> choosing = req to resumeMs
        }
    }

    fun sendTo(tv: DeviceLink, req: PlayRequest, resumeMs: Long?) {
        Core.platform.toast("Sending to ${tv.name}…")
        Core.appScope.launch {
            val ok = TvLink.playOnTv(tv, req, resumeMs)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (ok) open = tv else Core.platform.toast("${tv.name} didn't answer. Open Kinostash on the TV and try again.", long = true)
            }
        }
    }
}

/** "Play on TV" next to Play, when a TV is linked. */
@Composable
fun PlayOnTvButton(req: () -> PlayRequest?, modifier: Modifier = Modifier) {
    val tvs by TvLink.links.collectAsState()
    if (tvs.isEmpty()) return
    OutlinedButton(onClick = { req()?.let { TvRemote.send(it) } }, modifier = modifier) {
        Icon(Icons.Outlined.Cast, null, tint = Accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (tvs.size == 1) "Play on ${tvs[0].name}" else "Play on TV", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The remote and the TV chooser, over the app (phone and computer roots). */
@Composable
fun TvRemoteHost() {
    TvRemote.choosing?.let { (req, resume) ->
        val tvs by TvLink.links.collectAsState()
        AlertDialog(
            onDismissRequest = { TvRemote.choosing = null },
            title = { Text("Play on which TV?") },
            text = {
                Column {
                    tvs.forEach { tv ->
                        Text(tv.name, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { TvRemote.choosing = null; TvRemote.sendTo(tv, req, resume) }.padding(12.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { TvRemote.choosing = null }) { Text("Cancel") } },
        )
    }
    val tv = TvRemote.open ?: return
    RemoteDialog(tv) { TvRemote.open = null }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** What the TV is playing, and its buttons. */
@Composable
private fun RemoteDialog(tv: DeviceLink, onClose: () -> Unit) {
    val all by TvLink.nowPlaying.collectAsState()
    val now = all[tv.id]
    // The TV reports every couple of seconds; between reports, the position moves on by itself.
    var tick by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(500); tick = System.currentTimeMillis() } }
    var dragging by remember { mutableStateOf<Float?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tv.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                if (now == null) {
                    Text("Waiting for ${tv.name}… (Kinostash has to be open on it)", color = Muted, fontSize = 14.sp)
                    return@Column
                }
                val pos = (now.positionMs + if (now.playing) (tick - now.at).coerceIn(0, 5_000) else 0).coerceAtMost(now.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (now.poster != null) AsyncImage(now.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.width(54.dp).height(80.dp).clip(RoundedCornerShape(6.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(now.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        now.label?.let { Text(it, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (now.durationMs > 0) {
                    Slider(
                        value = dragging ?: (pos.toFloat() / now.durationMs).coerceIn(0f, 1f),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = { dragging?.let { TvLink.command(tv, "seekTo", (it * now.durationMs).toLong()) }; dragging = null },
                        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(fmt(dragging?.let { (it * now.durationMs).toLong() } ?: pos), fontSize = 12.sp, color = Muted)
                        Spacer(Modifier.weight(1f))
                        Text(fmt(now.durationMs), fontSize = 12.sp, color = Muted)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { TvLink.command(tv, "seek", -10_000) }) { Icon(Icons.Outlined.Replay10, "Back 10 seconds") }
                    Box(Modifier.size(56.dp).clip(CircleShape).background(Accent).clickable { TvLink.command(tv, "toggle") }, contentAlignment = Alignment.Center) {
                        Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", tint = Color(0xFF1A1205), modifier = Modifier.size(30.dp))
                    }
                    IconButton(onClick = { TvLink.command(tv, "seek", 10_000) }) { Icon(Icons.Outlined.Forward10, "Forward 10 seconds") }
                    if (now.hasNext) IconButton(onClick = { TvLink.command(tv, "next") }) { Icon(Icons.Outlined.SkipNext, "Next episode") }
                    IconButton(onClick = { TvLink.command(tv, "stop"); onClose() }) { Icon(Icons.Outlined.Stop, "Stop") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** Settings: sign in a TV with its code, and the TVs linked to this device. */
@Composable
internal fun TvLinksCard() {
    val tvs by TvLink.links.collectAsState()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Section("Your TV") {
        Text(
            "Install Kinostash on your TV and choose \"Sign in with your phone\": it shows a code. Type it here and the TV gets your Stremio account (or your addons) and debrid service, no typing with the remote. Then Play on TV sends what you pick to it, and this works as its remote.",
            color = Muted, fontSize = 13.sp,
        )
        val ready = code.isNotBlank() && !busy
        val signIn: () -> Unit = {
            busy = true; error = null; result = null
            scope.launch {
                runCatching { TvLink.signInTv(code) }.onSuccess { result = it; code = "" }.onFailure { error = it.message ?: "Couldn't sign in the TV" }
                busy = false
            }
        }
        MainWithAction(minMain = 160.dp, main = {
            OutlinedTextField(
                code, { code = it.uppercase().take(9); error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = lastField(), keyboardActions = submit(ready, signIn),
                placeholder = { Text("TV code, e.g. K7QP-4XMA", maxLines = 1) }, isError = error != null,
                supportingText = (error ?: result)?.let { t -> { Text(t) } },
            )
        }) {
            Button(enabled = ready, colors = ButtonDefaults.buttonColors(containerColor = Accent), onClick = signIn) { Text(if (busy) "Signing in…" else "Sign in TV", maxLines = 1) }
        }
        tvs.forEach { tv ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Cast, null, tint = Accent)
                Spacer(Modifier.width(10.dp))
                Text(tv.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { TvRemote.open = tv }) { Text("Remote", color = Accent, maxLines = 1) }
                TextButton(onClick = { TvLink.forget(tv) }) { Text("Unlink", color = Muted, maxLines = 1) }
            }
        }
    }
}

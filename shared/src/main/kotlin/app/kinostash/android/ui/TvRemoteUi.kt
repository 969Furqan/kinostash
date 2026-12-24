package app.kinostash.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.cast.HomeTvs
import app.kinostash.android.cast.Renderer
import app.kinostash.android.data.DeviceLink
import app.kinostash.android.data.TvLink
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.launch

/** Playing on a TV: one with Kinostash on it that's linked with this device ([TvLink]), or any other at home ([HomeTvs]). */
object TvRemote {
    /** Which linked TV's remote is showing (null: none). */
    var open by appState { mutableStateOf<DeviceLink?>(null) }
    /** The remote for what's on a TV at home from here is showing. */
    var home by appState { mutableStateOf(false) }
    val showing: Boolean get() = open != null || home
    /** Choosing a TV for this. */
    var choosing by appState { mutableStateOf<Pair<PlayRequest, Long?>?>(null) }
    /** Something's on a TV, and this is to be played now: there, or here (the second)? */
    var where by appState { mutableStateOf<Pair<PlayRequest, () -> Unit>?>(null) }

    /** Send [req] to a TV (asking which one, unless there's only one it could be), then show the remote. */
    fun send(req: PlayRequest, resumeMs: Long? = null) {
        val tvs = TvLink.links.value
        if (tvs.size == 1 && HomeTvs.found.value.isEmpty() && !HomeTvs.known) return sendTo(tvs[0], req, resumeMs)
        HomeTvs.look()
        choosing = req to resumeMs
    }

    fun sendTo(tv: DeviceLink, req: PlayRequest, resumeMs: Long?) {
        Core.platform.toast("Sending to ${tv.name}…")
        Core.appScope.launch {
            val ok = TvLink.playOnTv(tv, req.copy(filePath = null, downloadId = null), resumeMs) // (this device's files aren't there)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (ok) open = tv else Core.platform.toast("${tv.name} didn't answer. Open Kinostash on the TV and try again.", long = true)
            }
        }
    }

    fun sendTo(tv: Renderer, req: PlayRequest, resumeMs: Long?) {
        if (HomeTvs.play(tv, req, resumeMs)) home = true else Core.platform.toast("There's no way to ${tv.name} from here. Is this device still in the same network?", long = true)
    }
}

/** "Play on TV" next to Play, when there's a TV: a linked one, or one at home (looked for now and then; [quietly] false: only once one has been used). */
@Composable
fun PlayOnTvButton(req: () -> PlayRequest?, modifier: Modifier = Modifier, quietly: Boolean = true) {
    val tvs by TvLink.links.collectAsState()
    val found by HomeTvs.found.collectAsState()
    LaunchedEffect(Unit) { if (HomeTvs.known || quietly && Core.platform.isUnmetered()) HomeTvs.look(again = false) }
    if (tvs.isEmpty() && found.isEmpty() && !HomeTvs.known) return
    OutlinedButton(onClick = { req()?.let { TvRemote.send(it) } }, modifier = modifier) {
        Icon(Icons.Outlined.Cast, null, tint = Accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text((tvs.map { it.name } + found.map { it.name }).singleOrNull()?.let { "Play on $it" } ?: "Play on TV", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The remotes and the TV chooser, over the app (phone and computer roots). */
@Composable
fun TvRemoteHost() {
    TvRemote.choosing?.let { (req, resume) -> WhichTv(req, resume) { TvRemote.choosing = null } }
    TvRemote.where?.let { (req, here) -> WhereToPlay(req, here) { TvRemote.where = null } }
    if (TvRemote.home) {
        val on = HomeTvs.on.collectAsState().value
        if (on != null) HomeTvRemote(on) { TvRemote.home = false } else LaunchedEffect(Unit) { TvRemote.home = false }
    }
    val tv = TvRemote.open ?: return
    RemoteDialog(tv) { TvRemote.open = null }
}

/** What a linked TV is playing, and its buttons. */
@Composable
private fun RemoteDialog(tv: DeviceLink, onClose: () -> Unit) {
    val all by TvLink.nowPlaying.collectAsState()
    val now = all[tv.id]
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tv.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            if (now == null) Text("Waiting for ${tv.name}… (Kinostash has to be open on it)", color = Muted, fontSize = 14.sp)
            else RemoteFace(
                now, onTo = { TvLink.command(tv, "seekTo", it) }, onBy = { TvLink.command(tv, "seek", it) }, onToggle = { TvLink.command(tv, "toggle") },
                onNext = { TvLink.command(tv, "next") }, onStop = { TvLink.command(tv, "stop"); onClose() },
            )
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
            "Any TV at home: open a film and choose Play on TV. Most by Samsung, LG, Sony, Panasonic, Philips and others play it straight from this device, without an app on them.\n\n" +
                "An Android TV can have Kinostash itself: install it there and choose \"Sign in with your phone\". It shows a code; type it here, and the TV gets your Stremio account (or your addons) and debrid service. Then Play on TV sends what you pick to it, and this works as its remote.",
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

package app.kinostash.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.CastConnected
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.cast.AppWorld
import app.kinostash.android.cast.Casting
import app.kinostash.android.cast.HomeTvs
import app.kinostash.android.cast.Renderer
import app.kinostash.android.cast.Renderers
import app.kinostash.android.data.TvLink
import app.kinostash.android.data.TvNowPlaying
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

/** This device's player, unless something's on a TV from here: then it's asked where (see [WhereToPlay]). */
class HereOrOnTv(private val here: PlayerLauncher) : PlayerLauncher {
    override fun play(req: PlayRequest) { if (onTv() && req.party == null) TvRemote.where = Pair(req) { here.play(req) } else here.play(req) }
    override fun playDownload(d: DownloadItem) { if (onTv()) TvRemote.where = Pair(with(AppWorld) { d.request() }) { here.playDownload(d) } else here.playDownload(d) }
    private fun onTv() = HomeTvs.on.value?.over?.value == false
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Where [now] is by now: it's told every second or two, and goes on by itself in between. */
@Composable
internal fun placeOf(now: TvNowPlaying): Long {
    var tick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(500); tick = System.currentTimeMillis() } }
    return (now.positionMs + if (now.playing) (tick - now.at).coerceIn(0, 5_000) else 0).coerceAtMost(now.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
}

/** What's on a TV, and the buttons for it: the same for one with Kinostash on it and for any other. */
@Composable
internal fun RemoteFace(now: TvNowPlaying, onTo: (Long) -> Unit, onBy: (Long) -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onStop: () -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val pos = placeOf(now)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        WhatsOn(now.title, now.label, now.poster)
        Spacer(Modifier.height(12.dp))
        if (now.durationMs > 0) {
            Slider(
                value = dragging ?: (pos.toFloat() / now.durationMs).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { onTo((it * now.durationMs).toLong()) }; dragging = null },
                colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
            )
            Row(Modifier.fillMaxWidth()) {
                Text(fmt(dragging?.let { (it * now.durationMs).toLong() } ?: pos), fontSize = 12.sp, color = Muted)
                Spacer(Modifier.weight(1f))
                Text(fmt(now.durationMs), fontSize = 12.sp, color = Muted)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onBy(-10_000) }) { Icon(Icons.Outlined.Replay10, "Back 10 seconds") }
            Box(Modifier.size(56.dp).clip(CircleShape).background(Accent).clickable(onClick = onToggle), contentAlignment = Alignment.Center) {
                Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", tint = Color(0xFF1A1205), modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = { onBy(10_000) }) { Icon(Icons.Outlined.Forward10, "Forward 10 seconds") }
            if (now.hasNext) IconButton(onClick = onNext) { Icon(Icons.Outlined.SkipNext, "Next episode") }
            IconButton(onClick = onStop) { Icon(Icons.Outlined.Stop, "Stop") }
        }
    }
}

@Composable
private fun WhatsOn(title: String, label: String?, poster: String?) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    if (poster != null) { AsyncImage(poster, null, contentScale = ContentScale.Crop, modifier = Modifier.width(54.dp).height(80.dp).clip(RoundedCornerShape(6.dp))); Spacer(Modifier.width(12.dp)) }
    Column(Modifier.weight(1f)) {
        Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        label?.let { Text(it, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Busy(text: String) = Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(16.dp), color = Accent, strokeWidth = 2.dp)
    Spacer(Modifier.width(12.dp))
    Text(text, color = Muted, fontSize = 14.sp)
}

/** Which TV: those with Kinostash on them that are linked with this device, and all others at home that can do it. */
@Composable
internal fun WhichTv(req: PlayRequest, resume: Long?, onClose: () -> Unit) {
    val linked by TvLink.links.collectAsState()
    val found by HomeTvs.found.collectAsState()
    val looking by HomeTvs.looking.collectAsState()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Play on which TV?") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                linked.forEach { tv -> OneTv(Icons.Outlined.Cast, tv.name, "With Kinostash on it") { onClose(); TvRemote.sendTo(tv, req, resume) } }
                found.forEach { tv -> OneTv(Icons.Outlined.Tv, tv.name, about(tv)) { onClose(); TvRemote.sendTo(tv, req, resume) } }
                if (looking) Busy("Looking for TVs…")
                else if (found.isEmpty()) Text(
                    if (remember { Renderers.homes() }.isEmpty()) "To find your TV, this device has to be in your home network. Connect to your Wi-Fi and look again."
                    else "No other TV found. It has to be switched on, and in the same network as this device. Most TVs by Samsung, LG, Sony, Panasonic, Philips and others can play from here, without an app on them.",
                    color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cancel", maxLines = 1) } },
        dismissButton = { if (!looking) TextButton(onClick = { HomeTvs.look() }) { Text("Look again", color = Accent, maxLines = 1) } },
    )
}

/** "LG Electronics · LG TV"; what's in its name already isn't said again. */
private fun about(tv: Renderer): String = listOf(tv.maker, tv.model).map { it.trim() }.filter { it.isNotBlank() && !tv.name.contains(it, true) }.distinct().joinToString(" · ").ifBlank { "In your home network" }

@Composable
private fun OneTv(icon: ImageVector, name: String, about: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(icon, null, tint = Accent, modifier = Modifier.size(24.dp))
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(about, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Something's on the TV, and now this: there, or here? */
@Composable
internal fun WhereToPlay(req: PlayRequest, here: () -> Unit, onClose: () -> Unit) {
    val on = HomeTvs.on.collectAsState().value
    if (on == null) { LaunchedEffect(Unit) { onClose(); here() }; return }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Play it where?") },
        text = {
            Column {
                OneTv(Icons.Outlined.Tv, on.tv.name, "Instead of what's on there now") { onClose(); TvRemote.sendTo(on.tv, req, null) }
                OneTv(Icons.Filled.PlayArrow, "This device", "The TV goes on as it is") { onClose(); here() }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cancel", maxLines = 1) } },
    )
}

/** What's on a TV from here, and its remote. */
@Composable
internal fun HomeTvRemote(c: Casting, onClose: () -> Unit) {
    val now by c.now.collectAsState(); val note by c.note.collectAsState(); val trouble by c.trouble.collectAsState(); val volume by c.volume.collectAsState(); val req by c.request.collectAsState()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(c.tv.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                val on = now
                if (on != null && trouble == null) RemoteFace(on, c::seekTo, c::seekBy, c::toggle, c::next) { c.stop(); onClose() } else WhatsOn(req.metaName.ifBlank { req.title }, req.label, req.poster)
                val skip by c.skip.collectAsState()
                skip?.takeIf { trouble == null && on != null }?.let { s ->
                    Button(onClick = { c.seekTo(s.to) }, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF111111)), modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp)) { Text(s.label, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                }
                note?.let { Busy(it) }
                trouble?.let { Text(it, color = Color(0xFFFFB4A8), fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp)) }
                val v = volume
                if (on != null && trouble == null && v != null) Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { c.louder(-2) }) { Icon(Icons.AutoMirrored.Outlined.VolumeDown, "Quieter") }
                    Text("$v", color = Muted, fontSize = 14.sp)
                    IconButton(onClick = { c.louder(2) }) { Icon(Icons.AutoMirrored.Outlined.VolumeUp, "Louder") }
                }
                if (on != null && trouble == null) Text(
                    if (req.stream?.let(AppWorld::silentOnMany) == true) "No sound? This copy's (DTS or TrueHD) isn't one every TV plays. Try one of the other copies."
                    else "Another sound or other subtitles that are in the film: with the TV's own remote.", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        },
        confirmButton = {
            if (trouble != null) {
                if (req.metaId.isNotBlank() && req.stream != null) TextButton(onClick = { onClose(); Incoming.openCopies(req.metaType, req.metaId, req.videoId) }) { Text("Other copies", color = Accent, maxLines = 1) }
                TextButton(onClick = { c.again() }) { Text("Try again", color = Accent, maxLines = 1) }
            } else TextButton(onClick = onClose) { Text("Close", maxLines = 1) }
        },
        dismissButton = {
            if (now == null || trouble != null) TextButton(onClick = { c.stop(); onClose() }) { Text(if (trouble != null) "End it" else "Cancel", maxLines = 1) }
            else if (req.metaId.isNotBlank() && req.stream != null) TextButton(onClick = { onClose(); Incoming.openCopies(req.metaType, req.metaId, req.videoId) }) { Text("Other copies", color = Accent, maxLines = 1) }
        },
    )
}

/** While something's on a TV from here: what, and where it is. A tap opens the remote. */
@Composable
fun OnTvBar(modifier: Modifier = Modifier) {
    val on by HomeTvs.on.collectAsState()
    var last by remember { mutableStateOf<Casting?>(null) }
    if (on != null && last !== on) last = on
    AnimatedVisibility(on != null, modifier, enter = Motion.riseIn(), exit = Motion.riseOut()) {
        val c = last ?: return@AnimatedVisibility
        val now by c.now.collectAsState(); val note by c.note.collectAsState(); val trouble by c.trouble.collectAsState(); val req by c.request.collectAsState()
        Row(Modifier.fillMaxWidth().background(Surface2).clickable { TvRemote.home = true }.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CastConnected, null, tint = Accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(listOfNotNull(req.metaName.ifBlank { req.title }, req.label).joinToString(" · "), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val at = now
                Text(
                    trouble ?: if (at == null) "${c.tv.name}: ${note ?: "getting it ready…"}" else "On ${c.tv.name} · ${fmt(placeOf(at))}" + if (at.durationMs > 0) " of ${fmt(at.durationMs)}" else "",
                    color = if (trouble != null) Color(0xFFFFB4A8) else Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val skip by c.skip.collectAsState()
            skip?.takeIf { now != null && trouble == null }?.let { s -> TextButton(onClick = { c.seekTo(s.to) }) { Text(s.label, color = Accent, maxLines = 1) } }
            if (now != null && trouble == null) IconButton(onClick = { c.toggle() }) { Icon(if (now?.playing == true) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now?.playing == true) "Pause on the TV" else "Play on the TV", tint = Color.White) }
            IconButton(onClick = { c.stop() }) { Icon(Icons.Outlined.Stop, "Stop on the TV", tint = Color.White) }
        }
    }
}

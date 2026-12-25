package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.Partial
import app.kinostash.android.data.ReleaseName
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamLabels
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.UniqueKeys
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.CopyChange
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The playable copies of a film or an episode as they stand, best first: [list] grows while addons
 * are still answering ([loading]); [failed] are the ones that didn't. [again] asks them all afresh.
 */
class Copies(
    val list: List<StreamItem>, val loading: Boolean, val failed: List<String>, /** It goes on asking the [failed] ones by itself. */ val asking: Boolean = false,
    /** Where else it can be watched. */ val elsewhere: List<StreamItem> = emptyList(), /** No addon can be asked for this show. */ val unlisted: Boolean = false, val again: () -> Unit,
)

private class CopiesRun {
    var list by mutableStateOf<List<StreamItem>>(emptyList())
    var loading by mutableStateOf(true)
    var failed by mutableStateOf<List<String>>(emptyList())
    var asking by mutableStateOf(false)
    var elsewhere by mutableStateOf<List<StreamItem>>(emptyList())
    var unlisted by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
}

/**
 * Every copy of [videoId], each addon's as soon as it answers (merged, without repeats, sorted), so
 * the quickest addon's can be picked while a slow one is still thinking. Asked again (by hand, or by
 * itself when the internet comes back after some were left out), the ones already listed stay up
 * until there's as much to put in their place.
 */
@Composable
fun rememberCopies(type: String, videoId: String): Copies {
    val run = remember(type, videoId) { CopiesRun() }
    LaunchedEffect(run, run.attempt) {
        fun take(p: Partial<StreamItem>) {
            val playable = p.items.filter { it.isPlayable }
            if (if (p.complete) playable.isNotEmpty() || p.failed.isEmpty() else playable.size >= run.list.size) run.list = playable
            p.items.filter { it.opensElsewhere }.let { if (p.complete || it.size >= run.elsewhere.size) run.elsewhere = it }
            run.failed = if (p.complete) p.failed else emptyList()
            run.loading = !p.complete
        }
        val missing = run.failed.isNotEmpty()
        run.loading = true
        run.failed = emptyList()
        run.asking = false
        // "Try again" asks the addons that didn't answer; when all did, every one of them afresh instead of reusing the last answers.
        val more = if (run.attempt > 0 && missing) Core.addons.askMissing(type, videoId, now = true) else null
        if (more != null) take(more) else Core.addons.streamsFlow(type, videoId, fresh = run.attempt > 0).collect(::take)
        if (run.list.isNotEmpty()) Core.waiting.remove(videoId) // (there it is)
        run.unlisted = run.list.isEmpty() && Core.addons.isUnlisted(type, videoId)
        // An addon that stumbled, or needs longer than anyone waits, often has it a little later: while the list is open, it's asked again by itself.
        for (pause in ASK_AGAIN_MS) {
            if (run.failed.isEmpty()) break
            run.asking = true
            delay(pause)
            Connectivity.online.first { it }
            Core.addons.askMissing(type, videoId)?.let(::take)
        }
        run.asking = false
    }
    OnReconnect { if (run.failed.isNotEmpty() || (!run.loading && run.list.isEmpty())) run.attempt++ }
    return Copies(run.list, run.loading, run.failed, run.asking, run.elsewhere, run.unlisted) { run.attempt++ }
}

/** How long after an addon didn't answer it's asked again, and again. */
private val ASK_AGAIN_MS = longArrayOf(4_000, 15_000, 30_000, 60_000)

/** Opens the phone's and Windows' player's [CopyList]; says which [quality] is on, where there's room ([label]). */
@Composable
fun QualityButton(quality: String?, label: Boolean = true, onClick: () -> Unit) {
    val text = VideoQuality.label(quality)?.takeIf { label }
    if (text == null) IconButton(onClick = onClick) { Icon(Icons.Outlined.SwapHoriz, "Quality and source", tint = Color.White) }
    else TextButton(onClick = onClick) {
        Icon(Icons.Outlined.SwapHoriz, "Quality and source", tint = Color.White)
        Spacer(Modifier.width(4.dp))
        Text(text, color = Color.White, maxLines = 1)
    }
}

/** A quality to change to, by way of [s]. It says what that copy is like: a 4K that hardly anybody shares will keep stopping. */
@Composable
private fun QualityChip(s: StreamItem, on: Boolean, next: Boolean, sound: SoundWish, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.clip(shape).background(if (on) Accent.copy(alpha = 0.16f) else Color(0x14FFFFFF)).border(1.dp, if (on) Accent else Color(0x26FFFFFF), shape)
            .selectable(selected = on, role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(VideoQuality.label(s.quality).orEmpty(), color = if (on) Accent else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(if (on) "Playing now" else if (next) "Getting ready…" else StreamLabels.brief(s, sound), color = Muted, fontSize = 11.sp, maxLines = 1)
    }
}

/** While another copy gets ready to take the place of the one that's on ([CopyChange]): which one, and what you can do about it ([buttons]). */
@Composable
fun CopyChangeNote(change: CopyChange, modifier: Modifier = Modifier, buttons: Boolean = true) {
    val next = change.next.value ?: return
    Row(
        modifier.clip(RoundedCornerShape(24.dp)).background(Color(0xCC15161B)).padding(start = 14.dp, end = if (buttons) 2.dp else 14.dp).height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(14.dp), color = Accent, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text((VideoQuality.label(next.quality) ?: "The other copy") + " is getting ready", color = Color.White, fontSize = 13.sp, maxLines = 1)
        if (buttons) {
            TextButton(onClick = change::now) { Text("Change now", color = Accent, fontSize = 13.sp, maxLines = 1) }
            IconButton(onClick = change::cancel, Modifier.size(36.dp)) { Icon(Icons.Outlined.Close, "Stay with this copy", Modifier.size(18.dp), tint = Color.White) }
        }
    }
}

/**
 * What to change to while watching ("Quality and source" in the phone's and Windows' player): one
 * copy for each quality, a tap away, and below them all copies. [playing] is the one on now (null: a
 * download); [broken]: it doesn't play. [next]: the one that's getting ready to take its place. [wish]: what it should sound like.
 */
@Composable
fun CopyList(copies: Copies, playing: StreamItem?, broken: Boolean = false, next: StreamItem? = null, wish: (List<StreamItem>) -> SoundWish = { SoundWish.ANY }, onPick: (StreamItem) -> Unit) {
    val sound = remember(copies.list) { wish(copies.list) }
    val list = remember(copies.list) { sound.order(copies.list) }
    Column {
        if (list.isEmpty()) {
            if (copies.loading) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Asking your addons…", color = Muted)
            } else {
                val (head, body) = StreamsNotice.empty(copies.failed, copies.asking)
                Text(head, fontWeight = FontWeight.SemiBold)
                Text(body, color = Muted, fontSize = 13.sp)
                TextButton(onClick = copies.again) { Text("Try again", color = Accent, maxLines = 1) }
            }
            return@Column
        }
        if (copies.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = Color.Transparent)
        val qualities = remember(list, playing, broken) { StreamPicker.perQuality(list, playing, broken, sound).takeIf { it.size > 1 }.orEmpty() }
        // Better copies from slower addons go in above the ones showing: stay with the best.
        val state = rememberLazyListState()
        KeepTop(state, list)
        val keys = remember(list) { UniqueKeys.of(list) { it.key } }
        // (All of it scrolls: on a phone held sideways there's little room.)
        LazyColumn(Modifier.heightIn(max = 400.dp), state) {
            if (qualities.isNotEmpty()) item(key = "qualities") {
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in qualities) QualityChip(s, on = !broken && s.key == playing?.key, next = s.key == next?.key, sound) { onPick(s) }
                }
            }
            StreamsNotice.missing(copies.failed, copies.asking)?.let { note ->
                item(key = "missing") {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(note, fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                        TextButton(onClick = copies.again) { Text("Try again", color = Accent, maxLines = 1) }
                    }
                }
            }
            if (qualities.isNotEmpty()) item(key = "all") { Text("All copies", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp)) }
            items(list.size, key = { keys[it] }) { i ->
                val s = list[i]
                val on = s.key == playing?.key
                SoundHeading(sound, list, i)
                Column(Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 8.dp)) {
                    Text(
                        listOfNotNull(VideoQuality.label(s.quality), s.other, sound.label(s), sound.subtitles(s), s.sizeLabel, s.seeders?.let { "👤 $it" }, s.sourceLabel).joinToString(" · ") + if (s.key == next?.key) "  (getting ready)" else if (!on) "" else if (broken) "  (doesn't play)" else "  (playing)",
                        color = if (on) Accent else Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(ReleaseName.readable(s.description), color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

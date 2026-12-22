package app.kinostash.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.ReleaseName
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.UniqueKeys
import app.kinostash.android.data.VideoQuality

/**
 * The playable copies of a film or an episode as they stand, best first: [list] grows while addons
 * are still answering ([loading]); [failed] are the ones that didn't. [again] asks them all afresh.
 */
class Copies(val list: List<StreamItem>, val loading: Boolean, val failed: List<String>, val again: () -> Unit)

private class CopiesRun {
    var list by mutableStateOf<List<StreamItem>>(emptyList())
    var loading by mutableStateOf(true)
    var failed by mutableStateOf<List<String>>(emptyList())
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
        run.loading = true
        run.failed = emptyList()
        // "Try again" asks every addon afresh instead of reusing the last answers.
        Core.addons.streamsFlow(type, videoId, fresh = run.attempt > 0).collect { p ->
            val playable = p.items.filter { it.isPlayable }
            if (if (p.complete) playable.isNotEmpty() || p.failed.isEmpty() else playable.size >= run.list.size) run.list = playable
            run.failed = if (p.complete) p.failed else emptyList()
            run.loading = !p.complete
        }
    }
    OnReconnect { if (run.failed.isNotEmpty() || (!run.loading && run.list.isEmpty())) run.attempt++ }
    return Copies(run.list, run.loading, run.failed) { run.attempt++ }
}

/** The copies to switch to while watching ("Change source" in the phone's and Windows' player); [playing] is the [StreamItem.key] of the one on now. */
@Composable
fun CopyList(copies: Copies, playing: String?, onPick: (StreamItem) -> Unit) {
    val list = copies.list
    Column {
        if (list.isEmpty()) {
            if (copies.loading) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Asking your addons…", color = Muted)
            } else {
                val (head, body) = StreamsNotice.empty(copies.failed)
                Text(head, fontWeight = FontWeight.SemiBold)
                Text(body, color = Muted, fontSize = 13.sp)
                TextButton(onClick = copies.again) { Text("Try again", color = Accent, maxLines = 1) }
            }
            return@Column
        }
        if (copies.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = Color.Transparent)
        StreamsNotice.missing(copies.failed)?.let { note ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(note, fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                TextButton(onClick = copies.again) { Text("Try again", color = Accent, maxLines = 1) }
            }
        }
        // Better copies from slower addons go in above the ones showing: stay with the best.
        val state = rememberLazyListState()
        KeepTop(state, list)
        val keys = remember(list) { UniqueKeys.of(list) { it.key } }
        LazyColumn(Modifier.heightIn(max = 400.dp), state) {
            items(list.size, key = { keys[it] }) { i ->
                val s = list[i]
                val on = s.key == playing
                Column(Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 8.dp)) {
                    Text(
                        listOfNotNull(VideoQuality.label(s.quality), s.sizeLabel, s.seeders?.let { "👤 $it" }, s.sourceLabel).joinToString(" · ") + if (on) "  (playing)" else "",
                        color = if (on) Accent else Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(ReleaseName.readable(s.description), color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

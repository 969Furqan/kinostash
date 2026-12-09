package app.kinostash.android.player

import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.TitleActions
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Up next" for series, shared by both players: near the end of an episode a card counts down
 * and then plays the next one (your download, or the best stream), unless you cancel. The next
 * episode's streams are fetched a couple of minutes early so it starts straight away.
 */
class UpNext(private val req: PlayRequest, private val scope: CoroutineScope, private val leave: () -> Unit = {}) {
    val next = mutableStateOf<Pair<MetaDetail, Video>?>(null)
    /** Seconds until it plays while the card is up; null when it isn't. */
    val countdown = mutableStateOf<Int?>(null)
    private var dismissed = false
    private var prefetched = false
    private var job: Job? = null

    init {
        if (req.metaType == "series" && req.party == null) scope.launch {
            val meta = runCatching { MetaCache.load(req.metaType, req.metaId) }.getOrNull() ?: return@launch
            next.value = TitleActions.nextEpisode(meta, req.videoId)?.let { meta to it }
        }
    }

    /** Called with each position update from the player. */
    fun onProgress(positionMs: Long, durationMs: Long) {
        val (meta, video) = next.value ?: return
        if (durationMs < 5 * 60_000 || positionMs <= 0) return // not for trailers, clips, or before playback starts
        val left = durationMs - positionMs
        if (left < 3 * 60_000 && !prefetched) {
            prefetched = true
            Core.addons.prefetchStreams(meta.type, video.id)
        }
        when {
            // Sleep timer set to stop after this episode: no countdown to the next one.
            left <= CARD_MS && !dismissed && job == null && !SleepTimer.stopsAfterEpisode -> job = scope.launch {
                for (s in COUNTDOWN_S downTo 1) { countdown.value = s; delay(1_000) }
                playNow()
            }
            // Seeked back out of the credits: put the card away (it comes back at the end).
            left > CARD_MS + 2_000 && job != null -> { job?.cancel(); job = null; countdown.value = null }
        }
    }

    /** The episode ended. Returns true if the next one is starting (so the player shouldn't just close). */
    fun onEnded(): Boolean {
        if (SleepTimer.consumeEndOfEpisode()) { Core.platform.toast("Sleep timer: stopped after this episode"); return false }
        if (next.value == null || dismissed) return false
        playNow()
        return true
    }

    fun playNow() {
        val (meta, video) = next.value ?: return
        job?.cancel(); job = null; countdown.value = null
        dismissed = true
        Core.appScope.launch {
            val problem = TitleActions.playBest(meta, video)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (problem != null) Core.platform.toast(problem) else leave() // the next episode's player is open
            }
        }
    }

    fun dismiss() {
        dismissed = true
        job?.cancel(); job = null
        countdown.value = null
    }

    private companion object {
        const val CARD_MS = 30_000L
        const val COUNTDOWN_S = 10
    }
}

/** The "Up next" card, bottom-right over the video. */
@Composable
fun UpNextCard(u: UpNext, modifier: Modifier = Modifier) {
    val seconds = u.countdown.value
    val (meta, video) = u.next.value ?: return
    AnimatedVisibility(seconds != null, modifier, enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut() + slideOutHorizontally { it / 3 }) {
        Column(
            Modifier.width(320.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE6101114)).padding(14.dp),
        ) {
            Row {
                AsyncImage(
                    video.thumbnail ?: meta.background ?: meta.poster, null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.width(112.dp).height(64.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1C1D22)),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Up next", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(TitleActions.label(video), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("Playing in ${seconds ?: 0}s", color = Muted, fontSize = 12.sp)
                }
            }
            // What the next episode is about, so you can decide before it starts.
            video.overview?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = Color(0xFFB8BCC6), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(10.dp))
            // Fills smoothly through each second instead of stepping once a second.
            val fill by androidx.compose.animation.core.animateFloatAsState(
                1f - ((seconds ?: 0) - 1).coerceAtLeast(0) / 10f,
                androidx.compose.animation.core.tween(1_000, easing = androidx.compose.animation.core.LinearEasing), label = "countdown",
            )
            LinearProgressIndicator(
                progress = { fill },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = Accent, trackColor = Color(0x33FFFFFF), gapSize = 0.dp, drawStopIndicator = {},
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { u.playNow() },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                    modifier = Modifier.weight(1f),
                ) { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Text(" Play now", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                TextButton(onClick = { u.dismiss() }) { Text("Cancel", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}


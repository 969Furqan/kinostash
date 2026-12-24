package app.kinostash.android.tv

import android.view.KeyEvent as AKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.ui.PlayerView
import app.kinostash.android.Core
import app.kinostash.android.data.StreamLabels
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.player.SkipSegment
import app.kinostash.android.player.SubtitleLayer
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.rememberCopies
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope

/** The player with remote-control screens: the same engine as the phone's (sources, recovery, subtitles, up next). */
class TvPlayerActivity : PlayerActivity() {
    @Composable
    override fun content() { KinostashTheme { TvPlayerUi(this) } }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        current = java.lang.ref.WeakReference(this)
        // Linked phones show what's playing in their remote: tell them every couple of seconds.
        lifecycleScope.launch {
            while (true) {
                delay(2_000)
                if (!firstFrame.value) continue
                app.kinostash.android.data.TvLink.reportNow(
                    app.kinostash.android.data.TvNowPlaying(
                        req.metaName.ifBlank { title.value }, req.label, req.poster, positionMs.longValue, durationMs.longValue,
                        isPlaying.value, upNext.next.value != null, System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    override fun onDestroy() {
        if (current?.get() === this) { current = null; app.kinostash.android.data.TvLink.reportNow(null) }
        super.onDestroy()
    }

    companion object {
        /** The player on screen, for the phone's remote. */
        @Volatile var current: java.lang.ref.WeakReference<TvPlayerActivity>? = null
    }
}

private enum class TvPanel { TRACKS, SOURCES }

/**
 * Remote controls, as on Crunchyroll's TV player:
 * - OK plays/pauses and shows the controls; ◀ ▶ jump back/forward 10 s (holding them goes faster);
 *   ▲ ▼ show the controls. Media keys work too.
 * - "Skip intro" and "Up next" appear bottom right and take OK straight away.
 * - The controls: the progress bar (◀ ▶ on it seeks), play, ±10 s, audio & subtitles, other copies, next episode.
 * - Back hides the controls or a panel first, then leaves.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun TvPlayerUi(a: PlayerActivity) {
    var controls by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<TvPanel?>(null) }
    var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // A seek shown on its own: the bar appears for a moment without the controls.
    var seekShownAt by remember { mutableLongStateOf(0L) }
    val root = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    val pos = a.positionMs.longValue
    val dur = a.durationMs.longValue
    val skipSession = a.skip.value
    val skipOffer = skipSession?.offer(pos, dur)?.takeIf { !(a.upNext.countdown.value != null && it.kind == SkipSegment.Kind.CREDITS) }
    val upNextShowing = a.upNext.countdown.value != null
    val playing = a.isPlaying.value
    val err = a.error.value

    // Controls tuck themselves away after a few seconds without a key press (never while paused or in a panel).
    LaunchedEffect(controls, lastKey, playing, panel) {
        if (controls && playing && panel == null) { delay(5_000); controls = false }
    }
    // Controls shown: focus on Play; a panel closed: back on the button that opened it. (A problem has its own buttons.)
    var panelReturn by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(controls, panel, err != null) {
        if (panel != null || err != null) return@LaunchedEffect
        val back = panelReturn
        panelReturn = null
        if (controls) { delay(30); if (back == null || runCatching { back.requestFocus() }.isFailure) runCatching { playFocus.requestFocus() } }
        else runCatching { root.requestFocus() }
    }
    // Paused by something else than OK here (the remote's own pause button, the assistant, a phone): show where things are.
    val going = a.wantsPlay.value && !a.held.value
    LaunchedEffect(going) { if (!going && a.firstFrame.value && panel == null) controls = true }
    BackHandler(enabled = panel == null && (controls || upNextShowing)) {
        if (upNextShowing) a.upNext.dismiss()
        controls = false
    }

    var seekStep by remember { mutableLongStateOf(10_000L) }
    var lastSeekAt by remember { mutableLongStateOf(0L) }
    fun seek(forward: Boolean) {
        // Held down (or pressed quickly), each jump gets bigger: 10 s, then 30 s, then a minute.
        val now = System.currentTimeMillis()
        seekStep = if (now - lastSeekAt < 600) (seekStep * 3 / 2).coerceAtMost(60_000L) else 10_000L
        lastSeekAt = now
        a.skip.value?.appSeek()
        a.seekBy(if (forward) seekStep else -seekStep)
        seekShownAt = now
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(root)
            .onPreviewKeyEvent { e ->
                lastKey = System.currentTimeMillis()
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // Media keys work everywhere.
                when (e.nativeKeyEvent.keyCode) {
                    AKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { a.togglePlay(); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_PLAY -> { a.play(); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_PAUSE -> { a.pause(); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_STOP -> { a.finish(); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seek(true); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_REWIND, AKeyEvent.KEYCODE_MEDIA_PREVIOUS -> { seek(false); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_NEXT -> { if (a.upNext.next.value != null) { a.upNext.playNow(); return@onPreviewKeyEvent true } }
                }
                if (controls || panel != null || err != null) return@onPreviewKeyEvent false
                // Controls hidden: the remote drives playback directly.
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        when {
                            upNextShowing -> a.upNext.playNow()
                            skipOffer != null -> { skipSession.appSeek(); a.seekTo(skipSession.target(skipOffer, dur)) }
                            else -> { a.togglePlay(); controls = true }
                        }
                        true
                    }
                    Key.DirectionLeft -> { seek(false); true }
                    Key.DirectionRight -> { seek(true); true }
                    Key.DirectionUp, Key.DirectionDown -> { controls = true; true }
                    else -> false
                }
            }
            .focusable(),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setKeepContentOnPlayerReset(true) // changing to another copy: the last picture stays until its first one
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    // The remote talks to the Compose controls, not to this view.
                    isFocusable = false
                    descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    player = a.player
                }
            },
            update = { v -> v.subtitleView?.visibility = android.view.View.GONE },
        )
        SubtitleLayer(a, showSampleWhenEmpty = false)
        app.kinostash.android.player.StyledLayer(a, androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT)

        // Loading: before the first picture, the title and what's happening.
        if (!a.firstFrame.value && err == null) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Accent)
            Spacer(Modifier.height(18.dp))
            Text(a.title.value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            a.status.value?.let { Text(it, color = Muted, fontSize = 15.sp) }
        } else if (a.isBuffering.value && err == null) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Accent)
            a.status.value?.let { Spacer(Modifier.height(12.dp)); Text(it, color = Color.White, fontSize = 15.sp, modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp)) }
        }

        // A seek with the controls hidden: just the bar, for a moment.
        var seekBar by remember { mutableStateOf(false) }
        LaunchedEffect(seekShownAt) { if (seekShownAt > 0) { seekBar = true; delay(1_500); seekBar = false } }
        AnimatedVisibility(seekBar && !controls, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(horizontal = 56.dp, vertical = 32.dp)) {
                ProgressLine(pos, dur, a.bufferedMs.longValue, focused = false)
                TimeRow(pos, dur)
            }
        }

        AnimatedVisibility(controls && err == null, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            Controls(a, playFocus, onPanel = { panelReturn = FocusMemory.last; panel = it }, onSeek = { fwd -> seek(fwd) })
        }

        // Waiting for a call or another app to finish: why, and that you don't have to.
        if (a.held.value && (a.wantsPlay.value || a.party.value != null) && err == null) Text(
            a.heldNote.value + ". Press play to watch anyway.", color = Color.White, fontSize = 17.sp,
            modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
        )

        app.kinostash.android.ui.CopyChangeNote(a.copyChange, Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 56.dp), buttons = false)

        // Skip intro / credits: bottom right, takes OK.
        if (skipOffer != null && !controls && err == null) {
            Text(
                skipOffer.kind.label,
                color = Color(0xFF111111), fontWeight = FontWeight.Bold, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(48.dp)
                    .background(Color.White, RoundedCornerShape(50)).padding(horizontal = 22.dp, vertical = 12.dp),
            )
        }
        // Up next: OK plays it now, Back stays.
        if (upNextShowing && err == null) UpNextTv(a, Modifier.align(Alignment.BottomEnd).padding(48.dp))

        // Something went wrong: what, and what to do.
        if (err != null) ProblemTv(a, err, onSources = { panel = TvPanel.SOURCES })

        when (panel) {
            TvPanel.TRACKS -> TracksPanel(a) { panel = null }
            TvPanel.SOURCES -> PlayerSourcesPanel(a) { panel = null }
            null -> Unit
        }
    }
    LaunchedEffect(Unit) { runCatching { root.requestFocus() } }
}

@Composable
private fun Controls(a: PlayerActivity, playFocus: FocusRequester, onPanel: (TvPanel) -> Unit, onSeek: (Boolean) -> Unit) {
    val going = a.wantsPlay.value && !a.held.value
    Box(Modifier.fillMaxSize()) {
        // Title at the top.
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).padding(start = 56.dp, top = 36.dp, end = 56.dp, bottom = 60.dp)) {
            Text(a.req.metaName.ifBlank { a.title.value }, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            a.req.label?.let { Text(it, color = Color(0xFFCFD2D9), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                .padding(start = 56.dp, end = 56.dp, top = 80.dp, bottom = 36.dp),
        ) {
            SeekBar(a, onSeek)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                CircleButton(if (going) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (going) "Pause" else "Play", Modifier.focusRequester(playFocus)) { a.togglePlay() }
                CircleButton(Icons.Outlined.Replay10, "Back 10 seconds") { a.skip.value?.appSeek(); a.seekBy(-10_000) }
                CircleButton(Icons.Outlined.Forward10, "Forward 10 seconds") { a.skip.value?.appSeek(); a.seekBy(10_000) }
                Spacer(Modifier.width(10.dp))
                TvButton("Audio & subtitles", icon = Icons.Outlined.ClosedCaption) { onPanel(TvPanel.TRACKS) }
                if (a.req.stream != null) TvButton(if (a.stallSuggestion.value != null) "Better copy available" else a.copyChange.next.value?.let { (VideoQuality.label(it.quality) ?: "The other copy") + " is getting ready" } ?: VideoQuality.label(a.source.value?.quality)?.let { "Quality · $it" } ?: "Other copies", icon = Icons.Outlined.SwapHoriz, primary = a.stallSuggestion.value != null) { onPanel(TvPanel.SOURCES) }
                a.upNext.next.value?.let { TvButton("Next episode", icon = Icons.Outlined.SkipNext) { a.upNext.playNow() } }
            }
        }
    }
}

/** The progress bar; with focus, ◀ ▶ seek. */
@Composable
private fun SeekBar(a: PlayerActivity, onSeek: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(
        Modifier.fillMaxWidth()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> { onSeek(false); true }
                    Key.DirectionRight -> { onSeek(true); true }
                    Key.DirectionCenter, Key.Enter -> { a.togglePlay(); true }
                    else -> false
                }
            }
            .focusable(interactionSource = source),
    ) {
        if (a.live.value) return@Column app.kinostash.android.player.LiveMark(Modifier.padding(vertical = 8.dp))
        ProgressLine(a.positionMs.longValue, a.durationMs.longValue, a.bufferedMs.longValue, focused)
        TimeRow(a.positionMs.longValue, a.durationMs.longValue)
    }
}

@Composable
private fun ProgressLine(pos: Long, dur: Long, buffered: Long, focused: Boolean) {
    val h = if (focused) 8.dp else 5.dp
    Box(Modifier.fillMaxWidth().height(18.dp), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(50)).background(Color(0x40FFFFFF)))
        if (dur > 0) {
            Box(Modifier.fillMaxWidth((buffered.toFloat() / dur).coerceIn(0f, 1f)).height(h).clip(RoundedCornerShape(50)).background(Color(0x66FFFFFF)))
            Box(Modifier.fillMaxWidth((pos.toFloat() / dur).coerceIn(0f, 1f)).height(h).clip(RoundedCornerShape(50)).background(Accent))
        }
    }
}

@Composable
private fun TimeRow(pos: Long, dur: Long) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(fmt(pos), color = Color.White, fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        Text(if (dur > 0) "-" + fmt(dur - pos) else "", color = Color(0xFFCFD2D9), fontSize = 14.sp)
    }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun CircleButton(icon: ImageVector, desc: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Box(
        modifier.size(56.dp).clip(CircleShape)
            .background(if (focused) Color.White else Color(0x33FFFFFF))
            .clickable(interactionSource = source, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc, tint = if (focused) Color(0xFF111111) else Color.White, modifier = Modifier.size(30.dp)) }
}

/** "Up next" with a countdown: OK plays it now. */
@Composable
private fun UpNextTv(a: PlayerActivity, modifier: Modifier) {
    val (meta, video) = a.upNext.next.value ?: return
    val seconds = a.upNext.countdown.value ?: return
    Row(
        modifier.width(460.dp).background(Color(0xE6101114), RoundedCornerShape(14.dp)).border(2.dp, Color.White, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        coil3.compose.AsyncImage(
            video.thumbnail ?: meta.background ?: meta.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.width(150.dp).height(84.dp).clip(RoundedCornerShape(8.dp)).background(CardBg),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Up next in ${seconds}s", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(app.kinostash.android.ui.TitleActions.label(video), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("OK: play now  ·  Back: stay", color = Muted, fontSize = 12.sp)
        }
    }
}

/** What went wrong, in plain words, with the ways out. */
@Composable
private fun ProblemTv(a: PlayerActivity, title: String, onSources: () -> Unit) {
    val first = remember { FocusRequester() }
    val p = a.problem.value
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(620.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            p?.detail?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Muted, fontSize = 16.sp) }
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Try again", Modifier.focusRequester(first), primary = true) { a.retry() }
                if (a.req.stream != null) TvButton("Choose another copy") { onSources() }
                TvButton("Back") { a.finish() }
            }
        }
    }
    LaunchedEffect(title) { delay(50); runCatching { first.requestFocus() } }
}

/** Audio tracks and subtitles (the file's own, and your addons' by language). */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun TracksPanel(a: PlayerActivity, onClose: () -> Unit) {
    val version = a.tracksVersion.intValue
    val audio = remember(version) { a.tracks(C.TRACK_TYPE_AUDIO) }
    val text = remember(version) { a.tracks(C.TRACK_TYPE_TEXT) }
    val addonLangs = a.availableSubs.value.map { it.lang }.distinct()
    SidePanel("Audio & subtitles", onClose = onClose) {
        if (audio.size > 1) {
            item { PanelHeading("Audio") }
            itemsIndexed(audio, key = { i, _ -> "a$i" }) { _, t -> PanelRow(t.label, selected = t.selected) { a.selectTrack(C.TRACK_TYPE_AUDIO, t) } }
        }
        item { PanelHeading("Subtitles") }
        // Subtitles early or late: re-time them.
        item {
            Text("Timing: " + if (a.subtitleDelayMs.intValue == 0) "on time" else "%+.2f s".format(a.subtitleDelayMs.intValue / 1000.0), color = Muted, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                TvButton("Earlier") { a.changeSubtitleDelay(-250) }
                TvButton("Later") { a.changeSubtitleDelay(250) }
                if (a.subtitleDelayMs.intValue != 0) TvButton("Reset") { a.changeSubtitleDelay(-a.subtitleDelayMs.intValue) }
            }
        }
        item { PanelRow("Off", selected = text.none { it.selected }) { a.selectTrack(C.TRACK_TYPE_TEXT, null) } }
        itemsIndexed(text, key = { i, _ -> "t$i" }) { _, t -> PanelRow(t.label, selected = t.selected) { a.selectTrack(C.TRACK_TYPE_TEXT, t) } }
        if (a.haveOwnLook) item {
            var own by remember { mutableStateOf(app.kinostash.android.Core.settings.subtitleOwnLook) }
            PanelRow(app.kinostash.android.ui.OWN_LOOK, if (own) "On: with their fonts, colours and signs" else "Off: in plain letters", selected = own) { own = !own; a.keepOwnLook(own) }
        }
        if (a.loadingSubs.value) item { Text("Loading subtitle…", color = Muted, fontSize = 14.sp) }
        if (addonLangs.isNotEmpty()) {
            item { PanelHeading("More from your addons") }
            items(addonLangs, key = { "l$it" }) { lang ->
                val have = a.attachedAddonCount(lang)
                PanelRow(PlayerActivity.languageName(lang), if (have > 0) "Press for another one ($have loaded)" else null) { a.loadAddonSubtitle(lang) }
            }
        }
    }
}

@Composable
private fun PanelHeading(text: String) {
    Text(text.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

/** What else to watch it in: a copy for each quality, and below them every copy. Choosing one continues from the same moment. */
@Composable
private fun PlayerSourcesPanel(a: PlayerActivity, onClose: () -> Unit) {
    val copies = rememberCopies(a.req.metaType, a.req.videoId)
    val current = a.source.value
    val next = a.copyChange.next.value?.key
    val broken = a.error.value != null
    val better = a.stallSuggestion.value
    val sound = remember(copies.list) { app.kinostash.android.player.Sound.wish(a.req.metaType, a.req.metaId, copies.list) }
    val qualities = remember(copies.list, current, broken) { StreamPicker.perQuality(copies.list, current, broken, sound).takeIf { it.size > 1 }.orEmpty() }
    val here = remember { FocusRequester() }
    SidePanel(
        "Quality and copies", onClose = onClose, first = better?.key ?: qualities.firstOrNull()?.quality ?: sound.order(copies.list).firstOrNull()?.key,
        start = here.takeIf { better == null && !broken && qualities.any { it.key == current?.key } },
    ) {
        if (better != null) item {
            PanelRow("Better shared: " + listOfNotNull(VideoQuality.label(better.quality), better.seeders?.let { "$it seeders" }).joinToString(" · "), "This copy is stuck; this one should play smoothly") { onClose(); a.switchSource(better) }
        }
        if (qualities.isNotEmpty()) {
            item(key = "qualities") { PanelHeading("Quality") }
            items(qualities, key = { "quality " + it.quality }) { s ->
                val on = !broken && s.key == current?.key
                PanelRow(VideoQuality.label(s.quality).orEmpty(), if (on) "Playing now" else if (s.key == next) "Getting ready. OK changes to it now" else StreamLabels.brief(s, sound), selected = on, modifier = if (on) Modifier.focusRequester(here) else Modifier) { onClose(); a.pickSource(s) }
            }
            item(key = "all") { PanelHeading("All copies") }
        }
        copies(copies, current?.key.takeIf { !broken }, sound) { s -> onClose(); a.pickSource(s) }
    }
}

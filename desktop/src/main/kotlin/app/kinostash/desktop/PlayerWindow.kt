package app.kinostash.desktop

import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import app.kinostash.android.ui.capWidth
import androidx.compose.foundation.layout.FlowRow
import app.kinostash.android.ui.PartyStartOverlay
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.languageDisplayName
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.BG_COLORS
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.LabeledSlider
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.Swatches
import app.kinostash.android.ui.TEXT_COLORS
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class Sheet { NONE, SUBTITLES, STYLE, AUDIO, SOURCES, SPEED }

/** The player fills the main window. In fullscreen it moves to a borderless window covering the screen. */
@Composable
fun PlayerOverlay(s: PlayerSession, onClose: () -> Unit) {
    if (DesktopPlayer.fullscreen.value) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("Playing fullscreen · press Esc to come back", color = Muted)
        }
        return
    }
    PlayerScreen(s, fullscreen = false, onToggleFullscreen = { DesktopPlayer.fullscreen.value = true }, onClose = onClose)
}

/**
 * "Borderless" fullscreen: a plain window exactly covering the monitor the app is on. Unlike exclusive
 * fullscreen it plays nicely with Alt-Tab and other windows, and Esc always brings you back.
 */
@Composable
fun FullscreenPlayerWindow(s: PlayerSession, onClose: () -> Unit) {
    val bounds = remember {
        (DesktopPlayer.mainWindow?.graphicsConfiguration ?: java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration).bounds
    }
    val state = androidx.compose.ui.window.rememberWindowState(
        position = androidx.compose.ui.window.WindowPosition(bounds.x.dp, bounds.y.dp),
        size = androidx.compose.ui.unit.DpSize(bounds.width.dp, bounds.height.dp),
    )
    Window(onCloseRequest = { DesktopPlayer.fullscreen.value = false }, state = state, undecorated = true, resizable = false, title = s.title.value, icon = app.kinostash.desktop.AppIcon) {
        LaunchedEffect(Unit) { window.toFront(); window.requestFocus() }
        KinostashTheme {
            PlayerScreen(s, fullscreen = true, onToggleFullscreen = { DesktopPlayer.fullscreen.value = false }, onClose = { DesktopPlayer.fullscreen.value = false; onClose() })
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun PlayerScreen(s: PlayerSession, fullscreen: Boolean, onToggleFullscreen: () -> Unit, onClose: () -> Unit) {
    val settings = Core.settings
    var controls by remember { mutableStateOf(true) }
    var lastMove by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var pickParty by remember { mutableStateOf(false) }
    var partyChat by remember { mutableStateOf(false) }
    var dim by s.dim // "brightness": a dark overlay
    var hud by remember { mutableStateOf<Pair<ImageVector, Float>?>(null) }
    var seekBubble by remember { mutableStateOf<String?>(null) }
    var showKeys by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val focus = remember { FocusRequester() }
    fun touch() { lastMove = System.currentTimeMillis(); controls = true }
    /** Back or forward by [ms], and say so. (Not in a live channel: that's always now.) */
    fun jump(ms: Long) { if (!s.live.value) { s.seekBy(ms); seekBubble = "${if (ms < 0) "−" else "+"}${abs(ms) / 1000}s" } }

    LaunchedEffect(lastMove, s.isPlaying.value, sheet) {
        if (s.isPlaying.value && sheet == Sheet.NONE) { delay(3_000); controls = false }
    }
    LaunchedEffect(hud) { if (hud != null) { delay(900); hud = null } }
    LaunchedEffect(seekBubble) { if (seekBubble != null) { delay(700); seekBubble = null } }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // Take keyboard focus back whenever the window is active again (e.g. after Alt-Tab).
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(s, windowFocused) { s.inFront = windowFocused; if (windowFocused) runCatching { focus.requestFocus() } }
    DisposableEffect(s) { onDispose { s.inFront = false } }
    // Paused by a media key or the sleep timer: show where it is. (In a watch party that's all the time.)
    LaunchedEffect(s.wantsPlay) { if (!s.wantsPlay && s.party.value == null) touch() }

    val step = settings.seekStepSec * 1000L
    // The chat panel takes the right-hand side; the video area shrinks to make room (no overlap).
    val chatShown = partyChat && s.party.value != null
    Box(Modifier.fillMaxSize().background(Color.Black)) {
    Box(Modifier.fillMaxSize().padding(end = if (chatShown) 300.dp else 0.dp)) {
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus).focusable()
            .onPointerEvent(PointerEventType.Press) { runCatching { focus.requestFocus() } }
            // Preview: the player's shortcuts win over a focused button (Space pauses even after clicking Mute).
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                touch()
                when (e.key) {
                    Key.Spacebar, Key.K -> { s.togglePlay(); true }
                    Key.DirectionLeft, Key.J -> { jump(if (e.isCtrlPressed) -60_000 else -step); true }
                    Key.DirectionRight, Key.L -> { jump(if (e.isCtrlPressed) 60_000 else step); true }
                    Key.DirectionUp -> { s.setVolume(s.volume.intValue + 5); hud = Icons.AutoMirrored.Outlined.VolumeUp to s.volume.intValue / 200f; true }
                    Key.DirectionDown -> { s.setVolume(s.volume.intValue - 5); hud = Icons.AutoMirrored.Outlined.VolumeUp to s.volume.intValue / 200f; true }
                    Key.F, Key.F11 -> { onToggleFullscreen(); true }
                    Key.M -> { s.toggleMute(); true }
                    Key.C -> { sheet = Sheet.SUBTITLES; true }
                    Key.Q -> { if (s.req.metaId.isNotBlank()) sheet = Sheet.SOURCES; true }
                    // Speed down / up, through the usual steps.
                    Key.LeftBracket, Key.RightBracket -> {
                        val i = SPEEDS.indexOfFirst { it >= s.speed.floatValue - 0.01f }.coerceAtLeast(0)
                        val v = SPEEDS[(i + if (e.key == Key.RightBracket) 1 else -1).coerceIn(0, SPEEDS.lastIndex)]
                        s.setSpeed(v); seekBubble = "${v}×"; true
                    }
                    // 0–9: jump to that tenth of the video (like most video sites).
                    Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine -> {
                        val tenth = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine).indexOf(e.key)
                        val dur = s.durationMs.longValue
                        if (dur > 0) { s.seekTo(dur * tenth / 10); seekBubble = "${tenth * 10}%" }
                        true
                    }
                    Key.S -> {
                        // Skip intro / credits when one is on screen.
                        val sk = s.skip.value; val dur = s.durationMs.longValue
                        val seg = sk?.offer(s.positionMs.longValue, dur)
                        if (sk != null && seg != null) { sk.appSeek(); s.seekTo(sk.target(seg, dur)); seekBubble = seg.kind.label.removePrefix("Skip ").replaceFirstChar { it.uppercase() } + " skipped" }
                        true
                    }
                    Key.N -> { if (s.upNext.next.value != null) s.upNext.playNow() else seekBubble = "No next episode"; true }
                    Key.H, Key.Slash -> { showKeys = !showKeys; true }
                    Key.Escape -> { if (showKeys) showKeys = false else if (sheet != Sheet.NONE) sheet = Sheet.NONE else if (fullscreen) onToggleFullscreen() else onClose(); true }
                    else -> false
                }
            }
            .onPointerEvent(PointerEventType.Move) { touch() }
            .onPointerEvent(PointerEventType.Scroll) { e ->
                val dy = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                s.setVolume(s.volume.intValue - (dy * 5).roundToInt())
                hud = Icons.AutoMirrored.Outlined.VolumeUp to s.volume.intValue / 200f
            },
    ) {
        // Video frame
        // The frame is read while drawing, so a new frame only redraws this canvas instead of
        // recomposing the whole player (controls, subtitles, overlays) 30–60 times a second.
        val hasFrame by remember(s) { derivedStateOf { s.frame.value != null } }
        // (What's to know about the film before there can be small pictures of it: read when they're likely to be needed.)
        LaunchedEffect(controls, hasFrame) { if (controls && hasFrame) s.glances.ready() }
        // "Resumed at … Start over": while the film has only just started.
        LaunchedEffect(s.resumedFrom.longValue, hasFrame) { if (s.resumedFrom.longValue > 0 && hasFrame) { delay(15_000); s.resumedFrom.longValue = 0 } }
        Canvas(Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE") val v = s.frameVersion.intValue
            val img = s.frame.value ?: return@Canvas
            val iw = img.width.toFloat(); val ih = img.height.toFloat()
            val (dw, dh) = when (s.fit.value) {
                Fit.FIT -> { val k = minOf(size.width / iw, size.height / ih); iw * k to ih * k }
                Fit.ZOOM -> { val k = maxOf(size.width / iw, size.height / ih); iw * k to ih * k }
                Fit.STRETCH -> size.width to size.height
            }
            s.drawing = img
            drawImage(
                img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
                dstOffset = IntOffset(((size.width - dw) / 2).roundToInt(), ((size.height - dh) / 2).roundToInt()),
                dstSize = IntSize(dw.roundToInt(), dh.roundToInt()),
            )
            s.drawing = null
        }
        if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))

        // Addon / offline subtitles, drawn here so all the style options apply (full window, any fit).
        @Suppress("UNUSED_VARIABLE") val sv = s.subStyleVersion.intValue
        val cues = if (sheet == Sheet.STYLE && s.cues.value.isEmpty()) listOf("Subtitle preview\nThis is how subtitles look") else s.cues.value.map { it.text }
        if (cues.isNotEmpty()) BoxWithSubtitles(cues)

        // Mouse: click = play/pause, double-click sides = seek, centre = fullscreen; drags = seek / volume / brightness.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { if (sheet == Sheet.STYLE) sheet = Sheet.NONE else { s.togglePlay(); touch() } },
                        // (A double click doesn't count as a click too: it leaves playing or paused as it is.)
                        onDoubleTap = { o ->
                            when {
                                o.x < size.width / 3 -> jump(-step)
                                o.x > size.width * 2 / 3 -> jump(step)
                                else -> onToggleFullscreen()
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    var start = Offset.Zero; var mode = 0; var startPos = 0L; var startVal = 0f
                    detectDragGestures(
                        onDragStart = { o -> start = o; mode = 0; startPos = s.positionMs.longValue },
                        onDragEnd = { scrub?.let { s.seekTo(it.second) }; scrub = null; s.glances.done() },
                        onDragCancel = { scrub = null; s.glances.done() },
                        onDrag = { change, _ ->
                            val d = change.position - start
                            if (mode == 0 && (abs(d.x) > 12 || abs(d.y) > 12)) {
                                mode = if (abs(d.x) > abs(d.y)) 1 else if (start.x < size.width / 2) 2 else 3
                                startVal = if (mode == 2) 1f - dim / 0.85f else s.volume.intValue / 200f
                            }
                            when (mode) {
                                1 -> if (settings.swipeSeek && !s.live.value) {
                                    val frac = d.x / size.width
                                    val delta = (frac * 120_000 * (1 + abs(frac))).toLong()
                                    val dur = s.durationMs.longValue.takeIf { it > 0 } ?: Long.MAX_VALUE
                                    val to = (startPos + delta).coerceIn(0, dur)
                                    scrub = startPos to to; s.glances.look(to)
                                }
                                2 -> if (settings.swipeBrightness) {
                                    val v2 = (startVal - d.y / size.height * 1.3f).coerceIn(0.15f, 1f)
                                    dim = (1f - v2) * 0.85f; hud = Icons.Outlined.Fullscreen to v2
                                }
                                3 -> if (settings.swipeVolume) {
                                    val v2 = (startVal - d.y / size.height * 1.3f).coerceIn(0f, 1f)
                                    s.setVolume((v2 * 200).roundToInt()); hud = Icons.AutoMirrored.Outlined.VolumeUp to v2
                                }
                            }
                        },
                    )
                },
        )

        // Before the first frame: artwork, title and progress (above the gesture layer so Cancel works).
        if (!hasFrame && s.error.value == null) LoadingBackdrop(s, onClose)

        // Seek / volume feedback
        seekBubble?.let { Bubble(it) }
        scrub?.let { (a, b) ->
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                app.kinostash.android.ui.GlanceCard(s.glances, null, 320.dp)
                Box { Bubble((if (b >= a) "+" else "−") + fmt(abs(b - a)) + "\n" + fmt(b) + " / " + fmt(s.durationMs.longValue)) }
            }
        }
        hud?.let { (icon, value) ->
            Column(Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, tint = Color.White)
                Text("${(value * 100).roundToInt()}%", color = Color.White)
            }
        }

        // Centre: error / buffering / play-pause
        val err = s.error.value
        val waits = app.kinostash.android.ui.waitsLonger(s.isBuffering.value || s.stuck.value)
        when {
            err != null && s.problem.value != null -> app.kinostash.android.ui.ProblemView(s.problem.value!!, onFix = { f ->
                when (f) {
                    app.kinostash.android.data.PlaybackProblem.Fix.RETRY -> s.retry()
                    app.kinostash.android.data.PlaybackProblem.Fix.OTHER_SOURCE -> sheet = Sheet.SOURCES
                    app.kinostash.android.data.PlaybackProblem.Fix.EXTERNAL -> { DesktopPlayer.playExternally(s.req); onClose() }
                }
            }, modifier = Modifier.align(Alignment.Center))
            err != null -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(err, color = Color(0xFFFF8A80), textAlign = TextAlign.Center)
                if (s.engineMissing.value) TextButton(onClick = { DesktopPlayer.playExternally(s.req); onClose() }) { Text("Open in VLC", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                else TextButton(onClick = { sheet = Sheet.SOURCES }) { Text("Try another source", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            !hasFrame -> Unit // the loading screen shows the progress
            waits && scrub == null -> Box(Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent, strokeWidth = 3.dp, modifier = Modifier.size(84.dp))
                IconButton(onClick = { s.togglePlay(); touch() }, modifier = Modifier.size(64.dp)) {
                    Icon(if (s.wantsPlay) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, "Play/pause", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                Column(Modifier.padding(top = 150.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    s.status.value?.let {
                        Text(it, color = Color.White, fontSize = 14.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0x88000000)).padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                    // Still stuck after reconnecting: offer a copy more people are sharing.
                    s.stallSuggestion.value?.let { better ->
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { s.switchSource(better) },
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                        ) { Text("Switch to a faster copy" + (better.seeders?.let { " · $it seeds" } ?: ""), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            controls && sheet != Sheet.STYLE && scrub == null -> Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!s.live.value) Round(Icons.Outlined.Replay10, "Back") { s.seekBy(-step) }
                Round(if (s.wantsPlay) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, "Play/pause", big = true) { s.togglePlay() }
                if (!s.live.value) Round(Icons.Outlined.Forward10, "Forward") { s.seekBy(step) }
            }
        }

        app.kinostash.android.ui.CopyChangeNote(s.copyChange, Modifier.align(Alignment.TopEnd).padding(top = 72.dp, end = 16.dp))

        // Top bar
        AnimatedVisibility(controls && sheet != Sheet.STYLE, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(Modifier.fillMaxWidth().background(Color(0x88000000)).pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(s.title.value, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    s.party.value?.let { Text(app.kinostash.android.ui.partyLabel(it), color = Accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    app.kinostash.android.ui.RepairLine(s.fromDownload)
                }
                IconButton(onClick = { sheet = Sheet.SUBTITLES }) { Icon(Icons.Outlined.ClosedCaption, "Subtitles (C)", tint = Color.White) }
                IconButton(onClick = { sheet = Sheet.AUDIO }) { Icon(Icons.Outlined.Audiotrack, "Audio", tint = Color.White) }
                if (s.req.metaId.isNotBlank()) app.kinostash.android.ui.QualityButton(s.source.value?.quality) { sheet = Sheet.SOURCES }
                IconButton(onClick = { sheet = Sheet.SPEED }) { Icon(Icons.Outlined.Speed, "Speed", tint = Color.White) }
                IconButton(onClick = { if (s.party.value == null) pickParty = true else partyChat = !partyChat }) {
                    androidx.compose.material3.BadgedBox(badge = {
                        val n = s.party.value?.let { app.kinostash.android.ui.partyUnread(it) } ?: 0
                        if (n > 0 && !partyChat) androidx.compose.material3.Badge { Text("$n") }
                    }) { Icon(Icons.Outlined.Celebration, "Watch party (chat)", tint = if (s.party.value != null) Accent else Color.White) }
                }
                TextButton(modifier = Modifier.capWidth(), onClick = { s.nextFit() }) {
                    Icon(Icons.Outlined.AspectRatio, null, tint = Color.White); Spacer(Modifier.width(4.dp)); Text(s.fit.value.label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // On a TV: carry on there from this moment (the player here closes once it's been sent).
                var sentToTv by remember { mutableStateOf(false) }
                LaunchedEffect(sentToTv, app.kinostash.android.ui.TvRemote.showing) { if (sentToTv && app.kinostash.android.ui.TvRemote.showing) DesktopPlayer.closeAll() }
                IconButton(onClick = {
                    s.pause()
                    sentToTv = true
                    app.kinostash.android.ui.TvRemote.send(s.req.copy(party = null), s.positionMs.longValue)
                }) { Icon(Icons.Outlined.Cast, "Play on TV", tint = Color.White) }
                IconButton(onClick = { s.openExternally() }) { Icon(Icons.Outlined.OpenInNew, "Open in VLC", tint = Color.White) }
                IconButton(onClick = onToggleFullscreen) { Icon(if (fullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen, "Fullscreen (F)", tint = Color.White) }
            }
        }

        app.kinostash.android.player.NothingToReadLine(s.unread, Modifier.align(Alignment.BottomStart).padding(start = 24.dp, end = 24.dp, bottom = if (controls) 110.dp else 28.dp)) { s.pickSource(it) }

        // Bottom bar: seek + volume
        AnimatedVisibility(controls && sheet != Sheet.STYLE && hasFrame, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            // (The bars take their own clicks, so clicking them never pauses the video underneath.)
            Column(Modifier.fillMaxWidth().background(Color(0x88000000)).pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (s.resumedFrom.longValue > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Resumed at ${fmt(s.resumedFrom.longValue)}", color = Color.White, fontSize = 13.sp)
                    TextButton(onClick = { s.startOver() }) { Text("Start over", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var dragging by remember { mutableStateOf<Float?>(null) }
                    val dur = s.durationMs.longValue
                    if (s.live.value) app.kinostash.android.player.LiveMark(Modifier.weight(1f)) else {
                    Text(fmt(dragging?.let { (it * dur).toLong() } ?: s.positionMs.longValue), color = Color.White, fontSize = 13.sp)
                    // Where the mouse is on the bar: what the film shows there, before you go.
                    var over by remember { mutableStateOf<Float?>(null) }
                    val place = (dragging ?: over)?.takeIf { dur > 0 }
                    LaunchedEffect(place, dur) { if (place != null) s.glances.look((place * dur).toLong()) else s.glances.done() }
                    DisposableEffect(Unit) { onDispose { s.glances.done() } }
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 12.dp).pointerInput(Unit) {
                        val ends = SEEK_ENDS.toPx()
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                over = if (e.type == PointerEventType.Exit) null else e.changes.firstOrNull()?.let { ((it.position.x - ends) / (size.width - 2 * ends)).coerceIn(0f, 1f) }
                            }
                        }
                    }) {
                        if (place != null) app.kinostash.android.ui.AboveBar(place, SEEK_ENDS, beyond = 70.dp, gap = 4.dp) {
                            // (Smaller in a small window: it doesn't get as far up as the buttons in the middle.)
                            app.kinostash.android.ui.GlanceCard(s.glances, fmt((place * dur).toLong()), (this@BoxWithConstraints.maxWidth * 0.36f).coerceIn(120.dp, 256.dp))
                        }
                        SeekBar(
                            value = dragging ?: if (dur > 0) (s.positionMs.longValue.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                            here = if (dur > 0) (s.hereMs.longValue.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                            onChange = { dragging = it; touch() },
                            onDone = { dragging?.let { s.seekTo((it * dur).toLong()) }; dragging = null },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    // Click: length / time left / when it ends.
                    Text(
                        app.kinostash.android.player.TimeLabel.text(s.positionMs.longValue, dur, s.speed.floatValue),
                        color = Color.White, fontSize = 13.sp,
                        modifier = Modifier.clickable { app.kinostash.android.player.TimeLabel.next(); touch() },
                    )
                    }
                    Spacer(Modifier.width(8.dp))
                    SleepButton(series = s.req.metaType == "series", onTouch = { touch() })
                    IconButton(onClick = { showKeys = !showKeys; touch() }) { Icon(Icons.Outlined.Keyboard, "Keyboard shortcuts (H)", tint = Color.White) }
                    IconButton(onClick = { s.toggleMute(); touch() }) {
                        Icon(if (s.muted.value) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp, if (s.muted.value) "Unmute (M)" else "Mute (M)", tint = Color.White)
                    }
                    Slider(
                        value = s.volume.intValue / 200f, onValueChange = { s.setVolume((it * 200).roundToInt()); touch() },
                        modifier = Modifier.width(120.dp),
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color(0x44FFFFFF)),
                    )
                }
            }
        }
        app.kinostash.android.player.UpNextCard(s.upNext, Modifier.align(Alignment.BottomEnd).padding(end = 32.dp, bottom = 110.dp))
        s.skip.value?.let { sk ->
            val lift by androidx.compose.animation.core.animateDpAsState(if (controls) 110.dp else 36.dp, label = "skipLift")
            app.kinostash.android.player.SkipPill(
                sk, s.positionMs.longValue, s.durationMs.longValue, upNextShowing = s.upNext.countdown.value != null,
                onSeek = { s.seekTo(it) }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 32.dp, bottom = lift),
            )
        }
        if (showKeys) ShortcutsPanel(Modifier.align(Alignment.Center)) { showKeys = false }
        if (pickParty) app.kinostash.android.ui.PickGroupDialog("Start a watch party with…", onlyHosted = false) { g -> pickParty = false; if (g != null) s.startParty(g.id) }
        when (sheet) {
            Sheet.SUBTITLES -> SubtitleDialog(s, onStyle = { sheet = Sheet.STYLE; controls = false }) { sheet = Sheet.NONE }
            Sheet.STYLE -> StylePanel(s) { sheet = Sheet.NONE }
            Sheet.AUDIO -> ListDialog("Audio", s.audioTracks().map { it.label to it.selected }, onPick = { i -> s.selectAudio(s.audioTracks()[i]) }) { sheet = Sheet.NONE }
            Sheet.SOURCES -> SourcesDialog(s) { sheet = Sheet.NONE }
            Sheet.SPEED -> {
                ListDialog("Speed", SPEEDS.map { "${it}×" to (it == s.speed.floatValue) }, onPick = { s.setSpeed(SPEEDS[it]) }) { sheet = Sheet.NONE }
            }
            Sheet.NONE -> Unit
        }
    }
    }
    // Party chat sits beside the video (which shrinks), never on top of it.
    s.party.value?.let { ps -> if (partyChat) app.kinostash.android.ui.PartyChatPanel(ps, onClose = { partyChat = false }, modifier = Modifier.align(Alignment.CenterEnd)) }
    s.party.value?.let { ps -> PartyStartOverlay(ps) }
    }
}

@Composable
private fun BoxScope.BoxWithSubtitles(lines: List<String>) {
    val st = Core.settings
    val outline = st.subtitleOutline
    Box(Modifier.fillMaxSize().padding(bottom = 0.dp)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            Text(
                lines.joinToString("\n"),
                color = Color(st.subtitleTextColor),
                fontSize = (maxHeight.value * 0.045f * st.subtitleSizePercent / 100f).sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                style = if (outline) TextStyle(shadow = Shadow(Color.Black, Offset(0f, 0f), blurRadius = 6f)) else TextStyle.Default,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = maxHeight * (st.subtitlePositionPercent / 100f))
                    .graphicsLayer {
                        scaleX = st.subtitleWidthPercent / 100f
                        translationX = size.width * 0f + st.subtitleOffsetXPercent / 100f * this@BoxWithConstraints.constraints.maxWidth
                    }
                    .background(Color(st.subtitleBackgroundColor))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun BoxScope.Bubble(text: String) {
    Text(
        text, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 22.dp, vertical = 12.dp),
    )
}

@Composable
private fun Round(icon: ImageVector, desc: String, big: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(if (big) 76.dp else 58.dp).clip(CircleShape).background(Color(0x66000000)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(if (big) 44.dp else 32.dp))
    }
}

@Composable
private fun SubtitleDialog(s: PlayerSession, onStyle: () -> Unit, onClose: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = s.tracksVersion.intValue
    val tracks = s.subtitleTracks()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Subtitles") },
        text = {
            Column {
                Text("Delay: ${s.subtitleDelayMs.intValue / 1000.0}s", fontWeight = FontWeight.SemiBold)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(-1000, -250, 250, 1000).forEach { d ->
                        TextButton(onClick = { s.changeSubtitleDelay(d) }) { Text((if (d > 0) "+" else "−") + "${abs(d) / 1000.0}s", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                TextButton(onClick = onStyle) { Text("Style: size, colour, position, width…", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                val more = s.availableSubs.value.groupBy { it.lang }
                    .map { (lang, subs) -> Triple(lang, languageDisplayName(lang), subs.size - s.attachedAddonCount(lang)) }
                    .filter { it.third > 0 }.sortedBy { it.second }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    item { Row1("Off", tracks.none { it.selected }) { s.selectSubtitle(null); onClose() } }
                    items(tracks) { t -> Row1(t.label, t.selected) { s.selectSubtitle(t); onClose() } }
                    if (s.loadingSubs.value) item { Text("Downloading subtitle…", color = Accent, fontSize = 13.sp) }
                    if (more.isNotEmpty()) {
                        item { Text("More from addons (click to load)", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                        items(more, key = { it.first }) { (lang, name, left) -> Row1("$name  ($left)", false) { s.loadAddonSubtitle(lang); onClose() } }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun Row1(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        (if (selected) "✓  " else "     ") + label, fontWeight = if (selected) FontWeight.Bold else null,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
    )
}

@Composable
private fun ListDialog(title: String, rows: List<Pair<String, Boolean>>, onPick: (Int) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose, title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                if (rows.isEmpty()) item { Text("Nothing to choose from yet.", color = Muted) }
                items(rows.size) { i -> Row1(rows[i].first, rows[i].second) { onPick(i); onClose() } }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun SourcesDialog(s: PlayerSession, onClose: () -> Unit) {
    val copies = app.kinostash.android.ui.rememberCopies(s.req.metaType, s.req.videoId)
    AlertDialog(
        onDismissRequest = onClose, title = { Text("Quality and source") },
        text = { app.kinostash.android.ui.CopyList(copies, s.source.value, broken = s.error.value != null, next = s.copyChange.next.value, wish = { app.kinostash.android.player.Sound.wish(s.req.metaType, s.req.metaId, it) }) { st -> s.pickSource(st); onClose() } },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** Live subtitle styling over the video; saved as your defaults. */
@Composable
private fun BoxScope.StylePanel(s: PlayerSession, onClose: () -> Unit) {
    val st = Core.settings
    var size by remember { mutableFloatStateOf(st.subtitleSizePercent.toFloat()) }
    var color by remember { mutableIntStateOf(st.subtitleTextColor) }
    var bg by remember { mutableIntStateOf(st.subtitleBackgroundColor) }
    var outline by remember { mutableStateOf(st.subtitleOutline) }
    var posY by remember { mutableFloatStateOf(st.subtitlePositionPercent.toFloat()) }
    var posX by remember { mutableFloatStateOf(st.subtitleOffsetXPercent.toFloat()) }
    var width by remember { mutableFloatStateOf(st.subtitleWidthPercent.toFloat()) }
    fun changed() = s.styleChanged()
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(380.dp).background(Color(0xF0101218))
                .pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Subtitle style", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                TextButton(modifier = Modifier.capWidth(), onClick = {
                    st.resetSubtitleStyle()
                    size = 100f; color = st.subtitleTextColor; bg = 0; outline = true; posY = 8f; posX = 0f; width = 100f; changed()
                }) { Text("Reset", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                TextButton(modifier = Modifier.capWidth(), onClick = onClose) { Text("Done", color = Accent, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LabeledSlider("Size: ${size.toInt()}%", size, 50f..250f, onChange = { size = it; st.subtitleSizePercent = it.toInt(); changed() })
                LabeledSlider("Width: ${width.toInt()}% (− squeeze, + stretch)", width, 50f..150f, onChange = { width = it; st.subtitleWidthPercent = it.toInt(); changed() })
                LabeledSlider("Up / down: ${posY.toInt()}%", posY, 0f..60f, onChange = { posY = it; st.subtitlePositionPercent = it.toInt(); changed() })
                LabeledSlider("Left / right: ${"%+d".format(posX.toInt())}%", posX, -40f..40f, onChange = { posX = it; st.subtitleOffsetXPercent = it.toInt(); changed() })
                Text("Text colour", fontWeight = FontWeight.SemiBold)
                Swatches(TEXT_COLORS, color) { color = it; st.subtitleTextColor = it; changed() }
                Text("Background", fontWeight = FontWeight.SemiBold)
                Swatches(BG_COLORS, bg) { bg = it; st.subtitleBackgroundColor = it; changed() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Outline", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Switch(outline, { outline = it; st.subtitleOutline = it; changed() }, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
                }
                Text(
                    "Applies right away to addon subtitles. Subtitles built into the video file use these colours and size from the next video.",
                    color = Muted, fontSize = 11.sp,
                )
            }
        }
    }
}

private fun fmt(ms: Long): String {
    val t = ms.coerceAtLeast(0) / 1000
    val h = t / 3600; val m = (t % 3600) / 60; val sec = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Before the first frame: the title's artwork, its name and what's happening, so starting a torrent never feels stuck. */
@Composable
private fun BoxScope.LoadingBackdrop(s: PlayerSession, onCancel: () -> Unit) {
    val meta = remember(s.req.metaId) { app.kinostash.android.ui.MetaCache.get(s.req.metaType, s.req.metaId) }
    val steps = remember(s.req) { app.kinostash.android.ui.LoadStage.steps(torrent = s.req.stream?.infoHash != null, local = s.req.filePath != null) }
    val facts = remember(s.req.videoId, meta) { app.kinostash.android.ui.LoadStage.facts(meta, Core.history.positionFor(s.req.videoId)) }
    // (VLC has no picture yet to show for a film that's paused while it loads.)
    val status = if (s.wantsPlay || s.party.value != null) s.status.value else "Paused. Press Space to play."
    app.kinostash.android.ui.CinemaLoader(
        art = meta?.background ?: s.req.poster, logo = meta?.logo, name = s.req.metaName.ifBlank { s.title.value }, label = s.req.label,
        steps = steps, stage = app.kinostash.android.ui.LoadStage.of(status, steps), status = status, facts = facts, onCancel = onCancel,
    )
}

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

private val SHORTCUTS = listOf(
    "Space / K" to "Play or pause (or the keyboard's own play key, from any window)",
    "← → / J L" to "Back / forward (Ctrl: one minute)",
    "↑ ↓ or scroll" to "Volume",
    "M" to "Mute",
    "[ ]" to "Slower / faster",
    "0 – 9" to "Jump to 0 %, 10 % … 90 %",
    "N" to "Next episode",
    "S" to "Skip intro / credits",
    "C" to "Subtitles",
    "Q" to "Quality and source",
    "F / F11" to "Full screen (or double-click the middle)",
    "Esc" to "Close a panel, leave full screen, or close the player",
    "H / ?" to "Show or hide this list",
)

@Composable
private fun ShortcutsPanel(modifier: Modifier, onClose: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xEE101114)).clickable(onClick = onClose).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Keyboard shortcuts", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        SHORTCUTS.forEach { (k, what) ->
            Row {
                Text(k, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(190.dp))
                Text(what, color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

/** Sleep timer: pause after a while, or stop when the episode ends (no Up next). */
@Composable
private fun SleepButton(series: Boolean, onTouch: () -> Unit) {
    val timer = app.kinostash.android.player.SleepTimer
    var open by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timer.mode.value) { while (timer.mode.value is app.kinostash.android.player.SleepTimer.Mode.At) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(15_000) } }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = true; onTouch() }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val on = timer.mode.value != null
            Icon(Icons.Outlined.Bedtime, "Sleep timer", tint = if (on) Accent else Color.White)
            timer.label(now)?.let { Text(" " + it.removePrefix("Sleep in ").replace("Stops after this episode", "End of ep."), color = Accent, fontSize = 12.sp) }
        }
        androidx.compose.material3.DropdownMenu(open, onDismissRequest = { open = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { Text("Off") }, onClick = { timer.cancel(); open = false })
            timer.CHOICES_MIN.forEach { m ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(if (m >= 60) "${m / 60} h${if (m % 60 > 0) " ${m % 60} min" else ""}" else "$m minutes") },
                    onClick = { timer.setMinutes(m); open = false },
                )
            }
            if (series) androidx.compose.material3.DropdownMenuItem(text = { Text("End of this episode") }, onClick = { timer.setEndOfEpisode(); open = false })
        }
    }
}

/** The middle of the thumb is this far from the bar's end when it's all the way there. */
private val SEEK_ENDS = 2.dp

/** [here]: a film that's being downloaded is here as far as this, and gets there without internet. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SeekBar(value: Float, here: Float, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    val colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Color(0x44FFFFFF))
    Slider(
        value = value, onValueChange = onChange, onValueChangeFinished = onDone, modifier = modifier, colors = colors,
        track = { state ->
            Box(contentAlignment = Alignment.CenterStart) {
                SliderDefaults.Track(state, colors = colors)
                if (here > value) Canvas(Modifier.matchParentSize()) {
                    // (The bar leaves a gap around the thumb.)
                    val from = size.width * value + 8.dp.toPx(); val to = size.width * here
                    val end = if (here > 0.99f) size.height / 2 else 2.dp.toPx()
                    if (to > from + end) drawPath(
                        Path().apply { addRoundRect(RoundRect(from, 0f, to, size.height, CornerRadius(2.dp.toPx()), CornerRadius(end), CornerRadius(end), CornerRadius(2.dp.toPx()))) },
                        Color(0x55FFFFFF),
                    )
                }
            }
        },
    )
}

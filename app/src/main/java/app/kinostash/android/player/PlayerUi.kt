package app.kinostash.android.player

import app.kinostash.android.ui.capWidth
import androidx.compose.foundation.layout.FlowRow
import app.kinostash.android.ui.PartyStartOverlay
import app.kinostash.android.Core
import android.graphics.Color as AColor
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import app.kinostash.android.App
import app.kinostash.android.data.StreamItem
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.AppAccent
import app.kinostash.android.ui.Muted
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Sheet { NONE, SUBTITLES, STYLE, AUDIO, SOURCES, SPEED, SLEEP }

@OptIn(UnstableApi::class)
@Composable
fun PlayerUi(a: PlayerActivity) {
    val settings = Core.settings
    var controls by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var pickParty by remember { mutableStateOf(false) }
    var partyChat by remember { mutableStateOf(false) }
    // How the picture fills the screen: as you left it for this show.
    var resize by remember {
        mutableIntStateOf(
            when (TrackMemory.fit(a.req.metaId)) {
                TrackMemory.CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                TrackMemory.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
        )
    }
    // Locked: touches do nothing (for watching in bed or handing the phone over); a tap shows Unlock.
    var locked by remember { mutableStateOf(false) }
    var unlockHint by remember { mutableStateOf(false) }
    // Holding a finger on the video plays at 2× until it's lifted.
    var boosting by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // Double-tap seek feedback
    var seekSide by remember { mutableIntStateOf(0) }
    var seekTotal by remember { mutableIntStateOf(0) }
    var lastSeekAt by remember { mutableLongStateOf(0L) }
    // Brightness / volume HUD
    var hud by remember { mutableStateOf<Pair<ImageVector, Float>?>(null) }
    // Horizontal swipe-to-seek: (start position, target position) while dragging
    var scrub by remember { mutableStateOf<Pair<Long, Long>?>(null) }

    fun touch() { lastInteraction = System.currentTimeMillis() }

    LaunchedEffect(controls, lastInteraction, a.isPlaying.value, sheet) {
        if (controls && a.isPlaying.value && sheet == Sheet.NONE) { delay(3_500); controls = false }
    }
    // (What's to know about the film before there can be small pictures of it: read when they're likely to be needed.)
    LaunchedEffect(controls, a.firstFrame.value) { if (controls && a.firstFrame.value) a.glances.ready() }
    LaunchedEffect(lastSeekAt) { if (lastSeekAt > 0) { delay(900); seekSide = 0; seekTotal = 0 } }
    LaunchedEffect(hud) { if (hud != null) { delay(900); hud = null } }
    LaunchedEffect(unlockHint) { if (unlockHint) { delay(2_500); unlockHint = false } }
    // "Resumed at … Start over": while the film has only just started (not while it's loading: that can take longer).
    LaunchedEffect(a.resumedFrom.longValue, a.firstFrame.value) { if (a.resumedFrom.longValue > 0 && a.firstFrame.value) { delay(10_000); a.resumedFrom.longValue = 0 } }
    // Paused by something else than a tap here (a call, headphones unplugged or their button): show where things are.
    val going = a.wantsPlay.value && !a.held.value
    LaunchedEffect(going) { if (!going && a.firstFrame.value && a.party.value == null) { controls = true; touch() } }

    // Back closes what's open first. With the screen locked it doesn't leave the film: it shows Unlock.
    BackHandler(enabled = partyChat && a.party.value != null) { partyChat = false }
    BackHandler(enabled = sheet == Sheet.STYLE) { sheet = Sheet.NONE }
    BackHandler(enabled = locked) { unlockHint = true }

    fun doubleTapSeek(side: Int) {
        val step = settings.seekStepSec.coerceIn(1, 600)
        val max = settings.seekMaxSec.coerceAtLeast(step)
        val now = System.currentTimeMillis()
        if (seekSide != side || now - lastSeekAt > 900) { seekSide = side; seekTotal = 0 }
        if (seekTotal + step > max) { lastSeekAt = now; return }
        seekTotal += step
        lastSeekAt = now
        a.seekBy(side * step * 1000L)
    }

    // The chat panel takes the right-hand side; the video area shrinks to make room (no overlap).
    val chatShown = partyChat && a.party.value != null
    Box(Modifier.fillMaxSize().background(Color.Black)) {
    Box(Modifier.fillMaxSize().padding(end = if (chatShown) 300.dp else 0.dp)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setKeepContentOnPlayerReset(true) // changing to another copy: the last picture stays until its first one
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    player = a.player
                }
            },
            update = { v ->
                v.resizeMode = resize
                // The built-in subtitle view sits inside the video frame and is resized with it; we draw our own.
                v.subtitleView?.visibility = android.view.View.GONE
            },
        )

        // Subtitles, full-screen and independent of the video's resize mode. Its own composable, so a
        // new subtitle line redraws only the subtitles, not the whole player UI.
        SubtitleLayer(a, showSampleWhenEmpty = sheet == Sheet.STYLE && a.subStyleVersion.intValue.let { !a.ownLookShown })
        StyledLayer(a, resize)

        // Gesture layer: tap = controls, double-tap sides = seek, vertical swipe sides = brightness / volume.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            if (locked || a.party.value != null) return@detectTapGestures // parties keep everyone at one speed
                            val hold = scope.launch {
                                delay(450)
                                boosting = true; controls = false
                                a.player?.setPlaybackSpeed(2f)
                            }
                            tryAwaitRelease()
                            hold.cancel()
                            if (boosting) { boosting = false; a.player?.setPlaybackSpeed(a.speed.floatValue) }
                        },
                        onLongPress = {}, // the hold is handled above; it shouldn't also count as a tap
                        onTap = { o ->
                            if (locked) { unlockHint = !unlockHint; return@detectTapGestures }
                            if (sheet == Sheet.STYLE) { sheet = Sheet.NONE; return@detectTapGestures }
                            val side = if (o.x < size.width / 2) -1 else 1
                            if (seekSide == side && System.currentTimeMillis() - lastSeekAt < 900) doubleTapSeek(side)
                            else { controls = !controls; touch() }
                        },
                        onDoubleTap = { o -> if (locked) unlockHint = true else doubleTapSeek(if (o.x < size.width / 2) -1 else 1) },
                    )
                }
                .pointerInput(Unit) {
                    var left = true
                    var value = 0f
                    // A swipe from the very top or bottom is for the phone: its notifications, or going home.
                    val edge = 48.dp.toPx()
                    var fromEdge = false
                    detectVerticalDragGestures(
                        onDragStart = { o ->
                            left = o.x < size.width / 2
                            fromEdge = o.y < edge || o.y > size.height - edge
                            value = if (left) a.brightness() else a.volume()
                        },
                        onVerticalDrag = { change, dy ->
                            val enabled = !locked && !fromEdge && (if (left) settings.swipeBrightness else settings.swipeVolume)
                            if (enabled) {
                                change.consume()
                                value = (value - dy / size.height * 1.3f).coerceIn(0f, 1f)
                                if (left) a.setBrightness(value) else a.setVolume(value)
                                hud = (if (left) Icons.Outlined.BrightnessMedium else Icons.Outlined.VolumeUp) to value
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    var startMs = 0L
                    var dxTotal = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { startMs = a.player?.currentPosition ?: 0L; dxTotal = 0f },
                        onDragEnd = { scrub?.let { (_, target) -> a.seekTo(target) }; scrub = null; a.glances.done() },
                        onDragCancel = { scrub = null; a.glances.done() },
                        onHorizontalDrag = { change, dx ->
                            if (locked || !settings.swipeSeek || sheet == Sheet.STYLE) return@detectHorizontalDragGestures
                            change.consume()
                            dxTotal += dx
                            val duration = a.player?.duration?.takeIf { it > 0 } ?: Long.MAX_VALUE
                            // A full screen-width swipe = 2 minutes; long swipes speed up slightly.
                            val frac = dxTotal / size.width
                            val deltaMs = (frac * 120_000 * (1 + kotlin.math.abs(frac))).toLong()
                            val to = (startMs + deltaMs).coerceIn(0L, duration)
                            scrub = startMs to to; a.glances.look(to)
                        },
                    )
                },
        )

        // Swipe-to-seek indicator
        scrub?.let { (start, target) ->
            val d = target - start
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            app.kinostash.android.ui.GlanceCard(a.glances, null, 220.dp)
            Column(
                Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text((if (d >= 0) "+" else "−") + fmt(kotlin.math.abs(d)), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("${fmt(target)} / ${fmt(a.player?.duration?.coerceAtLeast(0) ?: 0)}", color = Color.White, fontSize = 13.sp)
            }
            }
        }

        // Double-tap seek bubbles
        if (seekSide != 0) {
            Box(
                Modifier.align(if (seekSide < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 48.dp)
                    .clip(RoundedCornerShape(50)).background(Color(0x99000000)).padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text((if (seekSide < 0) "−" else "+") + "${seekTotal}s", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Brightness / volume HUD
        hud?.let { (icon, v) ->
            Column(
                Modifier.align(Alignment.Center).clip(RoundedCornerShape(16.dp)).background(Color(0xAA000000)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(icon, null, tint = Color.White)
                Spacer(Modifier.height(8.dp))
                Box(Modifier.width(120.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(v).background(Accent))
                }
                Text("${(v * 100).toInt()}%", color = Color.White, fontSize = 13.sp)
            }
        }

        // Until the first picture: the loading screen (curtain opening with each step), fading out as the video starts.
        AnimatedVisibility(!a.firstFrame.value && a.error.value == null, enter = fadeIn(), exit = fadeOut(androidx.compose.animation.core.tween(500))) {
            val meta = remember(a.req.metaId) { app.kinostash.android.ui.MetaCache.get(a.req.metaType, a.req.metaId) }
            val steps = remember(a.req) { app.kinostash.android.ui.LoadStage.steps(torrent = a.req.stream?.infoHash != null, local = a.req.filePath != null) }
            val facts = remember(a.req.videoId, meta) { app.kinostash.android.ui.LoadStage.facts(meta, Core.history.positionFor(a.req.videoId)) }
            val st = a.status.value
            app.kinostash.android.ui.CinemaLoader(
                art = meta?.background ?: a.req.poster, logo = meta?.logo, name = a.req.metaName.ifBlank { a.title.value }, label = a.req.label,
                steps = steps, stage = app.kinostash.android.ui.LoadStage.of(st, steps), status = st, facts = facts, onCancel = { a.finish() },
            )
        }

        // Centre: buffering spinner with status + play/pause, or the big play/pause when controls are shown.
        val err = a.error.value
        val waits = app.kinostash.android.ui.waitsLonger(a.isBuffering.value)
        val showBuffer = a.firstFrame.value && waits && hud == null && seekSide == 0 && !a.glances.looking.value
        val prob = a.problem.value
        if (err != null && prob != null) {
            app.kinostash.android.ui.ProblemView(prob, onFix = { f ->
                when (f) {
                    app.kinostash.android.data.PlaybackProblem.Fix.RETRY -> a.retry()
                    app.kinostash.android.data.PlaybackProblem.Fix.OTHER_SOURCE -> sheet = Sheet.SOURCES
                    app.kinostash.android.data.PlaybackProblem.Fix.EXTERNAL -> a.openExternally()
                }
            }, modifier = Modifier.align(Alignment.Center))
        } else if (err != null) {
            Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(err, color = Color(0xFFFF8A80), textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { sheet = Sheet.SOURCES }) { Text("Try another source", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        } else if (showBuffer) {
            Box(Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent, strokeWidth = 3.dp, modifier = Modifier.size(84.dp))
                IconButton(onClick = { a.togglePlay(); touch() }, modifier = Modifier.size(64.dp)) {
                    Icon(if (going) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, "Play/pause", tint = Color.White, modifier = Modifier.size(36.dp))
                }
            }
            Column(Modifier.align(Alignment.Center).padding(top = 130.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                a.status.value?.let {
                    Text(
                        it, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0x88000000)).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                // Still stuck after reconnecting: offer a copy more people are sharing.
                a.stallSuggestion.value?.let { better ->
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.material3.Button(
                        onClick = { a.switchSource(better); touch() },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                    ) {
                        Text(
                            "Switch to a faster copy" + (better.seeders?.let { " · $it seeds" } ?: ""),
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else if (controls && !locked && sheet != Sheet.STYLE && hud == null && seekSide == 0 && scrub == null && !a.glances.looking.value) {
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Icons.Outlined.Replay10, "Back") { a.seekBy(-settings.seekStepSec * 1000L); touch() }
                RoundButton(if (going) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, "Play/pause", big = true) { a.togglePlay(); touch() }
                RoundButton(Icons.Outlined.Forward10, "Forward") { a.seekBy(settings.seekStepSec * 1000L); touch() }
            }
            // Waiting for a call to end: why, and that you don't have to.
            if (a.held.value && (a.wantsPlay.value || a.party.value != null)) Text(
                a.heldNote.value + ". Press play to watch anyway.", color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(top = 130.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x88000000)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        app.kinostash.android.ui.CopyChangeNote(a.copyChange, Modifier.align(Alignment.TopEnd).padding(top = 64.dp, end = 16.dp), buttons = !locked)

        // Top and bottom bars
        // Hold-for-2× indicator
        AnimatedVisibility(boosting, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Color(0x99000000)).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.FastForward, null, tint = Accent, modifier = Modifier.size(18.dp))
                Text("  2× speed", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
        // Locked: only an Unlock button, shown for a moment after a tap.
        AnimatedVisibility(locked && unlockHint, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterStart).padding(start = 32.dp)) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Color(0xCC000000)).clickable { locked = false; unlockHint = false; controls = true; touch() }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.LockOpen, null, tint = Accent)
                Text("  Tap to unlock", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
        AnimatedVisibility(controls && !locked && sheet != Sheet.STYLE, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val roomy = maxWidth >= 640.dp
            Row(
                Modifier.fillMaxWidth().background(Color(0x88000000)).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { a.finish() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(a.title.value, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    a.party.value?.let { Text(app.kinostash.android.ui.partyLabel(it), color = Accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    app.kinostash.android.ui.RepairLine(a.fromDownload)
                }
                IconButton(onClick = { sheet = Sheet.SUBTITLES; touch() }) { Icon(Icons.Outlined.ClosedCaption, "Subtitles", tint = Color.White) }
                IconButton(onClick = { sheet = Sheet.AUDIO; touch() }) { Icon(Icons.Outlined.Audiotrack, "Audio", tint = Color.White) }
                if (a.req.stream != null || a.req.metaId.isNotBlank()) {
                    app.kinostash.android.ui.QualityButton(a.source.value?.quality, label = this@BoxWithConstraints.maxWidth >= 720.dp) { sheet = Sheet.SOURCES; touch() }
                }
                // On a small screen (or with the party chat open beside the video) the rarer actions
                // go into a menu, so the title keeps room and no icon is pushed off the edge.
                val cycleFit = {
                    resize = when (resize) {
                        AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                    TrackMemory.rememberFit(
                        a.req.metaId,
                        when (resize) {
                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> TrackMemory.CROP
                            AspectRatioFrameLayout.RESIZE_MODE_FILL -> TrackMemory.STRETCH
                            else -> null
                        },
                    )
                    touch()
                }
                val sleepOn = SleepTimer.mode.value != null
                // On a TV: carry on there from this moment (this player closes once it's been sent).
                val tvs by app.kinostash.android.data.TvLink.links.collectAsState()
                var sentToTv by remember { mutableStateOf(false) }
                LaunchedEffect(sentToTv, app.kinostash.android.ui.TvRemote.showing) { if (sentToTv && app.kinostash.android.ui.TvRemote.showing) a.finish() }
                val toTv = {
                    a.pause()
                    sentToTv = true
                    app.kinostash.android.ui.TvRemote.send(a.req.copy(party = null), a.positionMs.longValue)
                }
                if (roomy || tvs.isNotEmpty() || app.kinostash.android.cast.HomeTvs.known) IconButton(onClick = toTv) { Icon(Icons.Outlined.Cast, "Play on TV", tint = Color.White) }
                IconButton(onClick = { if (a.party.value == null) pickParty = true else partyChat = !partyChat; touch() }) {
                    androidx.compose.material3.BadgedBox(badge = {
                        val n = a.party.value?.let { app.kinostash.android.ui.partyUnread(it) } ?: 0
                        if (n > 0 && !partyChat) androidx.compose.material3.Badge { Text("$n") }
                    }) { Icon(Icons.Outlined.Celebration, "Watch party", tint = if (a.party.value != null) Accent else Color.White) }
                }
                if (roomy) {
                    IconButton(onClick = { sheet = Sheet.SPEED; touch() }) { Icon(Icons.Outlined.Speed, "Speed", tint = Color.White) }
                    IconButton(onClick = { sheet = Sheet.SLEEP; touch() }) {
                        Icon(Icons.Outlined.Bedtime, "Sleep timer", tint = if (sleepOn) app.kinostash.android.ui.Accent else Color.White)
                    }
                    IconButton(onClick = cycleFit) { Icon(Icons.Outlined.AspectRatio, "Fit", tint = Color.White) }
                    IconButton(onClick = { locked = true; controls = false; unlockHint = true }) { Icon(Icons.Outlined.Lock, "Lock screen", tint = Color.White) }
                    IconButton(onClick = { a.openExternally() }) { Icon(Icons.Outlined.OpenInNew, "Open in another player", tint = Color.White) }
                } else Box {
                    var more by remember { mutableStateOf(false) }
                    IconButton(onClick = { more = true; touch() }) {
                        Icon(Icons.Outlined.MoreVert, "More", tint = if (sleepOn) app.kinostash.android.ui.Accent else Color.White)
                    }
                    androidx.compose.material3.DropdownMenu(more, onDismissRequest = { more = false }) {
                        @Composable fun Entry(icon: ImageVector, label: String, tint: Color = Color.Unspecified, onClick: () -> Unit) =
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { Icon(icon, null, tint = tint) },
                                onClick = { more = false; onClick() },
                            )
                        if (tvs.isEmpty() && !app.kinostash.android.cast.HomeTvs.known) Entry(Icons.Outlined.Cast, "Play on TV") { toTv() }
                        Entry(Icons.Outlined.Speed, "Speed") { sheet = Sheet.SPEED; touch() }
                        Entry(Icons.Outlined.Bedtime, if (sleepOn) "Sleep timer (on)" else "Sleep timer", if (sleepOn) app.kinostash.android.ui.Accent else Color.Unspecified) { sheet = Sheet.SLEEP; touch() }
                        Entry(Icons.Outlined.AspectRatio, "Fit to screen") { cycleFit() }
                        Entry(Icons.Outlined.Lock, "Lock screen") { locked = true; controls = false; unlockHint = true }
                        Entry(Icons.Outlined.OpenInNew, "Open in another player") { a.openExternally() }
                    }
                }
            }
            }
        }
        AnimatedVisibility(controls && !locked && sheet != Sheet.STYLE, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().background(Color(0x88000000)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (a.resumedFrom.longValue > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Resumed at ${fmt(a.resumedFrom.longValue)}", color = Color.White, fontSize = 13.sp)
                        TextButton(onClick = { a.startOver(); touch() }) { Text("Start over", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                SeekBar(a) { touch() }
            }
        }
        // Above the gesture layer so its buttons take taps.
        app.kinostash.android.player.UpNextCard(a.upNext, Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 96.dp))
        if (!locked) NothingToReadLine(a.unread, Modifier.align(Alignment.BottomStart).padding(start = 24.dp, end = 24.dp, bottom = if (controls) 96.dp else 28.dp)) { a.pickSource(it); touch() }
        // Skip intro / credits: above the seek bar when the controls show, lower when they're hidden.
        a.skip.value?.let { sk ->
            val lift by androidx.compose.animation.core.animateDpAsState(if (controls && !locked) 96.dp else 28.dp, label = "skipLift")
            if (!locked) app.kinostash.android.player.SkipPill(
                sk, a.positionMs.longValue, a.durationMs.longValue, upNextShowing = a.upNext.countdown.value != null,
                onSeek = { a.seekTo(it) }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = lift),
            )
        }
        if (pickParty) app.kinostash.android.ui.PickGroupDialog("Start a watch party with…", onlyHosted = false) { g -> pickParty = false; if (g != null) a.startParty(g.id) }
        when (sheet) {
            Sheet.SUBTITLES -> SubtitleDialog(a, onStyle = { sheet = Sheet.STYLE; controls = false }) { sheet = Sheet.NONE }
            Sheet.STYLE -> SubtitleStylePanel(a) { sheet = Sheet.NONE }
            Sheet.AUDIO -> TrackDialog(a, C.TRACK_TYPE_AUDIO, "Audio") { sheet = Sheet.NONE }
            Sheet.SOURCES -> SourcesDialog(a) { sheet = Sheet.NONE }
            Sheet.SPEED -> SpeedDialog(a) { sheet = Sheet.NONE }
            Sheet.SLEEP -> SleepDialog(a.req.metaType == "series") { sheet = Sheet.NONE }
            Sheet.NONE -> Unit
        }
    }
    // Party chat sits beside the video (which shrinks), never on top of it.
    a.party.value?.let { ps -> if (partyChat) app.kinostash.android.ui.PartyChatPanel(ps, onClose = { partyChat = false }, modifier = Modifier.align(Alignment.CenterEnd)) }
    a.party.value?.let { ps -> PartyStartOverlay(ps) }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, desc: String, big: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(if (big) 72.dp else 56.dp).clip(CircleShape).background(Color(0x66000000)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc, tint = Color.White, modifier = Modifier.size(if (big) 42.dp else 30.dp)) }
}

@kotlin.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(a: PlayerActivity, onTouch: () -> Unit) {
    if (a.live.value) return LiveMark(Modifier.padding(vertical = 14.dp))
    val dur = a.durationMs.longValue.coerceAtLeast(1)
    var scrubbing by remember { mutableStateOf(false) }
    var scrub by remember { mutableFloatStateOf(0f) }
    val progress = if (scrubbing) scrub else (a.positionMs.longValue.toFloat() / dur).coerceIn(0f, 1f)
    val buffered = (a.bufferedMs.longValue.toFloat() / dur).coerceIn(0f, 1f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(fmt((progress * dur).toLong()), color = Color.White, fontSize = 12.sp, modifier = Modifier.width(60.dp))
        Box(Modifier.weight(1f)) {
        // Above your finger: what the film shows where you let go.
        if (scrubbing) app.kinostash.android.ui.AboveBar(scrub, ends = 7.dp, beyond = 60.dp, gap = 2.dp) {
            app.kinostash.android.ui.GlanceCard(a.glances, fmt((scrub * dur).toLong()), 200.dp)
        }
        Slider(
            value = progress,
            onValueChange = { scrubbing = true; scrub = it; onTouch(); a.glances.look((it * dur).toLong()) },
            onValueChangeFinished = { a.seekTo((scrub * dur).toLong()); scrubbing = false; a.glances.done() },
            modifier = Modifier.fillMaxWidth(),
            thumb = { Box(Modifier.size(14.dp).clip(CircleShape).background(Accent)) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val r = CornerRadius(size.height / 2)
                    drawRoundRect(Color(0x44FFFFFF), size = size, cornerRadius = r)
                    drawRoundRect(Color(0x88FFFFFF), size = Size(size.width * buffered, size.height), cornerRadius = r)
                    drawRoundRect(AppAccent, size = Size(size.width * progress, size.height), cornerRadius = r)
                }
            },
            colors = SliderDefaults.colors(),
        )
        }
        // Tap: length / time left / when it ends.
        Text(
            app.kinostash.android.player.TimeLabel.text((progress * dur).toLong(), dur, a.speed.floatValue),
            color = Color.White, fontSize = 12.sp, textAlign = TextAlign.End, maxLines = 1,
            modifier = Modifier.width(72.dp).clickable { app.kinostash.android.player.TimeLabel.next(); onTouch() },
        )
    }
}

@Composable
private fun SubtitleDialog(a: PlayerActivity, onStyle: () -> Unit, onClose: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = a.tracksVersion.intValue
    val tracks = a.tracks(C.TRACK_TYPE_TEXT)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Subtitles") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Delay: ${a.subtitleDelayMs.intValue / 1000.0}s", fontWeight = FontWeight.SemiBold)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(-1000, -250, 250, 1000).forEach { d ->
                        TextButton(onClick = { a.changeSubtitleDelay(d) }) { Text((if (d > 0) "+" else "−") + "${kotlin.math.abs(d) / 1000.0}s", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                Text("Delay applies to addon subtitles.", color = Muted, fontSize = 12.sp)
                TextButton(onClick = onStyle) { Text("Style: size, colour, position, width…", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Spacer(Modifier.height(8.dp))
                val more = a.availableSubs.value.groupBy { it.lang }
                    .map { (lang, subs) -> Triple(lang, PlayerActivity.languageName(lang), subs.size - a.attachedAddonCount(lang)) }
                    .filter { it.third > 0 }.sortedBy { it.second }
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    item { TrackRow("Off", tracks.none { it.selected }) { a.selectTrack(C.TRACK_TYPE_TEXT, null); onClose() } }
                    items(tracks) { t -> TrackRow(t.label, t.selected) { a.selectTrack(C.TRACK_TYPE_TEXT, t); onClose() } }
                    if (a.loadingSubs.value) item { Text("Downloading subtitle…", color = Accent, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)) }
                    if (more.isNotEmpty()) {
                        item { Text("More from addons (tap to load)", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                        items(more, key = { it.first }) { (lang, name, left) ->
                            TrackRow("$name  ($left)", false) { a.loadAddonSubtitle(lang); onClose() }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun TrackDialog(a: PlayerActivity, type: Int, title: String, onClose: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = a.tracksVersion.intValue
    val tracks = a.tracks(type)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                if (tracks.isEmpty()) item { Text("No other tracks", color = Muted) }
                items(tracks) { t -> TrackRow(t.label, t.selected) { a.selectTrack(type, t); onClose() } }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
private fun SourcesDialog(a: PlayerActivity, onClose: () -> Unit) {
    val copies = app.kinostash.android.ui.rememberCopies(a.req.metaType, a.req.videoId)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Quality and source") },
        text = { app.kinostash.android.ui.CopyList(copies, a.source.value, broken = a.error.value != null, next = a.copyChange.next.value, wish = { Sound.wish(a.req.metaType, a.req.metaId, it) }) { s -> a.pickSource(s); onClose() } },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun SpeedDialog(a: PlayerActivity, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Playback speed") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { s ->
                    TrackRow("${s}×", a.speed.floatValue == s) { a.setSpeed(s); onClose() }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun SleepDialog(series: Boolean, onClose: () -> Unit) {
    // Ticks so the remaining time stays current while the dialog is open.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val mode = SleepTimer.mode.value
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Sleep timer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SleepTimer.label(now)?.let { Text(it, color = app.kinostash.android.ui.Accent, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                TrackRow("Off", mode == null) { SleepTimer.cancel(); onClose() }
                SleepTimer.CHOICES_MIN.forEach { m ->
                    TrackRow(if (m >= 60) "${m / 60} h${if (m % 60 > 0) " ${m % 60} min" else ""}" else "$m minutes", false) { SleepTimer.setMinutes(m); onClose() }
                }
                if (series) TrackRow("End of this episode", mode == SleepTimer.Mode.EndOfEpisode) { SleepTimer.setEndOfEpisode(); onClose() }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Live subtitle styling over the video: changes show immediately and are saved as your defaults. */
@Composable
private fun BoxScope.SubtitleStylePanel(a: PlayerActivity, onClose: () -> Unit) {
    val s = Core.settings
    var size by remember { mutableFloatStateOf(s.subtitleSizePercent.toFloat()) }
    var color by remember { mutableIntStateOf(s.subtitleTextColor) }
    var bg by remember { mutableIntStateOf(s.subtitleBackgroundColor) }
    var outline by remember { mutableStateOf(s.subtitleOutline) }
    var posY by remember { mutableFloatStateOf(s.subtitlePositionPercent.toFloat()) }
    var posX by remember { mutableFloatStateOf(s.subtitleOffsetXPercent.toFloat()) }
    var width by remember { mutableFloatStateOf(s.subtitleWidthPercent.toFloat()) }
    fun changed() { a.subStyleVersion.intValue++ }

    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(360.dp)
                .background(Color(0xF0101218)).pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Subtitle style", fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, modifier = Modifier.weight(1f))
                TextButton(modifier = Modifier.capWidth(), onClick = {
                    s.resetSubtitleStyle()
                    size = 100f; color = s.subtitleTextColor; bg = 0; outline = true; posY = 8f; posX = 0f; width = 100f; changed()
                }) { Text("Reset", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                TextButton(modifier = Modifier.capWidth(), onClick = onClose) { Text("Done", color = Accent, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PanelSlider("Size", "${size.toInt()}%", size, 50f..250f) { size = it; s.subtitleSizePercent = it.toInt(); changed() }
                PanelSlider("Width", "${width.toInt()}%", width, 50f..150f) { width = it; s.subtitleWidthPercent = it.toInt(); changed() }
                Text("Below 100% squeezes wide text, above stretches it.", color = Muted, fontSize = 11.sp)
                PanelSlider("Up / down", "${posY.toInt()}%", posY, 0f..60f) { posY = it; s.subtitlePositionPercent = it.toInt(); changed() }
                PanelSlider("Left / right", "%+d%%".format(posX.toInt()), posX, -40f..40f) { posX = it; s.subtitleOffsetXPercent = it.toInt(); changed() }
                Spacer(Modifier.height(6.dp))
                Text("Text colour", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                app.kinostash.android.ui.Swatches(app.kinostash.android.ui.TEXT_COLORS, color) { color = it; s.subtitleTextColor = it; changed() }
                Spacer(Modifier.height(6.dp))
                Text("Background", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                app.kinostash.android.ui.Swatches(app.kinostash.android.ui.BG_COLORS, bg) { bg = it; s.subtitleBackgroundColor = it; changed() }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Outline", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(outline, { outline = it; s.subtitleOutline = it; changed() },
                        colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Accent))
                }
                if (a.haveOwnLook) {
                    var own by remember { mutableStateOf(s.subtitleOwnLook) }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(app.kinostash.android.ui.OWN_LOOK, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text("With these on, only the size above applies.", color = Muted, fontSize = 11.sp)
                        }
                        androidx.compose.material3.Switch(own, { own = it; a.keepOwnLook(it) }, colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Accent))
                    }
                }
            }
        }
    }
}

/** A compact one-line slider: label on the left, value on the right, slider below. */
@Composable
private fun PanelSlider(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(value, fontSize = 14.sp, color = Accent)
        }
        androidx.compose.material3.Slider(
            value = v, onValueChange = onChange, valueRange = range, modifier = Modifier.height(32.dp),
            colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Color(0x44FFFFFF)),
        )
    }
}

/** Subtitles with a look of their own, right where the film is ([way]: how it's fitted in, one of AspectRatioFrameLayout's). */
@OptIn(UnstableApi::class)
@Composable
internal fun StyledLayer(a: PlayerActivity, way: Int) {
    val size = remember(a.subStyleVersion.intValue) { Core.settings.subtitleSizePercent / 100f }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx -> app.kinostash.android.player.styled.StyledView(ctx, a.styled) }, update = { v -> v.way = way; a.styled.lines = size })
}

@OptIn(UnstableApi::class)
@Composable
internal fun SubtitleLayer(a: PlayerActivity, showSampleWhenEmpty: Boolean) {
    val settings = Core.settings
    val styleVersion = a.subStyleVersion.intValue
    val cues = a.cues.value
    val showSample = showSampleWhenEmpty && cues.isEmpty()
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx -> SubtitleView(ctx) },
        update = { v ->
            // The style only changes when the subtitle settings do (subStyleVersion), not per line.
            if (v.tag != styleVersion) {
                v.tag = styleVersion
                v.setApplyEmbeddedStyles(false)
                v.setApplyEmbeddedFontSizes(false)
                v.setStyle(
                    CaptionStyleCompat(
                        settings.subtitleTextColor, settings.subtitleBackgroundColor, AColor.TRANSPARENT,
                        if (settings.subtitleOutline) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
                        AColor.BLACK, null,
                    ),
                )
                v.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * settings.subtitleSizePercent / 100f)
                v.setBottomPaddingFraction(settings.subtitlePositionPercent / 100f)
                v.scaleX = settings.subtitleWidthPercent / 100f
            }
            v.post { v.pivotX = v.width / 2f; v.translationX = v.width * settings.subtitleOffsetXPercent / 100f }
            v.setCues(
                if (showSample) listOf(androidx.media3.common.text.Cue.Builder().setText("Subtitle preview\nThis is how subtitles look").build())
                else cues,
            )
        },
    )
}

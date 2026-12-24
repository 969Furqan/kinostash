package app.kinostash.android.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.Muted
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * The last card or button that had focus, so closing a title page puts you back where you opened
 * it from (Compose's own focus restorer crashes inside scrolling rows in this version).
 */
object FocusMemory {
    var last: FocusRequester? = null
    /** While a panel is open: what had focus before it. */
    internal var underPanel: FocusRequester? = null
}

/** For something that opens over a page: when it closes, focus goes back to the button or row it was opened from. */
@Composable
fun ReturnFocus() {
    // A panel opened from another panel goes back to where that one was opened from.
    val back = remember { FocusMemory.underPanel ?: FocusMemory.last }
    androidx.compose.runtime.DisposableEffect(Unit) {
        FocusMemory.underPanel = back
        onDispose {
            FocusMemory.underPanel = null
            FocusMemory.last = back
            runCatching { back?.requestFocus() }
        }
    }
}

/**
 * Holds focus while what it should go to is still loading. [hold] takes it off whatever has it now:
 * often a button that's about to go away, and then Android would put focus on the first thing it
 * finds (the menu, or the search box with its keyboard). From here focus moves into [list] as soon
 * as that has something to move to, or to whatever else on the page asks for it.
 */
class FocusKeeper {
    private val here = FocusRequester()
    /** The list's rows; moving here goes to the first one showing. */
    val rows = FocusRequester()
    private var holding by mutableStateOf(false)
    private var had = false
    /** Focus is on something in the list. */
    var inList by mutableStateOf(false)
        private set

    /** For the list itself. */
    val list: Modifier = Modifier.focusRequester(rows).onFocusChanged { inList = it.hasFocus }

    fun hold() { holding = true; runCatching { here.requestFocus() } }

    /** Where focus waits (nothing to see). [ready]: it may go on into the list. */
    @Composable
    fun Place(ready: Boolean) {
        Box(
            Modifier.focusRequester(here)
                // Moved on, by itself or with the remote: don't pull focus into the list any more.
                .onFocusChanged { if (it.isFocused) had = true else if (had) { had = false; holding = false } }
                .focusProperties { canFocus = holding }
                .focusable(),
        )
        LaunchedEffect(holding, ready) {
            while (holding && ready) {
                delay(50)
                runCatching { rows.requestFocus() }
                if (inList) holding = false
            }
        }
    }
}

/** Remembers this element as [FocusMemory.last] while it has focus. */
@Composable
fun Modifier.rememberedFocus(focused: Boolean): Modifier {
    val req = remember { FocusRequester() }
    LaunchedEffect(focused) { if (focused) FocusMemory.last = req }
    return this.then(Modifier.focusRequester(req))
}

/**
 * The remote's arrows leave a text field, and OK opens the keyboard again. Compose does this for most
 * remotes, but not for one that works through HDMI (the TV's own remote driving a stick or box): its
 * presses only moved the cursor, so there was no way out of the field.
 */
@Composable
fun Modifier.remoteKeys(): Modifier {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    return onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        // A real keyboard's ◀ ▶ still move the cursor.
        val typing = e.nativeKeyEvent.source == android.view.InputDevice.SOURCE_KEYBOARD
        when (e.key) {
            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            Key.DirectionLeft -> !typing && focus.moveFocus(FocusDirection.Left)
            Key.DirectionRight -> !typing && focus.moveFocus(FocusDirection.Right)
            Key.DirectionCenter -> { keyboard?.show(); true }
            else -> false
        }
    }
}

/** Text on the accent colour (buttons, focused chips). */
val OnAccent = Color(0xFF1A1205)
val CardBg = Color(0xFF1C1D23)

/** Drawn a little bigger while it has focus. (The layer is always there: put in at that moment, it would shift what a list is just lining up with.) */
@Composable
private fun Modifier.growing(focused: Boolean, to: Float): Modifier {
    val scale = animateFloatAsState(if (focused) to else 1f, label = "focus")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/**
 * Something you can move to with the remote and press: grows a little and gets a ring when focused,
 * as on Crunchyroll's TV app. [onLongClick] is a long press of the remote's OK button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tvClickable(
    shape: Shape = RoundedCornerShape(10.dp),
    scaleTo: Float = 1.06f,
    ring: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onFocus: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    if (onFocus != null) LaunchedEffect(focused) { onFocus(focused) }
    return this
        .rememberedFocus(focused)
        // (Outside what grows: lists line up with where it is, not with how far it has grown by then.)
        .combinedClickable(interactionSource = source, indication = null, onLongClick = onLongClick, onClick = onClick)
        .growing(focused, scaleTo)
        .then(if (ring && focused) Modifier.border(3.dp, Color.White, shape) else Modifier)
        .clip(shape)
}

/** A pill button: accent when it has focus (or is [primary]), quiet otherwise. */
@Composable
fun TvButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
    onFocus: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    if (onFocus != null) LaunchedEffect(focused) { onFocus(focused) }
    val bg = when { focused -> Color.White; primary -> Accent; else -> Color(0x33FFFFFF) }
    val fg = if (focused || primary) Color(0xFF111111) else Color.White
    Row(
        modifier
            .rememberedFocus(focused)
            .combinedClickable(interactionSource = source, indication = null, onClick = onClick)
            .growing(focused, 1.05f)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 22.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp)); if (text.isNotEmpty()) Spacer(Modifier.width(8.dp)) }
        if (text.isNotEmpty()) Text(text, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A row heading over a row of cards. As high in every font ([rowLead] counts on it). */
@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier) {
    val height = with(LocalDensity.current) { TITLE.toDp() }
    Text(
        text, color = Color.White, fontSize = 19.sp, lineHeight = TITLE, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = modifier.padding(start = 4.dp, bottom = 10.dp).height(height).wrapContentHeight(unbounded = true),
    )
}
private val TITLE = 24.sp

/**
 * For [PinnedScroll]: how far down the cards of the row in use are, so that its [RowTitle] stays in
 * sight above them. (One less: the row starts just above the list's edge, so it's the one the list
 * holds on to when rows come in above it.)
 */
@Composable
fun rowLead(): Float = with(LocalDensity.current) { TITLE.toPx() + (10.dp + 8.dp - 1.dp).toPx() }

/** A portrait poster with its name underneath. */
@Composable
fun PosterCard(
    name: String,
    poster: String?,
    modifier: Modifier = Modifier,
    width: Dp = 140.dp,
    caption: String? = null,
    watched: Boolean = false,
    onFocus: ((Boolean) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(modifier.width(width)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .tvClickable(onLongClick = onLongClick, onFocus = onFocus, onClick = onClick)
                .background(CardBg),
        ) {
            if (poster != null) AsyncImage(poster, name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(name, color = Muted, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center).padding(10.dp), maxLines = 4)
            if (watched) Icon(Icons.Filled.CheckCircle, "Watched", tint = Accent, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        caption?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** Where a [PosterCard] will be. */
@Composable
fun PosterPlaceholder(width: Dp) {
    Column(Modifier.width(width)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(CardBg, RoundedCornerShape(10.dp)))
        Spacer(Modifier.height(8.dp))
        Text(" \n ", fontSize = 14.sp)
    }
}

/** A 16:9 card (an episode, or something you're watching) with a progress line along its bottom. */
@Composable
fun WideCard(
    title: String,
    image: String?,
    modifier: Modifier = Modifier,
    width: Dp = 260.dp,
    caption: String? = null,
    progress: Float? = null,
    watched: Boolean = false,
    onFocus: ((Boolean) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(modifier.width(width)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .tvClickable(onLongClick = onLongClick, onFocus = onFocus, onClick = onClick)
                .background(CardBg),
        ) {
            if (image != null) AsyncImage(image, title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (watched) Icon(Icons.Filled.CheckCircle, "Watched", tint = Accent, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp))
            if (progress != null && progress > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x66000000))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp).background(Accent))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        caption?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/**
 * A backdrop filling the top right of the screen, fading into the background towards the bottom
 * and the left, where the text sits (Crunchyroll's title pages and Home).
 */
@Composable
fun Backdrop(url: String?, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        androidx.compose.animation.Crossfade(url, label = "backdrop") { u ->
            if (u != null) AsyncImage(u, null, contentScale = ContentScale.Crop, alignment = Alignment.TopEnd, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Bg, 0.35f to Bg.copy(alpha = 0.85f), 0.75f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 0.9f to Bg)))
    }
}

/** A title's logo when it has one and it has loaded; its name in large type otherwise. */
@Composable
fun TitleArt(logo: String?, name: String, logoHeight: Dp, textSize: androidx.compose.ui.unit.TextUnit, width: Dp) {
    var loaded by androidx.compose.runtime.remember(logo) { androidx.compose.runtime.mutableStateOf(false) }
    Box(Modifier.width(width)) {
        if (!loaded) Text(name, color = Color.White, fontSize = textSize, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = textSize * 1.1f)
        if (logo != null) AsyncImage(
            logo, name, alignment = Alignment.CenterStart,
            onSuccess = { loaded = true }, onError = { loaded = false },
            modifier = Modifier.height(logoHeight).fillMaxWidth(),
        )
    }
}

/** "2019 · ★ 7.8 · Drama, Crime": a title's facts on one line. */
fun factsLine(vararg parts: String?): String = parts.filterNotNull().filter { it.isNotBlank() }.joinToString("  ·  ")

/**
 * Scrolling that keeps the focused row near the top of the screen (Crunchyroll's Home and title
 * pages) instead of the least scroll that shows it, so the row in use is always in the same place.
 */
@OptIn(ExperimentalFoundationApi::class)
class PinnedScroll(private val leadPx: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - leadPx
}

/** Horizontal rows of cards: keep a card that gets focus a little in from the left edge. */
@OptIn(ExperimentalFoundationApi::class)
class RowScroll(private val leadPx: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val end = offset + size
        return when {
            offset < leadPx -> offset - leadPx
            end > containerSize - leadPx -> end - (containerSize - leadPx)
            else -> 0f
        }
    }
}

/** "1h 12m left", "12m left". */
fun timeLeft(positionMs: Long, durationMs: Long): String? {
    if (durationMs <= 0) return null
    val m = ((durationMs - positionMs) / 60_000).coerceAtLeast(1)
    return if (m >= 60) "${m / 60}h ${m % 60}m left" else "${m}m left"
}

/** A page heading at the top left. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = modifier)
}

/** Text placed where content would be, for an empty or failed page. */
@Composable
fun EmptyNote(title: String, body: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        body?.let { Text(it, color = Muted, fontSize = 15.sp) }
    }
}

/**
 * The remote's Back is always "back". Left to Compose it's "out of this button, to what's around it" first: that press seemed to do
 * nothing, and in the player the arrow keys had nowhere to go from there, until Back was pressed again.
 */
class BackKey {
    private var down = false

    /** Whether [e] was for this; [back] once it's let go of. */
    fun takes(e: android.view.KeyEvent, back: () -> Unit): Boolean {
        if (e.keyCode != android.view.KeyEvent.KEYCODE_BACK) return false
        if (e.action == android.view.KeyEvent.ACTION_DOWN) { if (e.repeatCount == 0) down = true }
        // (Pressed somewhere else, a dialog that's gone since: that was all.)
        else if (down) { down = false; if (!e.isCanceled) back() }
        return true
    }
}

/** Puts the focus there once it's on screen: on a slow TV that can take a moment. False: it never was. */
suspend fun FocusRequester.takeWhenThere(tries: Int = 40): Boolean {
    repeat(tries) { if (runCatching { requestFocus() }.isSuccess) return true; delay(25) }
    return false
}

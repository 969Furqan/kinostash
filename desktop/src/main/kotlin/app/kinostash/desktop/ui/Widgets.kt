package app.kinostash.desktop.ui

import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.layout.widthIn
import app.kinostash.android.ui.shimmer
import androidx.compose.foundation.interaction.collectIsPressedAsState
import app.kinostash.android.ui.orWhiteInContrast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.CategoryDialog
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.Surface2
import app.kinostash.android.ui.TitleActions
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/** Everything a poster needs to show and act on. */
data class PosterData(
    val type: String, val id: String, val name: String, val poster: String?,
    val subtitle: String? = null, val rating: String? = null, val progress: Float? = null,
    val downloaded: Boolean = false, val watched: Boolean = false,
)

/** Right-click menu for a title (library, categories, watched, download). */
@Composable
fun TitleContextMenu(type: String, id: String, name: String, poster: String?, extra: List<ContextMenuItem> = emptyList(), content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    var categories by remember { mutableStateOf(false) }
    var forGroup by remember { mutableStateOf<((String) -> Unit)?>(null) }
    forGroup?.let { act -> app.kinostash.android.ui.PickGroupDialog("Download for which group?", onlyHosted = true) { g -> forGroup = null; if (g != null) act(g.id) } }
    var planNight by remember { mutableStateOf(false) }
    if (planNight) app.kinostash.android.ui.PlanNightDialog(type, id) { planNight = false }
    var suggest by remember { mutableStateOf(false) }
    if (suggest) app.kinostash.android.ui.PickGroupDialog("Suggest to which group?", onlyHosted = false) { g ->
        suggest = false
        if (g != null) { Core.groups.addToWatchlist(g.id, type, id, name, poster); Core.platform.toast("Added to ${Core.groups.live.value[g.id]?.name ?: g.name}'s watchlist") }
    }
    ContextMenuArea(items = {
        val inLib = Core.library.contains(id)
        val item = LibraryItem(id, type, name, poster, System.currentTimeMillis())
        fun withMeta(block: suspend (app.kinostash.android.data.MetaDetail) -> Unit) = scope.launch {
            val m = MetaCache.get(type, id) ?: Core.addons.meta(type, id)?.also { MetaCache.put(it) }
            if (m == null) Core.platform.toast("Couldn't load details") else block(m)
        }
        buildList {
            addAll(extra)
            add(ContextMenuItem(if (inLib) "Remove from library" else "Add to library") { if (inLib) app.kinostash.android.ui.LibraryUndo.remove(id) else Core.library.add(item) })
            add(ContextMenuItem("Add to category…") { categories = true })
            add(ContextMenuItem("Mark as watched") {
                withMeta { m -> if (type == "movie" || m.videos.isEmpty()) TitleActions.setMovieWatched(m, true) else TitleActions.setWatched(m, TitleActions.aired(m), true) }
            })
            add(ContextMenuItem("Mark as not watched") {
                withMeta { m -> if (type == "movie" || m.videos.isEmpty()) TitleActions.setMovieWatched(m, false) else TitleActions.setWatched(m, m.videos, false) }
            })
            if (Core.groups.groups.value.isNotEmpty()) add(ContextMenuItem("Suggest to a group's watchlist…") { suggest = true })
            if (Core.groups.groups.value.isNotEmpty()) add(ContextMenuItem(if (type == "movie") "Plan a movie night…" else "Plan a watch night (next episode)…") { planNight = true })
            if (type == "movie") add(ContextMenuItem("Download (best)") { withMeta { m -> Core.platform.toast(TitleActions.autoDownload(m, null)) } })
            if (Core.groups.hostedGroups().isNotEmpty()) add(ContextMenuItem(if (type == "movie") "Download for a group…" else "Download unwatched for a group…") {
                forGroup = { gid -> withMeta { m -> if (type == "movie") Core.platform.toast(TitleActions.autoDownload(m, null, gid)) else TitleActions.queueDownloads(m, TitleActions.aired(m).filter { !Core.history.isWatched(it.id) }, gid) } }
            })
            else add(ContextMenuItem("Download all unwatched") {
                withMeta { m -> TitleActions.queueDownloads(m, TitleActions.aired(m).filter { !Core.history.isWatched(it.id) }) }
            })
        }
    }) { content() }
    if (categories) CategoryDialog(LibraryItem(id, type, name, poster, System.currentTimeMillis())) { categories = false }
}

/** A poster card that lifts on hover; click opens, right-click shows the title menu. */
@Composable
fun DesktopPoster(p: PosterData, width: Dp = 150.dp, menuExtra: List<ContextMenuItem> = emptyList(), onOpen: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val pressed by hover.collectIsPressedAsState()
    // Lifts (bigger, soft shadow, amber edge) under the mouse and dips while clicked; all eased, nothing pops.
    val scale by animateFloatAsState(
        when { app.kinostash.android.ui.Appearance.reduceMotion -> 1f; pressed -> 1.0f; hovered -> 1.05f; else -> 1f },
        androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 500f), label = "lift",
    )
    val lift by androidx.compose.animation.core.animateDpAsState(if (hovered && !pressed) 18.dp else 0.dp, app.kinostash.android.ui.Motion.color(), label = "shadow")
    val edge by androidx.compose.animation.animateColorAsState(if (hovered) Accent else Accent.copy(alpha = 0f), app.kinostash.android.ui.Motion.color(), label = "edge")
    // Resting the mouse on a poster starts loading its details, so the page opens filled in.
    if (hovered) androidx.compose.runtime.LaunchedEffect(p.type, p.id) {
        kotlinx.coroutines.delay(250)
        app.kinostash.android.ui.MetaCache.prefetch(p.type, p.id)
    }
    TitleContextMenu(p.type, p.id, p.name, p.poster, menuExtra) {
        Column(Modifier.width(width).hoverable(hover).clickable(interactionSource = hover, indication = null, onClick = onOpen)) {
            Box(
                Modifier.fillMaxWidth().height(width * 1.5f).graphicsLayer {
                    scaleX = scale; scaleY = scale
                    shadowElevation = lift.toPx(); shape = RoundedCornerShape(10.dp); clip = true
                }
                    .background(Surface2)
                    .border(2.dp, edge, RoundedCornerShape(10.dp)),
            ) {
                AsyncImage(p.poster, p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (p.poster == null) Text(p.name, Modifier.align(Alignment.Center).padding(8.dp), color = Muted)
                p.rating?.let {
                    Text("★ $it", Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 2.dp), color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (p.downloaded) Chip(Icons.Outlined.DownloadDone)
                    if (p.watched) Chip(Icons.Outlined.Check)
                }
                androidx.compose.animation.AnimatedVisibility(
                    hovered, Modifier.align(Alignment.Center),
                    enter = app.kinostash.android.ui.Motion.popIn(0.7f, 160),
                    exit = app.kinostash.android.ui.Motion.popOut(0.85f, 120),
                ) {
                    Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.PlayArrow, null, tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                }
                p.progress?.takeIf { it > 0f }?.let {
                    LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().height(4.dp).align(Alignment.BottomCenter), color = Accent)
                }
            }
            PosterText(p.name, p.subtitle, hovered)
        }
    }
}

/** Always one title line and one subtitle line, so every row has the same height (no jumps while loading). */
@Composable
private fun PosterText(name: String, subtitle: String?, hovered: Boolean) {
    Spacer(Modifier.height(8.dp))
    // A cut-off title shows in full in a tooltip under the mouse (the line itself stays one line).
    var cut by remember(name) { mutableStateOf(false) }
    val title: @Composable () -> Unit = {
        Text(
            name, fontSize = 13.sp, color = if (hovered) Color.White else Color(0xFFDDE0E6).orWhiteInContrast, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Medium, onTextLayout = { cut = it.hasVisualOverflow },
        )
    }
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    if (cut) androidx.compose.foundation.TooltipArea(
        tooltip = {
            Text(name, color = Color.White, fontSize = 13.sp, modifier = Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(6.dp)).background(Surface2).padding(horizontal = 10.dp, vertical = 6.dp))
        },
        delayMillis = 350,
    ) { title() } else title()
    Text(subtitle.orEmpty(), fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** A blank poster while a row loads: exactly as tall as a loaded [DesktopPoster]. */
@Composable
fun DesktopPosterPlaceholder(width: Dp = 150.dp) {
    Column(Modifier.width(width)) {
        Box(Modifier.fillMaxWidth().height(width * 1.5f).clip(RoundedCornerShape(10.dp)).background(Surface2).shimmer())
        PosterText("", null, false)
    }
}

@Composable
private fun Chip(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    // Filled in the accent with a dark ring: clear on bright and dark artwork alike.
    Box(
        Modifier.size(24.dp).clip(CircleShape).background(Accent).border(1.5.dp, Color(0x99000000), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = androidx.compose.ui.graphics.lerp(Accent, Color.Black, 0.85f), modifier = Modifier.size(15.dp))
    }
}

/** A titled horizontal row with ‹ › buttons (mouse users can't swipe). */
@Composable
fun ScrollRow(title: String, action: (@Composable () -> Unit)? = null, itemWidth: Dp = 150.dp, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Column(Modifier.fillMaxWidth().hoverable(hover).padding(vertical = 10.dp)) {
        Row(Modifier.padding(horizontal = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            action?.invoke()
        }
        Spacer(Modifier.height(12.dp))
        Box {
            LazyRow(state = state, contentPadding = PaddingValues(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), content = content)
            androidx.compose.animation.AnimatedVisibility(hovered && state.canScrollBackward, Modifier.align(Alignment.CenterStart), enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
                Arrow(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, Modifier) { scope.launch { state.animateScrollBy(-900f) } }
            }
            androidx.compose.animation.AnimatedVisibility(hovered && state.canScrollForward, Modifier.align(Alignment.CenterEnd), enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
                Arrow(Icons.AutoMirrored.Outlined.KeyboardArrowRight, Modifier) { scope.launch { state.animateScrollBy(900f) } }
            }
        }
    }
}

@Composable
private fun Arrow(icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.padding(horizontal = 6.dp).size(46.dp).clip(CircleShape).background(Color(0xDD17191F)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(30.dp)) }
}

/** Dark gradient used over background art. */
val Scrim: Brush get() = Brush.verticalGradient(listOf(app.kinostash.android.ui.Bg.copy(alpha = 0.2f), app.kinostash.android.ui.Bg.copy(alpha = 0.8f), app.kinostash.android.ui.Bg))
val SideScrim: Brush get() = Brush.horizontalGradient(listOf(app.kinostash.android.ui.Bg.copy(alpha = 0.95f), app.kinostash.android.ui.Bg.copy(alpha = 0.7f), app.kinostash.android.ui.Bg.copy(alpha = 0f)))

@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, modifier = modifier.padding(start = 32.dp, top = 4.dp, bottom = 12.dp))
}

@Composable
fun Pill(label: String, selected: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Row(
        Modifier.height(TOOLBAR_HEIGHT).clip(RoundedCornerShape(TOOLBAR_HEIGHT / 2)).background(if (selected) Accent else Surface2).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { androidx.compose.material3.Icon(icon, null, tint = if (selected) Color(0xFF1A1205) else Accent, modifier = Modifier.size(18.dp)); androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp)) }
        Text(label, fontSize = 13.sp, color = if (selected) Color(0xFF1A1205) else Color.White, fontWeight = if (selected) FontWeight.Bold else null, maxLines = 1)
    }
}

/** Every pill, menu and search box in a row of controls is this tall, so they line up. */
val TOOLBAR_HEIGHT = 38.dp

/** A rounded search box (settings search, find in library); ✕ clears it, Esc too. */
@Composable
fun FindField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(
        modifier.height(TOOLBAR_HEIGHT).clip(androidx.compose.foundation.shape.RoundedCornerShape(TOOLBAR_HEIGHT / 2)).background(app.kinostash.android.ui.Surface2).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Search, null, tint = app.kinostash.android.ui.Muted, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f).padding(start = 8.dp)) {
            if (value.isEmpty()) Text(placeholder, color = app.kinostash.android.ui.Muted, fontSize = 14.sp, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(
                value, onChange, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 14.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(app.kinostash.android.ui.Accent),
                modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                    if (e.key == androidx.compose.ui.input.key.Key.Escape && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && value.isNotEmpty()) { onChange(""); true } else false
                },
            )
        }
        if (value.isNotEmpty()) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Clear, "Clear", tint = app.kinostash.android.ui.Muted, modifier = Modifier.size(18.dp).clickable { onChange("") })
    }
}

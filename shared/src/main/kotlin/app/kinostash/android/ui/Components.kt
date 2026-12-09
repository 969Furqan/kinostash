package app.kinostash.android.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Check
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Poster(
    url: String?,
    title: String,
    subtitle: String? = null,
    width: Dp = 112.dp,
    progress: Float? = null,
    rating: String? = null,
    downloaded: Boolean = false,
    watched: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    /** Called as soon as a finger lands on the poster (before the tap completes), e.g. to start loading. */
    onPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    // Sinks a little while pressed, so a tap feels answered right away.
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    if (onPress != null) androidx.compose.runtime.LaunchedEffect(pressed) { if (pressed) onPress() }
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (pressed && !Appearance.reduceMotion) 0.95f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 600f), label = "press",
    )
    Column(Modifier.width(width).combinedClickable(interactionSource = press, indication = null, onClick = onClick, onLongClick = onLongClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).graphicsLayer { scaleX = scale; scaleY = scale }.clip(RoundedCornerShape(10.dp)).background(Surface2)) {
            AsyncImage(model = url, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            rating?.takeIf { it.isNotBlank() && it != "0" }?.let {
                Text(
                    "★ $it", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1C1300),
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp).clip(RoundedCornerShape(4.dp)).background(Accent).padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            if (downloaded || watched) {
                Row(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    if (downloaded) Badge(androidx.compose.material.icons.Icons.Outlined.DownloadDone, "Downloaded")
                    if (watched) Badge(androidx.compose.material.icons.Icons.Outlined.Check, "Watched")
                }
            }
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter),
                    color = Accent, trackColor = Color(0x66000000),
                )
            }
        }
        PosterText(title, subtitle)
    }
}

/**
 * Title and subtitle under a poster, always the same height (two title lines, one subtitle line) so
 * rows don't change height when they load and the list doesn't jump while scrolling.
 */
@Composable
private fun PosterText(title: String, subtitle: String?) {
    Spacer(Modifier.height(6.dp))
    // Fixed height (two title lines + one subtitle line), with the subtitle right under the title and
    // any spare room at the bottom: rows don't change height, and short titles don't leave a gap.
    val height = with(androidx.compose.ui.platform.LocalDensity.current) { TITLE_LINE.toDp() * 2 + SUB_LINE.toDp() }
    Column(Modifier.height(height)) {
        Text(title, fontSize = 13.sp, lineHeight = TITLE_LINE, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 11.sp, lineHeight = SUB_LINE, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val TITLE_LINE = 17.sp
private val SUB_LINE = 15.sp

/** A poster-sized blank while a row loads: exactly as tall as a loaded [Poster]. */
@Composable
fun PosterPlaceholder(width: Dp = 112.dp) {
    Column(Modifier.width(width)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Surface2).shimmer())
        PosterText("", null)
    }
}

@Composable
fun Badge(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String) {
    // Filled in the accent with a dark ring: clear on bright and dark artwork alike.
    Box(
        Modifier.padding(start = 4.dp).size(22.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Accent)
            .then(Modifier.border(1.5.dp, Color(0x99000000), androidx.compose.foundation.shape.CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(icon, desc, tint = androidx.compose.ui.graphics.lerp(Accent, Color.Black, 0.85f), modifier = Modifier.size(14.dp))
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
fun Loading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
}

@Composable
fun Message(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { Text(text, color = Muted) }
}

/**
 * An episode's date: with weekday and time while it's upcoming or just out ("Mon 30 Nov 2026, 09:00"),
 * just the day once it's older than a week ("21 Jan 2008"), where the time is only noise.
 */
fun episodeDate(epochMs: Long, now: Long = System.currentTimeMillis()): String =
    if (epochMs > now - 7L * 24 * 3600_000) formatRelease(epochMs)
    else java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(epochMs))

/** "Mon 30 Nov, 09:00" in the phone's time zone and locale. */
fun formatRelease(epochMs: Long): String =
    java.text.SimpleDateFormat("EEE d MMM yyyy, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(epochMs))

/**
 * Collect only the part of [this] flow a screen uses: recomposes when [f]'s result changes, not on
 * every update (download progress ticks and resume-point saves update their flows several times a
 * second). [keys] are whatever [f] reads besides the flow's value.
 */
@Composable
fun <T, R> kotlinx.coroutines.flow.StateFlow<T>.collectDerived(vararg keys: Any?, f: (T) -> R): androidx.compose.runtime.State<R> {
    val flow = androidx.compose.runtime.remember(this, *keys) {
        this.map { f(it) }.distinctUntilChanged()
    }
    return flow.collectAsState(androidx.compose.runtime.remember(this, *keys) { f(value) })
}

/** Titles (meta ids) with a finished download; changes only when a download finishes or is deleted. */
@Composable
fun rememberDownloadedMetaIds(): androidx.compose.runtime.State<Set<String>> =
    app.kinostash.android.downloads.OfflineDownloads.store.items.collectDerived { list ->
        list.asSequence().filter { it.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED }.mapNotNull { it.metaId }.toHashSet()
    }

/** A friendly empty screen: a big icon, what's missing, and how to fill it. */
@Composable
fun EmptyState(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, hint: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Surface2), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(icon, null, tint = Accent, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(hint, fontSize = 13.sp, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(14.dp)); action() }
    }
}

/** Fades the last [width] of a horizontally scrolling row, so a cut-off chip reads as "more this way". */
fun Modifier.fadeEnd(width: Dp = 28.dp): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val w = width.toPx().coerceAtMost(size.width)
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
            topLeft = androidx.compose.ui.geometry.Offset(size.width - w, 0f),
            size = androidx.compose.ui.geometry.Size(w, size.height),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
    }

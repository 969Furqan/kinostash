package app.kinostash.android.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaPreview
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay


/** The titles the hero cycles through for [tab]: the first catalog's top 8 (cached first, then fresh). */
@Composable
fun rememberHeroItems(tab: String): List<MetaPreview> {
    val addons by Core.addons.addons.collectAsState()
    val source = remember(addons, tab) {
        HomeTabs.catalogs(Core.addons.homeCatalogs().distinctBy { (a, c) -> HomeTabs.rowKey(a, c) }, tab).firstOrNull()
    }
    fun pick(list: List<MetaPreview>, anime: Boolean) =
        (if (anime || tab.isEmpty()) list else list.filter { HomeTabs.accepts(tab, it.type, it.id) }).filter { it.poster != null }.take(8)
    var items by remember(source) {
        mutableStateOf(source?.let { (a, c) -> HomeTabs.cachedRow(a, c)?.let { pick(it, c.type == HomeTabs.ANIME) } }.orEmpty())
    }
    LaunchedEffect(source, HomeRows.refreshTick) {
        val (a, c) = source ?: return@LaunchedEffect
        runCatching { HomeTabs.loadRow(a, c) }.getOrNull()?.let { items = pick(it, c.type == HomeTabs.ANIME) }
    }
    return items
}

/**
 * Home's featured banner: big backdrop, logo, a line of facts, and Details / Library buttons.
 * Swipe between titles; it moves on by itself every 8 s unless you're touching it.
 */
@Composable
fun HomeHero(items: List<MetaPreview>, onOpen: (type: String, id: String) -> Unit, modifier: Modifier = Modifier) {
    if (items.isEmpty()) { Box(modifier.fillMaxWidth().height(HERO_HEIGHT)); return }
    val pager = rememberPagerState { items.size }
    LaunchedEffect(items, pager.isScrollInProgress, Appearance.reduceMotion) {
        // Reduce motion: no sliding by itself (swipe to move on).
        if (pager.isScrollInProgress || Appearance.reduceMotion) return@LaunchedEffect
        while (true) {
            delay(8_000)
            pager.animateScrollToPage((pager.currentPage + 1) % items.size)
        }
    }
    // The showing title's own colour (Colour from the artwork), easing from one title to the next.
    val tint = TitleTint.remember(items.getOrNull(pager.currentPage)?.poster)
    val accent by androidx.compose.animation.animateColorAsState(tint ?: AppAccent, androidx.compose.animation.core.tween(600), label = "heroTint")
    PageAccent(accent) {
    Box(modifier.fillMaxWidth().height(HERO_HEIGHT)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { items[it].type + items[it].id }) { page ->
            HeroPage(items[page], onOpen)
        }
        // Page dots: the current one is a longer amber bar that follows the swipe, stretching from one
        // dot to the next as the page moves (not jumping once it lands).
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val position = pager.currentPage + pager.currentPageOffsetFraction
            items.indices.forEach { i ->
                val near = (1f - kotlin.math.abs(position - i)).coerceIn(0f, 1f)
                val eased = androidx.compose.animation.core.FastOutSlowInEasing.transform(near)
                Box(
                    Modifier.height(6.dp).width(androidx.compose.ui.unit.lerp(6.dp, 20.dp, eased))
                        .clip(CircleShape).background(androidx.compose.ui.graphics.lerp(Color(0x55FFFFFF), Accent, eased)),
                )
            }
        }
    }
    }
}

private val HERO_HEIGHT = 440.dp

@Composable
private fun HeroPage(p: MetaPreview, onOpen: (type: String, id: String) -> Unit) {
    // Non-IMDb titles (anime catalogs etc.) need their details for a backdrop.
    var detail by remember(p.id) { mutableStateOf(MetaCache.get(p.type, p.id)) }
    LaunchedEffect(p.id) {
        if (detail == null && Artwork.backdrop(p.id) == null) detail = runCatching { MetaCache.load(p.type, p.id) }.getOrNull()
    }
    val inLib by Core.library.items.collectDerived(p.id) { list -> list.any { it.id == p.id } }
    val backdrop = detail?.background ?: Artwork.backdrop(p.id) ?: p.poster
    val logo = detail?.logo ?: Artwork.logo(p.id)
    var logoFailed by remember(p.id) { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().clickable { onOpen(p.type, p.id) }) {
        AsyncImage(backdrop, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Surface1))
        // Fade into the page at the bottom, and darken the left a little behind the text.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Bg, 0.12f to Bg.copy(alpha = 0.4f), 0.4f to Color.Transparent, 0.75f to Bg.copy(alpha = 0.67f), 1f to Bg)))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            if (logo != null && !logoFailed) {
                AsyncImage(
                    logo, p.name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
                    onError = { logoFailed = true },
                    modifier = Modifier.height(84.dp).widthIn(max = 280.dp),
                )
            } else {
                Text(p.name, fontSize = 30.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 34.sp)
            }
            Spacer(Modifier.height(10.dp))
            val facts = listOfNotNull(
                p.imdbRating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" },
                p.releaseInfo,
                when (p.type) { "movie" -> "Movie"; "series" -> "Series"; else -> null },
                detail?.genres?.take(2)?.joinToString(", ")?.takeIf { it.isNotBlank() },
            )
            Text(facts.joinToString("  ·  "), color = Color(0xFFDDE0E6).orWhiteInContrast, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(14.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { onOpen(p.type, p.id) },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                ) { Icon(Icons.Outlined.Info, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Details", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(
                    onClick = {
                        if (inLib) LibraryUndo.remove(p.id)
                        else Core.library.add(LibraryItem(p.id, p.type, p.name, p.poster, System.currentTimeMillis()))
                    },
                    shape = RoundedCornerShape(50),
                ) {
                    Icon(if (inLib) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (inLib) "In library" else "My library", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

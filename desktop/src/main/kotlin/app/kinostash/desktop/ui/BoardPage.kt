package app.kinostash.desktop.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Addon
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.CatalogDef
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.Surface2
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

@Composable
fun posterOf(m: MetaPreview): PosterData {
    val downloads by OfflineDownloads.store.items.collectAsState()
    return PosterData(
        m.type, m.id, m.name, m.poster, m.releaseInfo, m.imdbRating,
        downloaded = downloads.any { it.metaId == m.id && it.status == DownloadStatus.COMPLETED },
        watched = m.type == "movie" && Core.history.isWatched(m.id),
    )
}

/** Home: a featured banner, continue watching and every addon catalog as a row. */
@Composable
fun BoardPage(nav: DesktopNav) {
    val addons by Core.addons.addons.collectAsState()
    val history by Core.history.entries.collectAsState()
    val catalogs = remember(addons) { Core.addons.homeCatalogs().distinctBy { (a, c) -> "${a.transportUrl}|${c.type}|${c.id}" } }
    val continueWatching = remember(history) { Core.history.continueWatching() }
    var featured by remember { mutableStateOf<List<MetaPreview>>(emptyList()) }
    LaunchedEffect(catalogs) {
        val (a, c) = catalogs.firstOrNull() ?: return@LaunchedEffect
        featured = runCatching { AddonClient.catalog(a, c).take(8) }.getOrDefault(emptyList())
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        // Always present (a placeholder until it loads) so the list doesn't start scrolled past it.
        item(key = "hero") { if (featured.isNotEmpty()) Hero(featured, nav) else Box(Modifier.fillMaxWidth().height(440.dp)) }
        if (continueWatching.isNotEmpty()) item {
            ScrollRow("Continue watching") {
                items(continueWatching, key = { it.metaId }) { e ->
                    DesktopPoster(PosterData(e.type, e.metaId, e.name, e.poster, e.label, progress = e.progress)) { nav.openTitle(e.type, e.metaId) }
                }
            }
        }
        if (catalogs.isEmpty()) item { Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
        items(catalogs, key = { (a, c) -> "${a.transportUrl}|${c.type}|${c.id}" }) { (a, c) -> CatalogScrollRow(a, c, nav) }
    }
}

@Composable
private fun CatalogScrollRow(addon: Addon, catalog: CatalogDef, nav: DesktopNav) {
    var items by remember { mutableStateOf<List<MetaPreview>?>(null) }
    LaunchedEffect(addon.transportUrl, catalog.id, catalog.type) {
        items = runCatching { AddonClient.catalog(addon, catalog).distinctBy { it.type + it.id } }.getOrDefault(emptyList())
    }
    val list = items
    if (list != null && list.isEmpty()) return
    ScrollRow(
        "${catalog.name} · ${catalog.type.replaceFirstChar { it.uppercase() }}",
        action = { TextButton(onClick = { nav.open(Page(Page.Kind.DISCOVER, type = catalog.type, id = addon.transportUrl + "|" + catalog.type + "|" + catalog.id)) }) { Text("See all", color = Accent) } },
    ) {
        if (list == null) items(8) { Box(Modifier.width(150.dp).height(225.dp).clip(RoundedCornerShape(10.dp)).background(Surface2)) }
        else items(list, key = { it.type + it.id }) { m -> DesktopPoster(posterOf(m)) { nav.openTitle(m.type, m.id) } }
    }
}

/** Big featured banner that cycles through the first catalog's top titles. */
@Composable
private fun Hero(items: List<MetaPreview>, nav: DesktopNav) {
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(items) { while (true) { delay(9_000); index = (index + 1) % items.size } }
    val preview = items[index]
    var detail by remember(preview.id) { mutableStateOf(MetaCache.get(preview.type, preview.id)) }
    LaunchedEffect(preview.id) { if (detail == null) detail = Core.addons.meta(preview.type, preview.id)?.also { MetaCache.put(it) } }
    val library by Core.library.items.collectAsState()
    val inLib = library.any { it.id == preview.id }

    Box(Modifier.fillMaxWidth().height(440.dp)) {
        Crossfade(detail?.background ?: preview.poster) { img ->
            AsyncImage(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().background(SideScrim))
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent, Color(0xFF0E0F13)))))
        Column(Modifier.align(Alignment.CenterStart).padding(start = 40.dp).widthIn(max = 560.dp)) {
            val d = detail
            if (d?.logo != null) AsyncImage(d.logo, d.name, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, modifier = Modifier.height(110.dp).widthIn(max = 420.dp))
            else Text(preview.name, fontSize = 42.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(12.dp))
            Text(
                listOfNotNull(d?.releaseInfo ?: preview.releaseInfo, d?.runtime, preview.imdbRating?.let { "★ $it IMDb" }, d?.genres?.take(3)?.joinToString(", ")).joinToString("  ·  "),
                color = Color(0xFFDDE0E6), fontSize = 14.sp,
            )
            Spacer(Modifier.height(10.dp))
            d?.description?.let { Text(it, color = Color(0xFFC4C8D0), fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { nav.openTitle(preview.type, preview.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) {
                    Icon(Icons.Outlined.Info, null); Spacer(Modifier.width(6.dp)); Text("Details & watch", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(onClick = {
                    if (inLib) Core.library.remove(preview.id) else Core.library.add(LibraryItem(preview.id, preview.type, preview.name, preview.poster, System.currentTimeMillis()))
                }) {
                    Icon(if (inLib) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd, null, tint = Color.White); Spacer(Modifier.width(6.dp))
                    Text(if (inLib) "In library" else "Add to library", color = Color.White)
                }
            }
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(end = 40.dp, bottom = 28.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items.indices.forEach { i ->
                Box(Modifier.size(if (i == index) 22.dp else 8.dp, 8.dp).clip(CircleShape).background(if (i == index) Accent else Color(0x66FFFFFF)).clickable { index = i })
            }
        }
    }
}

/** Search results: one row per catalog that supports search. */
@Composable
fun SearchPage(nav: DesktopNav, query: String) {
    var results by remember(query) { mutableStateOf<List<app.kinostash.android.data.AddonRepository.SearchSection>?>(null) }
    LaunchedEffect(query) { results = runCatching { Core.addons.search(query) }.getOrDefault(emptyList()) }
    val r = results
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { PageTitle("Results for “$query”") }
        when {
            r == null -> item { Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
            r.isEmpty() -> item { Text("Nothing found.", color = Muted, modifier = Modifier.padding(32.dp)) }
            else -> items(r, key = { it.key }) { s ->
                ScrollRow(s.title) { items(s.items, key = { it.type + it.id }) { m -> DesktopPoster(posterOf(m)) { nav.openTitle(m.type, m.id) } } }
            }
        }
    }
}


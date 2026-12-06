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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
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
import app.kinostash.android.ui.HomeTabs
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

/** Home: a featured banner, genre chips, new episodes, continue watching and catalog rows for the selected tab. */
@Composable
fun BoardPage(nav: DesktopNav) {
    val addons by Core.addons.addons.collectAsState()
    val history by Core.history.entries.collectAsState()
    val releases by Core.upcoming.releases.collectAsState()
    val tab = HomeTabs.current
    val allCatalogs = remember(addons) { Core.addons.homeCatalogs().distinctBy { (a, c) -> HomeTabs.rowKey(a, c) } }
    val catalogs = remember(allCatalogs, tab) { HomeTabs.catalogs(allCatalogs, tab) }
    val continueWatching = remember(history, tab) { HomeTabs.continueWatching(Core.history.continueWatching(), tab) }
    val newEpisodes = remember(releases, history) { HomeTabs.newEpisodes(releases) }
    val genreSource = remember(addons, tab) { HomeTabs.genreCatalog(addons, tab) }
    // Each tab keeps its own scroll position.
    val listStates = HomeTabs.TABS.associate { (t, _) -> t to rememberLazyListState() }
    var featured by remember(tab) { mutableStateOf(catalogs.firstOrNull()?.let { (a, c) -> HomeTabs.cachedRow(a, c)?.take(8) }.orEmpty()) }
    LaunchedEffect(catalogs) {
        val (a, c) = catalogs.firstOrNull() ?: return@LaunchedEffect
        featured = HomeTabs.loadRow(a, c).take(8)
    }
    LaunchedEffect(tab) { if (tab == "series") runCatching { Core.upcoming.refresh() } }

    LazyColumn(Modifier.fillMaxSize(), state = listStates.getValue(tab), contentPadding = PaddingValues(bottom = 32.dp)) {
        // Always present (a placeholder until it loads) so the list doesn't start scrolled past it.
        item(key = "hero-$tab") {
            androidx.compose.runtime.key(tab) { if (featured.isNotEmpty()) Hero(featured, nav) else Box(Modifier.fillMaxWidth().height(440.dp)) }
        }
        genreSource?.let { (a, c) ->
            item(key = "genres-$tab") {
                LazyRow(Modifier.padding(top = 6.dp, bottom = 4.dp), contentPadding = PaddingValues(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(c.genres, key = { it }) { g ->
                        Pill(g, false) { nav.open(Page(Page.Kind.DISCOVER, type = tab, id = HomeTabs.rowKey(a, c), query = g)) }
                    }
                }
            }
        }
        if (tab == "series" && newEpisodes.isNotEmpty()) item(key = "new") {
            ScrollRow("New episodes") {
                items(newEpisodes, key = { it.videoId }) { r ->
                    DesktopPoster(PosterData("series", r.metaId, r.showName, r.poster, HomeTabs.episodeLabel(r))) { nav.openTitle("series", r.metaId) }
                }
            }
        }
        if (continueWatching.isNotEmpty()) item(key = "cw") {
            ScrollRow("Continue watching") {
                items(continueWatching, key = { it.metaId }) { e ->
                    DesktopPoster(PosterData(e.type, e.metaId, e.name, e.poster, e.label, progress = e.progress)) { nav.openTitle(e.type, e.metaId) }
                }
            }
        }
        when {
            allCatalogs.isEmpty() -> item { Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
            catalogs.isEmpty() -> item {
                Text(
                    "None of your addons has ${HomeTabs.TABS.first { it.first == tab }.second.lowercase()} catalogs.",
                    color = Muted, modifier = Modifier.padding(32.dp),
                )
            }
            else -> items(catalogs, key = { (a, c) -> HomeTabs.rowKey(a, c) }) { (a, c) -> CatalogScrollRow(a, c, HomeTabs.catalogTitle(c, tab), nav) }
        }
    }
}

/** All / Movies / Series, shown in the top bar while Home is open. */
@Composable
fun HomeTabBar() {
    Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
        HomeTabs.TABS.forEach { (t, label) ->
            val selected = HomeTabs.current == t
            Column(
                Modifier.clip(RoundedCornerShape(6.dp)).clickable { HomeTabs.current = t }.padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(label, fontSize = 16.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = if (selected) Color.White else Muted)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(22.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) Accent else Color.Transparent))
            }
        }
    }
}

@Composable
private fun CatalogScrollRow(addon: Addon, catalog: CatalogDef, title: String, nav: DesktopNav) {
    var items by remember { mutableStateOf(HomeTabs.cachedRow(addon, catalog)) }
    LaunchedEffect(addon.transportUrl, catalog.id, catalog.type) { items = HomeTabs.loadRow(addon, catalog) }
    val list = items
    if (list != null && list.isEmpty()) return
    ScrollRow(
        title,
        action = { TextButton(onClick = { nav.open(Page(Page.Kind.DISCOVER, type = catalog.type, id = HomeTabs.rowKey(addon, catalog))) }) { Text("See all", color = Accent) } },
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

/** Search results: one row per catalog that supports search, optionally only movies or series. */
@Composable
fun SearchPage(nav: DesktopNav, query: String, initialType: String = "") {
    var type by remember(query) { mutableStateOf(initialType) }
    var results by remember(query, type) { mutableStateOf<List<app.kinostash.android.data.AddonRepository.SearchSection>?>(null) }
    LaunchedEffect(query, type) { results = runCatching { Core.addons.search(query, type = type.ifEmpty { null }) }.getOrDefault(emptyList()) }
    val r = results
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { PageTitle("Results for “$query”") }
        item {
            Row(Modifier.padding(start = 32.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeTabs.TABS.forEach { (t, label) -> Pill(label, t == type) { type = t } }
            }
        }
        when {
            r == null -> item { Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
            r.isEmpty() -> item { Text("Nothing found.", color = Muted, modifier = Modifier.padding(32.dp)) }
            else -> items(r, key = { it.key }) { s ->
                ScrollRow(s.title) { items(s.items, key = { it.type + it.id }) { m -> DesktopPoster(posterOf(m)) { nav.openTitle(m.type, m.id) } } }
            }
        }
    }
}

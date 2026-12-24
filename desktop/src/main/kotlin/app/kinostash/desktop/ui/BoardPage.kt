package app.kinostash.desktop.ui

import app.kinostash.android.ui.motionItem
import app.kinostash.android.ui.orWhiteInContrast
import androidx.compose.foundation.layout.FlowRow
import app.kinostash.android.ui.collectDerived
import app.kinostash.android.ui.Surface1
import app.kinostash.android.ui.Images
import app.kinostash.android.ui.Artwork
import androidx.compose.ui.input.pointer.onPointerEvent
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
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.kinostash.android.ui.AnimeCatalogPrompt
import app.kinostash.android.ui.TMDB_NOTICE
import app.kinostash.android.ui.UpcomingMovies
import app.kinostash.android.ui.catalogLink
import app.kinostash.android.ui.rememberUpcoming
import app.kinostash.android.ui.HomeRows
import app.kinostash.android.ui.rememberRowContent
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.Surface2
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

@Composable
fun posterOf(m: MetaPreview): PosterData {
    // Sets that change only when a download finishes or something is watched: posters don't redraw on progress ticks.
    val downloaded by app.kinostash.android.ui.rememberDownloadedMetaIds()
    val watched by Core.history.watchedIds.collectAsState()
    return PosterData(
        m.type, m.id, m.name, m.poster, m.releaseInfo, m.imdbRating,
        downloaded = m.id in downloaded,
        watched = m.type == "movie" && m.id in watched,
    )
}

/** Home: a featured banner, genre chips, new episodes, continue watching and catalog rows for the selected tab. */
@Composable
fun BoardPage(nav: DesktopNav) {
    val addons by Core.addons.addons.collectAsState()
    val tab = HomeTabs.current
    val rows = remember(addons, tab, HomeRows.version) { HomeRows.forTab(addons, tab) }
    val shownRows = app.kinostash.android.ui.rememberShownRows(rows, tab)
    val allCatalogs = remember(addons) { Core.addons.homeCatalogs().distinctBy { (a, c) -> HomeTabs.rowKey(a, c) } }
    val catalogs = remember(allCatalogs, tab) { HomeTabs.catalogs(allCatalogs, tab) }
    val continueWatching by Core.history.entries.collectDerived(tab) { HomeTabs.continueWatching(Core.history.continueWatching(), tab) }
    val together = app.kinostash.android.ui.rememberTogetherRow()
    val genreSource = remember(addons, tab) { HomeTabs.genreCatalog(addons, tab) }
    // Each tab keeps its own scroll position.
    val listStates = HomeTabs.TABS.associate { (t, _) -> t to rememberLazyListState() }
    val upcoming = if (tab == HomeTabs.UPCOMING) rememberUpcoming() else null
    val releases by Core.upcoming.releases.collectAsState()
    val upcomingEpisodes = remember(releases) { UpcomingMovies.libraryEpisodes() }
    var featured by remember(tab) {
        mutableStateOf(
            if (tab == HomeTabs.UPCOMING) UpcomingMovies.cached()?.movies?.take(8).orEmpty()
            else catalogs.firstOrNull()?.let { (a, c) -> HomeTabs.cachedRow(a, c)?.let { featuredOf(it, tab, anime = c.type == HomeTabs.ANIME) } }.orEmpty(),
        )
    }
    LaunchedEffect(tab, catalogs, rows, HomeRows.refreshTick) {
        featured = when {
            tab == HomeTabs.UPCOMING -> UpcomingMovies.load().movies.take(8)
            catalogs.isNotEmpty() -> catalogs.first().let { (a, c) -> featuredOf(HomeTabs.loadRow(a, c), tab, anime = c.type == HomeTabs.ANIME) }
            // Anime tab without an anime catalog: the anime picked out of Cinemeta.
            else -> rows.firstOrNull { it.kind == HomeRows.Kind.ANIME }?.let { r -> HomeRows.load(r).items.map { it.preview() } }.orEmpty().take(8)
        }
    }
    LaunchedEffect(Unit) { runCatching { Core.upcoming.refresh() } } // for "New episodes"
    LaunchedEffect(Unit) { runCatching { app.kinostash.android.data.AnimeIds.ensure() } } // for the Anime tab

    // Without an addon that has catalogs there's nothing to feature either.
    val nothing = tab != HomeTabs.UPCOMING && addons.none { it.catalogs.isNotEmpty() }

    val boardList = listStates.getValue(tab)
    app.kinostash.android.ui.FetchRowsAhead(shownRows, tab, boardList)
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = boardList, contentPadding = PaddingValues(bottom = 32.dp)) {
        item(key = "offline") { app.kinostash.android.ui.OfflineBanner(onOpenDownloads = { nav.go(Page.Kind.DOWNLOADS) }, modifier = Modifier.padding(horizontal = 16.dp)) }
        // Always present (a placeholder until it loads) so the list doesn't start scrolled past it.
        if (!nothing) item(key = "hero-$tab") {
            androidx.compose.runtime.key(tab) { if (featured.isNotEmpty()) Hero(featured, nav) else Box(Modifier.fillMaxWidth().height(440.dp)) }
        }
        genreSource?.let { (a, c) ->
            item(key = "genres-$tab") {
                LazyRow(Modifier.padding(top = 6.dp, bottom = 4.dp), contentPadding = PaddingValues(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(HomeTabs.visibleGenres(c), key = { it }) { g ->
                        Pill(g, false) { nav.open(Page(Page.Kind.DISCOVER, type = c.type, id = catalogLink(HomeTabs.rowKey(a, c), tab.takeIf { it != HomeTabs.ANIME }.orEmpty()), query = g)) }
                    }
                }
            }
        }
        if (together.isNotEmpty() && (tab.isEmpty() || tab == "series" || tab == HomeTabs.ANIME)) item(key = "tw") {
            ScrollRow("Watch together") {
                items(together, key = { it.groupId + it.show.metaId }) { e ->
                    DesktopPoster(PosterData(e.show.metaType, e.show.metaId, e.show.name, e.show.poster, e.subtitle)) { nav.openTitle(e.show.metaType, e.show.metaId) }
                }
            }
        }
        if (continueWatching.isNotEmpty()) item(key = "cw") {
            app.kinostash.android.data.FirstSight()
            ScrollRow("Continue watching") {
                items(continueWatching, key = { it.metaId }) { e ->
                    // Removing one slides the rest over instead of jumping.
                    Box(motionItem()) {
                    DesktopPoster(
                        PosterData(e.type, e.metaId, e.name, e.poster, listOfNotNull(e.label, app.kinostash.android.ui.timeLeft(e)).joinToString(" · "), progress = e.progress),
                        menuExtra = listOf(androidx.compose.foundation.ContextMenuItem("Remove from Continue watching") { app.kinostash.android.ui.ContinueUndo.dismiss(e) }),
                    ) { nav.openTitle(e.type, e.metaId) }
                    }
                }
            }
        }
        if (tab == HomeTabs.ANIME && addons.isNotEmpty() && !HomeTabs.hasAnimeCatalogs(addons)) item(key = "anime-prompt") {
            AnimeCatalogPrompt(Modifier.padding(32.dp, 8.dp).widthIn(max = 760.dp))
        }
        if (nothing) item(key = "no-addons") { app.kinostash.android.ui.NoAddonsNotice(Modifier.padding(top = 60.dp)) }
        when {
            addons.isEmpty() && nothing -> {}
            tab == HomeTabs.UPCOMING -> {
                if (upcomingEpisodes.isNotEmpty()) item(key = "up-lib") {
                    ScrollRow("Coming up in your library") {
                        items(upcomingEpisodes, key = { it.id }) { e -> DesktopPoster(PosterData(e.type, e.id, e.name, e.poster, e.subtitle)) { nav.openTitle(e.type, e.id) } }
                    }
                }
                val r = upcoming
                when {
                    r == null -> item { Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
                    r.movies.isEmpty() -> item { Text("No upcoming movies found.", color = Muted, modifier = Modifier.padding(32.dp)) }
                    else -> {
                        items(UpcomingMovies.byMonth(r.movies), key = { "up-" + it.first }) { (month, list) ->
                            ScrollRow(month) { items(list, key = { it.id }) { m -> DesktopPoster(posterOf(m)) { nav.openTitle(m.type, m.id) } } }
                        }
                        if (r.fromTmdb) item(key = "tmdb") { Text(TMDB_NOTICE, color = Muted, fontSize = 11.sp, modifier = Modifier.padding(32.dp, 16.dp)) }
                    }
                }
            }
            rows.isEmpty() -> item { Text("No rows here. Switch some on in Settings → Home rows.", color = Muted, modifier = Modifier.padding(32.dp)) }
            else -> items(shownRows, key = { it.key }) { row -> HomeRowView(row, tab, nav) }
        }
    }
    BackToTop(boardList)
    }
}

/** The hero's titles from a catalog: on Movies and Series without anime. */
private fun featuredOf(list: List<MetaPreview>, tab: String, anime: Boolean) =
    (if (anime) list else list.filter { HomeTabs.accepts(tab, it.type, it.id) }).take(8)

/** All / Movies / Series / Anime / Upcoming, shown in the top bar while Home is open. */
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
private fun HomeRowView(row: HomeRows.Row, tab: String, nav: DesktopNav) {
    val content = rememberRowContent(row, tab)
    if (content != null && content.items.isEmpty()) { // empty or failed: hide the row, and leave it out from now on
        androidx.compose.runtime.SideEffect { HomeRows.markEmpty(tab, row) }
        return
    }
    if (content != null) androidx.compose.runtime.SideEffect { HomeRows.markFilled(tab, row) }
    ScrollRow(
        content?.title ?: row.title(tab),
        action = if (!row.browsable) null else ({
            TextButton(onClick = {
                nav.open(Page(Page.Kind.DISCOVER, type = row.catalog!!.type, id = catalogLink(HomeTabs.rowKey(row.addon!!, row.catalog), row.seeAllFilter(tab)), query = row.genre.orEmpty()))
            }) { Text("See all", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }),
    ) {
        if (content == null) items(8) { DesktopPosterPlaceholder() }
        else items(content.items, key = { it.type + it.id }) { m -> DesktopPoster(posterOf(m.preview())) { nav.openTitle(m.type, m.id) } }
    }
}

private val HERO = 440.dp

/**
 * Big featured banner that cycles through the first catalog's top titles. Backdrops and logos come
 * straight from Metahub (no wait for details), the next backdrop is fetched ahead, and it stays put
 * while the mouse is over it; arrows on the sides step through by hand.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun Hero(items: List<MetaPreview>, nav: DesktopNav) {
    var index by remember { mutableIntStateOf(0) }
    var hovered by remember { mutableStateOf(false) }
    LaunchedEffect(items, hovered, index) {
        if (hovered) return@LaunchedEffect
        delay(9_000)
        // (Minimized, nobody sees it, and without a window to show them in the pictures of the change would be drawn as fast as the computer can.)
        while (app.kinostash.desktop.DesktopPlayer.mainWindow?.let { it is java.awt.Frame && it.extendedState and java.awt.Frame.ICONIFIED != 0 } == true) delay(1_000)
        index = (index + 1) % items.size
    }
    val preview = items[index.coerceIn(0, items.lastIndex)]
    var detail by remember(preview.id) { mutableStateOf(MetaCache.get(preview.type, preview.id)) }
    LaunchedEffect(preview.id) { if (detail == null) detail = runCatching { MetaCache.load(preview.type, preview.id) }.getOrNull() }
    val inLib by Core.library.items.collectDerived(preview.id) { list -> list.any { it.id == preview.id } }
    fun backdropOf(p: MetaPreview, d: MetaDetail?) = d?.background ?: Artwork.backdrop(p.id) ?: p.poster
    // The next title's backdrop, so moving on shows it at once.
    val height = with(androidx.compose.ui.platform.LocalDensity.current) { HERO.roundToPx() }
    items.getOrNull((index + 1) % items.size)?.let { n -> Images.Preload(backdropOf(n, MetaCache.get(n.type, n.id)), androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width, height) }

    // The showing title's own colour (Colour from the artwork), easing from one title to the next.
    val tint = app.kinostash.android.ui.TitleTint.remember(preview.poster)
    val accent by androidx.compose.animation.animateColorAsState(tint ?: app.kinostash.android.ui.AppAccent, androidx.compose.animation.core.tween(600), label = "heroTint")
    app.kinostash.android.ui.PageAccent(accent) {
    Box(
        Modifier.fillMaxWidth().height(HERO)
            .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Enter) { hovered = true }
            .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Exit) { hovered = false },
    ) {
        Crossfade(backdropOf(preview, detail)) { img ->
            AsyncImage(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Surface1))
        }
        Box(Modifier.fillMaxSize().background(SideScrim))
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent, app.kinostash.android.ui.Bg))))
        Column(Modifier.align(Alignment.CenterStart).padding(start = 56.dp).widthIn(max = 560.dp)) {
            val d = detail
            val logo = d?.logo ?: Artwork.logo(preview.id)
            var logoFailed by remember(preview.id) { mutableStateOf(false) }
            if (logo != null && !logoFailed) AsyncImage(
                logo, preview.name, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                onError = { logoFailed = true }, modifier = Modifier.height(110.dp).widthIn(max = 420.dp),
            )
            else Text(preview.name, fontSize = 42.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            // Not out yet: say when it is.
            val out = preview.releasedAt?.takeIf { it > System.currentTimeMillis() }?.let { "Out " + UpcomingMovies.longDate(it) }
            Text(
                listOfNotNull(out ?: d?.releaseInfo ?: preview.releaseInfo, d?.runtime, preview.imdbRating?.let { "★ $it IMDb" }, d?.genres?.take(3)?.joinToString(", ")).joinToString("  ·  "),
                color = Color(0xFFDDE0E6).orWhiteInContrast, fontSize = 14.sp,
            )
            Spacer(Modifier.height(10.dp))
            // Same height with or without the description, so the buttons don't jump when it arrives.
            Text(d?.description.orEmpty(), color = Color(0xFFC4C8D0).orWhiteInContrast, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 3, minLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(20.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { nav.openTitle(preview.type, preview.id) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205))) {
                    Icon(Icons.Outlined.Info, null); Spacer(Modifier.width(6.dp)); Text("Details & watch", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = {
                    if (inLib) app.kinostash.android.ui.LibraryUndo.remove(preview.id) else Core.library.add(LibraryItem(preview.id, preview.type, preview.name, preview.poster, System.currentTimeMillis()))
                }) {
                    Icon(if (inLib) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd, null, tint = Color.White); Spacer(Modifier.width(6.dp))
                    Text(if (inLib) "In library" else "Add to library", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Step through by hand (shown while the mouse is over the banner).
        if (hovered && items.size > 1) {
            listOf(Alignment.CenterStart to -1, Alignment.CenterEnd to 1).forEach { (align, step) ->
                Box(
                    Modifier.align(align).padding(horizontal = 10.dp).size(40.dp).clip(CircleShape).background(Color(0x66000000))
                        .clickable { index = (index + step + items.size) % items.size },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (step < 0) Icons.Outlined.ChevronLeft else Icons.Outlined.ChevronRight,
                        if (step < 0) "Previous" else "Next", tint = Color.White,
                    )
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
}

/** Search results: one row per catalog that supports search, optionally only movies or series. */
@Composable
fun SearchPage(nav: DesktopNav, query: String, initialType: String = "") {
    var type by rememberSaveable(query) { mutableStateOf(initialType) } // (still so when you come back from a title)
    // A link opens its title in place of this page, or becomes a search for the name it has.
    val here = Page(Page.Kind.SEARCH, type = initialType, query = query)
    val link = app.kinostash.android.ui.rememberLinkSearch(query) { name -> Core.searches.add(name); nav.replace(here, Page(Page.Kind.SEARCH, query = name)) }
    if (link != null) {
        LaunchedEffect(link.found) {
            val t = link.title ?: return@LaunchedEffect
            if (nav.current == here) Core.searches.addOpened(query, t.name)
            nav.replace(here, Page(Page.Kind.DETAIL, t.type, t.id, video = link.videoId))
            app.kinostash.android.ui.openOwn(link.found)
        }
        Column(Modifier.fillMaxSize()) {
            if (link.none == null) {
                PageTitle("Finding the title…")
                SearchTopCard(null, inLibrary = false) {}
                app.kinostash.android.ui.AskingNote(Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
            } else Box(Modifier.padding(top = 40.dp)) { app.kinostash.android.ui.LinkNotice(link, onDone = { nav.back() }) }
        }
        return
    }
    // Cached results show at once; otherwise sections appear as each catalog answers.
    val search = app.kinostash.android.ui.rememberSearch(query, type.ifEmpty { null })
    val r = search.results
    val failed = search.failed
    val online by app.kinostash.android.data.Connectivity.online.collectAsState()
    val library by Core.library.items.collectAsState()
    val mine = remember(query, type, library) {
        app.kinostash.android.data.SearchTop.libraryMatches(query, library) { HomeTabs.accepts(type, it.type, it.id) }
    }
    val top = app.kinostash.android.ui.rememberTopResult(query, r, search.searching, type.ifEmpty { null })
    val list = rememberLazyListState()
    app.kinostash.android.ui.KeepPlace(list, above = 2 + listOf(top.title != null || top.pending, mine.isNotEmpty()).count { it })
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 32.dp)) {
        // The title and the tabs keep their place, so what comes in under them is always in view.
        item(key = "title") { PageTitle("Results for “$query”") }
        item(key = "tabs") {
            Row(Modifier.padding(start = 32.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeTabs.TABS.filter { it.first != HomeTabs.UPCOMING }.forEach { (t, label) -> Pill(label, t == type) { type = t } }
            }
        }
        if (top.title != null || top.pending) item(key = "top") {
            val m = top.title
            SearchTopCard(m, inLibrary = m != null && library.any { it.id == m.id }) { if (m != null) nav.openTitle(m.type, m.id) }
        }
        if (mine.isNotEmpty()) item(key = "mine") {
            ScrollRow("In your library") {
                items(mine, key = { it.id }) { li ->
                    DesktopPoster(posterOf(MetaPreview(li.id, li.type, li.name, li.poster, if (li.type == "movie") "Movie" else "Series"))) { nav.openTitle(li.type, li.id) }
                }
            }
        }
        when {
            r.isEmpty() && search.searching -> item(key = "wait") { Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
            r.isEmpty() -> item(key = "none") {
                val (head, body) = app.kinostash.android.ui.StreamsNotice.nothingFound(query, failed, online, Core.addons.canSearch(type.ifEmpty { null }))
                // Found under another tab, perhaps: this one only searches movies, series or anime.
                val elsewhere = type.isNotEmpty() && failed.isEmpty() && online
                app.kinostash.android.ui.EmptyState(if (failed.isEmpty() && online) Icons.Outlined.SearchOff else Icons.Outlined.CloudOff, head, body, action = {
                    if (elsewhere) OutlinedButton(onClick = { type = "" }) { Text("Search everything", color = Accent) }
                    else if (failed.isNotEmpty()) OutlinedButton(onClick = search.again) { Text("Try again", color = Accent) }
                })
            }
            else -> {
                items(r, key = { it.key }) { s ->
                    ScrollRow(s.title) { items(s.items, key = { it.type + it.id }) { m -> DesktopPoster(posterOf(m)) { nav.openTitle(m.type, m.id) } } }
                }
                app.kinostash.android.ui.StreamsNotice.someMissing(failed)?.let { note ->
                    item(key = "missing") {
                        Row(Modifier.padding(horizontal = 32.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(note, fontSize = 13.sp, color = Muted)
                            TextButton(onClick = search.again) { Text("Try again", color = Accent, maxLines = 1) }
                        }
                    }
                }
            }
        }
    }
    // (Not a row of the list: it comes and goes, and your place in the list stays.)
    if (search.searching && r.isNotEmpty()) androidx.compose.material3.LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp), color = Accent, trackColor = Color.Transparent)
    }
}

/** The title the search most likely meant, with Open and Library buttons. Its frame alone while [m] is being worked out. */
@Composable
private fun SearchTopCard(m: MetaPreview?, inLibrary: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 32.dp, vertical = 8.dp).widthIn(max = 720.dp).fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(Surface1).clickable(enabled = m != null, onClick = onOpen).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(96.dp).height(144.dp).clip(RoundedCornerShape(8.dp)).background(Surface2)) {
            if (m != null) AsyncImage(m.poster, m.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (m != null) Column(Modifier.weight(1f).padding(start = 18.dp)) {
            Text("TOP RESULT", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Accent)
            Text(m.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            val facts = listOfNotNull(
                m.releaseInfo?.takeIf { it.isNotBlank() },
                if (m.anime) "Anime" else if (m.type == "movie") "Movie" else "Series",
                m.imdbRating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" },
            )
            Text(facts.joinToString(" · "), fontSize = 14.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
            FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onOpen, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1C1300))) { Text("Open", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(onClick = {
                    if (inLibrary) app.kinostash.android.ui.LibraryUndo.remove(m.id)
                    else Core.library.add(LibraryItem(m.id, m.type, m.name, m.poster, System.currentTimeMillis()))
                }) {
                    Icon(if (inLibrary) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd, null, Modifier.size(18.dp))
                    Text(if (inLibrary) "In library" else "Add to library", Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

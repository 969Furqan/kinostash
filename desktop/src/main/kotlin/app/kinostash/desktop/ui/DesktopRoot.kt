package app.kinostash.desktop.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.outlined.History
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.foundation.layout.offset
import app.kinostash.android.Core
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.AccentDim
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.PlatformBackHandler
import app.kinostash.android.ui.Surface1
import app.kinostash.android.ui.Surface2
import app.kinostash.android.update.UpdateState
import app.kinostash.desktop.DesktopDownloader

/** A page in the desktop app. */
data class Page(val kind: Kind, val type: String = "", val id: String = "", val query: String = "", /** The episode to start at, of a title. */ val video: String? = null) {
    enum class Kind { HOME, DISCOVER, LIBRARY, CALENDAR, DOWNLOADS, GROUPS, ADDONS, SETTINGS, DETAIL, SEARCH }
}

/** Navigation: the section chosen in the sidebar plus pages opened on top of it (back = pop). */
class DesktopNav {
    var stack by mutableStateOf(listOf(Page(startPage())))
        private set
    val current get() = stack.last()
    val section get() = stack.first().kind

    fun go(section: Page.Kind) { stack = listOf(Page(section)) }
    fun open(p: Page) { stack = if (current.kind == Page.Kind.SEARCH && p.kind == Page.Kind.SEARCH) stack.dropLast(1) + p else stack + p }
    fun openTitle(type: String, id: String) = open(Page(Page.Kind.DETAIL, type, id))
    /** [page] turned out to be about [p]: show that instead (unless you've gone elsewhere since). */
    fun replace(page: Page, p: Page) { if (current == page) stack = stack.dropLast(1).let { if (it.lastOrNull() == p) it else it + p } }
    /** Search for [text], or open what it leads to when it's a link. */
    fun search(text: String, type: String = "") {
        val q = text.trim()
        if (q.isEmpty()) return
        Core.searches.add(q)
        open(Page(Page.Kind.SEARCH, type = type, query = q))
    }
    fun back(): Boolean { if (stack.size <= 1) return false; stack = stack.dropLast(1); return true }

    private fun startPage() = when (Core.settings.startPage) {
        "library" -> Page.Kind.LIBRARY
        "downloads" -> Page.Kind.DOWNLOADS
        else -> Page.Kind.HOME
    }
}

/** Window-wide shortcuts reach the navigation and the search box through this. */
object DesktopShortcuts {
    var nav: DesktopNav? = null
    val search = androidx.compose.ui.focus.FocusRequester()
    /** Ctrl+1… in sidebar order, then Ctrl+8 for Settings. */
    val sections: List<Page.Kind> get() = NAV.map { it.kind } + Page.Kind.SETTINGS
    fun focusSearch() { runCatching { search.requestFocus() } }
    fun goTo(index: Int) { sections.getOrNull(index)?.let { nav?.go(it) } }
    /** Ctrl+V outside a text box: the title of the copied link. (Only links: nothing else you copied is anyone's business.) */
    fun openCopied(copied: String? = copiedText()): Boolean {
        val nav = nav ?: return false
        if (copied == null || !app.kinostash.android.data.TitleLinks.isLink(copied)) return false
        nav.search(copied)
        return true
    }
    private fun copiedText(): String? =
        runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String }.getOrNull()
    /** The app-wide shortcut list (F1 or Ctrl+/). */
    val helpOpen = app.kinostash.android.ui.appState { mutableStateOf(false) }

    /** What the app's own keys do (the player shows its own list with H). */
    fun help(): List<Pair<String, String>> =
        listOf("Ctrl+F  /  Ctrl+K" to "Search", "Ctrl+V" to "Open a copied IMDb, Letterboxd… or magnet link", "Esc" to "Back, or clear the search box") +
            sections.mapIndexed { i, k -> "Ctrl+${i + 1}" to sectionName(k) } +
            listOf("F5  /  Ctrl+R" to "Refresh Home and episode dates", "F1  /  Ctrl+/" to "Show or hide this list", "H  (in the player)" to "Player shortcuts")

    private fun sectionName(k: Page.Kind) = NAV.find { it.kind == k }?.label ?: "Settings"
}

/** The app-wide shortcuts, as a dialog. */
@Composable
fun ShortcutHelpDialog() {
    if (!DesktopShortcuts.helpOpen.value) return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { DesktopShortcuts.helpOpen.value = false },
        title = { Text("Keyboard shortcuts") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DesktopShortcuts.help().forEach { (k, what) ->
                    Row {
                        Text(k, color = Accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.width(170.dp))
                        Text(what, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { DesktopShortcuts.helpOpen.value = false }) { Text("Close", color = Accent) } },
    )
}

private data class NavItem(val kind: Page.Kind, val label: String, val icon: ImageVector)
private val NAV = listOf(
    NavItem(Page.Kind.HOME, "Home", Icons.Outlined.Home),
    NavItem(Page.Kind.DISCOVER, "Discover", Icons.Outlined.Explore),
    NavItem(Page.Kind.LIBRARY, "Library", Icons.Outlined.VideoLibrary),
    NavItem(Page.Kind.CALENDAR, "Calendar", Icons.Outlined.CalendarMonth),
    NavItem(Page.Kind.DOWNLOADS, "Downloads", Icons.Outlined.Download),
    NavItem(Page.Kind.GROUPS, "Groups", Icons.Outlined.Groups),
    NavItem(Page.Kind.ADDONS, "Addons", Icons.Outlined.Extension),
)

/** The desktop app's main frame: sidebar on the left, search bar on top, pages on the right. */
@Composable
fun DesktopRoot() {
    val nav = remember { DesktopNav() }
    DesktopShortcuts.nav = nav
    // Opened without internet: start on your downloads, the part that works offline.
    LaunchedEffect(Unit) {
        if (app.kinostash.android.data.Connectivity.startedOffline &&
            app.kinostash.android.downloads.OfflineDownloads.store.items.value.any { it.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED }
        ) nav.go(Page.Kind.DOWNLOADS)
    }
    app.kinostash.android.ui.MobileDataQuestion()
    val holder = rememberSaveableStateHolder()
    PlatformBackHandler(enabled = nav.stack.size > 1) { nav.back() }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
    Row(Modifier.fillMaxSize().background(Bg)) {
        Sidebar(nav)
        Column(Modifier.weight(1f).fillMaxHeight()) {
            TopBar(nav)
            app.kinostash.android.ui.OnTvBar()
            app.kinostash.android.ui.OfflineBanner(
                onOpenDownloads = if (nav.stack.size == 1 && nav.current.kind == Page.Kind.DOWNLOADS) null else ({ nav.go(Page.Kind.DOWNLOADS) }),
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // Opening a title slides in from the right, back slides from the left, sections fade through.
                androidx.compose.animation.AnimatedContent(
                    targetState = NavKey(nav.stack.first().kind, nav.stack.size, nav.current),
                    transitionSpec = {
                        val from = initialState.page; val to = targetState.page
                        val fromDepth = initialState.depth; val toDepth = targetState.depth
                        when {
                            initialState.section != targetState.section -> app.kinostash.android.ui.Motion.through()
                            toDepth > fromDepth -> app.kinostash.android.ui.Motion.forward()
                            toDepth < fromDepth -> app.kinostash.android.ui.Motion.back()
                            from.kind == to.kind -> app.kinostash.android.ui.Motion.swap() // e.g. a new search
                            else -> app.kinostash.android.ui.Motion.through()
                        }.using(null)
                    },
                    contentKey = { it.key },
                    label = "pages",
                ) { k ->
                    val p = k.page
                    holder.SaveableStateProvider(k.key) {
                        Box(Modifier.fillMaxSize().background(Bg)) {
                            when (p.kind) {
                                Page.Kind.HOME -> BoardPage(nav)
                                Page.Kind.DISCOVER -> DiscoverPage(nav, p)
                                Page.Kind.LIBRARY -> LibraryPage(nav)
                                Page.Kind.CALENDAR -> CalendarPage(nav)
                                Page.Kind.DOWNLOADS -> DownloadsPage()
                                Page.Kind.GROUPS -> app.kinostash.android.ui.GroupsScreen(wide = true)
                                Page.Kind.ADDONS -> AddonsPage()
                                Page.Kind.SETTINGS -> SettingsPage()
                                Page.Kind.DETAIL -> DetailPage(nav, p.type, p.id, p.video)
                                Page.Kind.SEARCH -> SearchPage(nav, p.query, p.type)
                            }
                        }
                    }
                }
                app.kinostash.android.ui.PartyInvites(Modifier.align(Alignment.TopCenter).padding(8.dp).zIndex(10f))
            }
        }
    }
    }
}

/** Where the desktop app is: the sidebar section, how deep, and the page shown. */
private data class NavKey(val section: Page.Kind, val depth: Int, val page: Page) {
    val key get() = "$depth/$page"
}

@Composable
private fun Sidebar(nav: DesktopNav) {
    Column(
        Modifier.fillMaxHeight().width(92.dp).background(Surface1).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Logo
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Accent), contentAlignment = Alignment.Center) {
            Text("K", color = Color(0xFF1A1205), fontSize = 24.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(18.dp))
        val downloading by app.kinostash.android.ui.NavBadges.activeDownloads()
        val downloads by app.kinostash.android.ui.NavBadges.downloadsHint()
        val today = app.kinostash.android.ui.NavBadges.episodesToday()
        val party = app.kinostash.android.ui.NavBadges.partyRunning()
        NAV.forEachIndexed { i, item ->
            val count = when (item.kind) { Page.Kind.DOWNLOADS -> downloading; Page.Kind.CALENDAR -> today; else -> 0 }
            val hint = when (item.kind) {
                Page.Kind.DOWNLOADS -> downloads
                Page.Kind.CALENDAR -> if (today > 0) "$today new today" else null
                Page.Kind.GROUPS -> if (party) "Watch party running" else null
                else -> null
            }
            SideItem(
                item.label, item.icon, nav.section == item.kind,
                badge = item.kind == Page.Kind.GROUPS && party, count = count,
                tooltip = listOfNotNull("${item.label} (Ctrl+${i + 1})", hint).joinToString(" · "),
            ) { nav.go(item.kind) }
        }
        Spacer(Modifier.weight(1f))
        val update by Core.updates.state.collectAsState()
        if (update is UpdateState.Available || update is UpdateState.ReadyToInstall) {
            SideItem("Update", Icons.Outlined.SystemUpdate, false, badge = true) { nav.go(Page.Kind.SETTINGS) }
        }
        SideItem("Settings", Icons.Outlined.Settings, nav.section == Page.Kind.SETTINGS, tooltip = "Settings (Ctrl+8)") { nav.go(Page.Kind.SETTINGS) }
    }
}

@Composable
private fun SideItem(label: String, icon: ImageVector, selected: Boolean, badge: Boolean = false, count: Int = 0, tooltip: String? = null, onClick: () -> Unit) {
    if (tooltip != null) {
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        androidx.compose.foundation.TooltipArea(
            tooltip = {
                Text(tooltip, color = Color.White, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Surface2).padding(horizontal = 8.dp, vertical = 4.dp))
            },
            delayMillis = 500,
            tooltipPlacement = androidx.compose.foundation.TooltipPlacement.ComponentRect(Alignment.CenterEnd, Alignment.CenterEnd, androidx.compose.ui.unit.DpOffset(8.dp, 0.dp)),
        ) { SideItemBody(label, icon, selected, badge, count, onClick) }
    } else SideItemBody(label, icon, selected, badge, count, onClick)
}

@Composable
private fun SideItemBody(label: String, icon: ImageVector, selected: Boolean, badge: Boolean, count: Int, onClick: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Column(
        Modifier.width(76.dp).clip(RoundedCornerShape(14.dp))
            .background(androidx.compose.animation.animateColorAsState(if (selected) AccentDim.copy(alpha = 0.55f) else if (hovered) Surface2 else Color.Transparent, app.kinostash.android.ui.Motion.color(), label = "side").value)
            .hoverable(hover).clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Icon(icon, label, tint = androidx.compose.animation.animateColorAsState(if (selected) Accent else if (badge) Accent else Color(0xFFD6D8DE), app.kinostash.android.ui.Motion.color(), label = "sideIcon").value, modifier = Modifier.size(26.dp))
            if (count > 0) Text(
                if (count > 99) "99+" else "$count", color = Color(0xFF1A1205), fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-6).dp).clip(RoundedCornerShape(8.dp)).background(Accent).padding(horizontal = 5.dp),
            )
            else if (badge) Box(Modifier.align(Alignment.TopEnd).size(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFFF6B6B)))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, color = if (selected) Color.White else Muted, fontWeight = if (selected) FontWeight.SemiBold else null)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun TopBar(nav: DesktopNav) {
    var query by remember(nav.current.query) { mutableStateOf(nav.current.query) }
    var focused by remember { mutableStateOf(false) }
    var overRecent by remember { mutableStateOf(false) }
    val recent by Core.searches.items.collectAsState()
    val downloads by DesktopDownloader.summary.collectAsState()
    Row(Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        if (nav.stack.size > 1) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back (Esc)", tint = Color.White) }
            Spacer(Modifier.width(8.dp))
        }
        val onHome = nav.stack.size == 1 && nav.section == Page.Kind.HOME
        if (onHome) HomeTabBar()
        // Search scope: the Home tab while on Home, the same type when searching again from results.
        val searchType = when (nav.current.kind) {
            Page.Kind.HOME -> app.kinostash.android.ui.HomeTabs.searchType(app.kinostash.android.ui.HomeTabs.current).orEmpty()
            Page.Kind.SEARCH -> nav.current.type
            else -> ""
        }
        Spacer(Modifier.weight(1f))
        // Search
        Row(
            Modifier.widthIn(min = 300.dp, max = 620.dp).fillMaxWidth(0.55f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(Surface2).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, tint = Muted)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                // One line always: in a narrow window the hint is cut short rather than wrapping under the box.
                if (query.isEmpty()) androidx.compose.foundation.layout.BoxWithConstraints { Text(
                    // Too narrow for the full hint: just "Search".
                    app.kinostash.android.ui.HomeTabs.searchHint(searchType).let { h -> if (maxWidth < (h.length * 8.5f).dp) "Search" else h },
                    color = Muted, fontSize = 15.sp,
                    maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                ) }
                BasicTextField(
                    query, { query = it }, singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp), cursorBrush = SolidColor(Accent),
                    modifier = Modifier.fillMaxWidth().focusRequester(DesktopShortcuts.search)
                        .onFocusChanged { focused = it.isFocused; if (it.isFocused) Core.addons.warmSearch() }
                        .onPreviewKeyEvent { e ->
                            // Esc: clear what's typed first, then leave the box (then Esc goes back as usual).
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Escape && query.isNotEmpty()) { query = ""; true } else false
                        }
                        .onEnter { nav.search(query, searchType) },
                )
            }
            if (query.isNotEmpty()) Icon(Icons.Outlined.Clear, "Clear", tint = Muted, modifier = Modifier.size(20.dp).clickable { query = "" })
            else if (!focused) Text("Ctrl+F", color = app.kinostash.android.ui.MutedFaint, fontSize = 11.sp, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp))
            // Recent searches under the empty box while it has focus (the box keeps the keyboard).
            val below = with(androidx.compose.ui.platform.LocalDensity.current) { 50.dp.roundToPx() }
            // Empty box: recent searches; while typing: the recent ones that match.
            val listed = remember(query, recent) { if (query.isBlank()) recent.take(8) else app.kinostash.android.data.SearchTop.recentMatches(query, recent) }
            if ((focused || overRecent) && listed.isNotEmpty()) androidx.compose.ui.window.Popup(
                offset = androidx.compose.ui.unit.IntOffset(0, below),
                onDismissRequest = { overRecent = false },
                properties = androidx.compose.ui.window.PopupProperties(focusable = false),
            ) {
                Column(
                    Modifier.width(420.dp).clip(RoundedCornerShape(12.dp)).background(Surface1)
                        .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Enter) { overRecent = true }
                        .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Exit) { overRecent = false }
                        .padding(vertical = 6.dp),
                ) {
                    Text(if (query.isBlank()) "Recent searches" else "From your searches", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
                    listed.forEach { q ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                overRecent = false; nav.search(q, searchType)
                            }.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.History, null, tint = Muted, modifier = Modifier.size(16.dp))
                            Text(q, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp).weight(1f))
                            Icon(Icons.Outlined.Clear, "Remove", tint = Muted, modifier = Modifier.size(16.dp).clickable { Core.searches.remove(q) })
                        }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        downloads?.let {
            Row(
                Modifier.clip(RoundedCornerShape(16.dp)).background(Surface2).clickable { nav.go(Page.Kind.DOWNLOADS) }.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Download, null, tint = Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(it, fontSize = 12.sp, color = Color.White)
            }
        }
        IconButton(onClick = { DesktopShortcuts.helpOpen.value = true }) {
            Icon(Icons.Outlined.Keyboard, "Keyboard shortcuts (F1)", tint = Muted)
        }
    }
}

/** Run [action] when Enter is pressed in a text field. */
fun Modifier.onEnter(action: () -> Unit): Modifier = this.onPreviewKeyEvent { e ->
    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) { action(); true } else false
}

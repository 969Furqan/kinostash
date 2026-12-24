package app.kinostash.android.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.kinostash.android.Core
import app.kinostash.android.update.UpdateState
import kotlinx.coroutines.launch

/** A search for Home to run, asked for elsewhere: tapped in the Library's history, or sent by another app. "" is an empty box to type in. */
object PendingSearch { var query by appState { mutableStateOf<String?>(null) } }

/** One screen in the navigation stack. Stored as a string so it survives rotation. */
data class Screen(val kind: String, val type: String = "", val id: String = "", val videoId: String = "") {
    fun encode() = listOf(kind, type, id, videoId).joinToString("\u0001")
    companion object {
        const val HOME = "home"; const val LIBRARY = "library"; const val DOWNLOADS = "downloads"; const val SETTINGS = "settings"; const val GROUPS = "groups"
        const val DETAIL = "detail"; const val STREAMS = "streams"; const val CATALOG = "catalog"
        fun decode(s: String) = s.split("\u0001").let { Screen(it[0], it.getOrElse(1) { "" }, it.getOrElse(2) { "" }, it.getOrElse(3) { "" }) }
    }
}

private val TABS = listOf(
    Triple(Screen.HOME, "Home", Icons.Outlined.Home),
    Triple(Screen.LIBRARY, "Library", Icons.Outlined.VideoLibrary),
    Triple(Screen.DOWNLOADS, "Downloads", Icons.Outlined.Download),
    Triple(Screen.GROUPS, "Groups", Icons.Outlined.Groups),
    Triple(Screen.SETTINGS, "Settings", Icons.Outlined.Settings),
)

/**
 * The app's main frame: bottom tabs, each with its own stack of screens (title details, streams).
 * Shared by Android and desktop. Signals > 0 switch to that tab (from notifications etc.).
 */
@Composable
fun Root(openDownloadsSignal: Int = 0, openLibrarySignal: Int = 0, openSettingsSignal: Int = 0) {
    val start = when (Core.settings.startPage) { "library" -> Screen.LIBRARY; "downloads" -> Screen.DOWNLOADS; else -> Screen.HOME }
    var tab by rememberSaveable { mutableStateOf(start) }
    // Per tab: its stack below the tab's own screen, encoded.
    var stacks by rememberSaveable { mutableStateOf(mapOf<String, List<String>>()) }
    val stack = stacks[tab].orEmpty().map(Screen::decode)
    val current = stack.lastOrNull() ?: Screen(tab)
    val holder = rememberSaveableStateHolder()

    fun push(s: Screen) { stacks = stacks + (tab to (stacks[tab].orEmpty() + s.encode())) }
    fun pop() { stacks = stacks + (tab to stacks[tab].orEmpty().dropLast(1)) }
    fun selectTab(t: String) { if (t == tab) stacks = stacks - t else tab = t }

    LaunchedEffect(openSettingsSignal) { if (openSettingsSignal > 0) tab = Screen.SETTINGS }
    LaunchedEffect(openDownloadsSignal) { if (openDownloadsSignal > 0) tab = Screen.DOWNLOADS }
    LaunchedEffect(openLibrarySignal) { if (openLibrarySignal > 0) tab = Screen.LIBRARY }
    // Opened without internet: start on your downloads, the part that works offline.
    var offlineStartDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!offlineStartDone && app.kinostash.android.data.Connectivity.startedOffline &&
            app.kinostash.android.downloads.OfflineDownloads.store.items.value.any { it.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED }
        ) tab = Screen.DOWNLOADS
        offlineStartDone = true
    }
    PlatformBackHandler(enabled = stack.isNotEmpty() || tab != start) { if (stack.isNotEmpty()) pop() else tab = start }
    fun search(q: String) { PendingSearch.query = q; stacks = stacks - Screen.HOME; tab = Screen.HOME }
    fun openAt(type: String, id: String, videoId: String?) {
        val page = Screen(Screen.DETAIL, type, id)
        if (current != page) push(page) // (the same link shared twice)
        if (videoId != null) push(Screen(Screen.STREAMS, type, id, videoId))
    }
    IncomingHost(onTitle = { openAt(it.item.type, it.item.id, it.videoId) }, onWords = ::search)

    Scaffold(
        containerColor = Bg,
        snackbarHost = { UndoHost(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) },
        bottomBar = {
            // Slides down out of the way when a title opens, and back up when you return.
            androidx.compose.animation.AnimatedVisibility(
                visible = stack.isEmpty(),
                enter = Motion.barIn(), exit = Motion.barOut(), label = "tabs",
            ) {
            NavigationBar(containerColor = Surface1) {
                val downloading by NavBadges.activeDownloads()
                val party = NavBadges.partyRunning()
                TABS.forEach { (t, label, icon) ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { selectTab(t) },
                        icon = {
                            androidx.compose.material3.BadgedBox(badge = {
                                when {
                                    t == Screen.DOWNLOADS && downloading > 0 -> androidx.compose.material3.Badge(containerColor = Accent, contentColor = androidx.compose.ui.graphics.Color(0xFF1A1205)) { Text(if (downloading > 99) "99+" else "$downloading") }
                                    t == Screen.GROUPS && party -> androidx.compose.material3.Badge(containerColor = androidx.compose.ui.graphics.Color(0xFFFF6B6B))
                                }
                            }) { Icon(icon, null) }
                        }, label = { Text(label, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = AccentDim),
                    )
                }
            }
            }
        },
    ) { pad ->
        androidx.compose.foundation.layout.Column(Modifier.padding(pad)) {
        OnTvBar()
        OfflineBanner(onOpenDownloads = if (tab == Screen.DOWNLOADS && stack.isEmpty()) null else ({ stacks = stacks - Screen.DOWNLOADS; tab = Screen.DOWNLOADS }))
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
            // Deeper pages slide in from the right, back slides from the left, tabs fade through.
            androidx.compose.animation.AnimatedContent(
                targetState = NavKey(tab, stack.size, current),
                transitionSpec = {
                    when {
                        initialState.tab != targetState.tab -> Motion.through()
                        targetState.depth > initialState.depth -> Motion.forward()
                        targetState.depth < initialState.depth -> Motion.back()
                        else -> Motion.through()
                    }.using(null)
                },
                contentKey = { it.key },
                label = "pages",
            ) { k ->
                val shown = k.screen
                holder.SaveableStateProvider(k.key) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Bg)) {
                        when (shown.kind) {
                            Screen.HOME -> HomeScreen(
                                onLinked = { openAt(it.item.type, it.item.id, it.videoId) },
                                onOpen = { t, id -> push(Screen(Screen.DETAIL, t, id)) },
                                onCatalog = { key, g -> push(Screen(Screen.CATALOG, key, g.orEmpty())) },
                                onOpenDownloads = { tab = Screen.DOWNLOADS },
                            )
                            Screen.CATALOG -> CatalogScreen(shown.type, shown.id.ifEmpty { null }, onBack = { pop() }, onOpen = { t, id -> push(Screen(Screen.DETAIL, t, id)) })
                            Screen.LIBRARY -> LibraryScreen(
                                onOpen = { t, id -> push(Screen(Screen.DETAIL, t, id)) },
                                onSearch = ::search,
                            )
                            Screen.DOWNLOADS -> DownloadsScreen()
                            Screen.SETTINGS -> SettingsScreen()
                            Screen.GROUPS -> GroupsScreen()
                            Screen.DETAIL -> DetailScreen(
                                type = shown.type, id = shown.id, onBack = { pop() },
                                onPickVideo = { videoId -> push(Screen(Screen.STREAMS, shown.type, shown.id, videoId)) },
                            )
                            Screen.STREAMS -> StreamsScreen(
                                type = shown.type, metaId = shown.id, videoId = shown.videoId,
                                onBack = { pop() }, onOpenDownloads = { tab = Screen.DOWNLOADS },
                            )
                        }
                    }
                }
            }
            PartyInvites(Modifier.align(androidx.compose.ui.Alignment.TopCenter).padding(8.dp).zIndexTop())
        }
        }
    }
}

/** Where the phone app is: which tab, how deep in its stack, and the screen shown. */
private data class NavKey(val tab: String, val depth: Int, val screen: Screen) {
    val key get() = "$tab/$depth/${screen.encode()}"
}

/** "Update available" prompt from the automatic check. [later]: a film is on in this window, and whatever comes up by itself waits until it's closed. */
@Composable
fun UpdatePrompt(later: Boolean = false) {
    Welcome(later = later) // first run on a new device: a few choices, or restore a backup
    WhatsNew(later) // after an update: what changed
    val scope = rememberCoroutineScope()
    val update by Core.updates.state.collectAsState()
    var dismissed by remember { mutableStateOf<String?>(null) }
    val rel = when (val u = update) {
        is UpdateState.Available -> u.release
        is UpdateState.ReadyToInstall -> u.release
        else -> null
    } ?: return
    if (rel.version == dismissed || later) return
    val ready = update as? UpdateState.ReadyToInstall
    AlertDialog(
        onDismissRequest = { dismissed = rel.version },
        title = { Text("Update available: ${rel.version}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ready?.note?.let { Text(it, color = Accent, modifier = Modifier.padding(bottom = 10.dp)) }
                ReleaseNotes.Body(ReleaseNotes.clean(rel.notes).ifBlank { "A new version of Kinostash is ready." }.take(2000))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                dismissed = rel.version
                scope.launch { if (ready != null) Core.updates.installPrepared(ready) else Core.updates.downloadAndInstall(rel) }
            }) { Text(if (ready != null) "Install" else "Update", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        dismissButton = { TextButton(onClick = { dismissed = rel.version }) { Text("Later", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** Shown once after a crash, with the report to share. */
@Composable
fun CrashDialog(report: String?) {
    var text by remember { mutableStateOf(report) }
    val t = text ?: return
    AlertDialog(
        onDismissRequest = { text = null },
        title = { Text("Kinostash crashed last time") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Please share this report so it can be fixed.")
                Text(t.take(3000), fontSize = 11.sp, color = Muted)
            }
        },
        confirmButton = { TextButton(onClick = { Core.platform.shareText("Share crash report", t) }) { Text("Share", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        dismissButton = { TextButton(onClick = { text = null }) { Text("Close", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

private fun Modifier.zIndexTop() = this.then(androidx.compose.ui.Modifier.zIndex(10f))

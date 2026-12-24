package app.kinostash.android.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import app.kinostash.android.Core
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.openedTwice
import app.kinostash.android.update.UpdateState
import kotlinx.coroutines.launch

/** The TV app's one window: a side menu (Home, Search, My List, Settings) and title pages over it. */
class TvActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (openedTwice()) return finish()
        app.kinostash.android.AndroidPlatform.screen = java.lang.ref.WeakReference(this)
        lifecycleScope.launch { Core.addons.installFirst() }
        lifecycleScope.launch { runCatching { app.kinostash.android.update.AppUpdater.checkIfDue(this@TvActivity, Core.settings) } }
        // (Once: not when the app is opened from the recent apps later.)
        if (savedInstanceState == null && intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handle(intent)
        setContent { KinostashTheme { TvRoot(onExit = { finish() }) } }
    }

    private val back = BackKey()
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean = back.takes(e) { onBackPressedDispatcher.onBackPressed() } || super.dispatchKeyEvent(e)

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); handle(intent) }

    /** Something to go on with, from the TV's home screen ([WatchNext]). */
    private fun handle(intent: android.content.Intent) {
        intent.getStringExtra(app.kinostash.android.ui.MainActivity.EXTRA_GO_ON)?.let(app.kinostash.android.data.GoOn::read)
            ?.let { (type, id, video) -> app.kinostash.android.ui.Incoming.openTitle(type, id, watch = video, goOn = true) }
    }

    override fun onResume() {
        super.onResume()
        Core.stremioSync.request()
        Core.warmUp() // the streaming server is ready by the time something is played
    }
}

enum class TvTab(val label: String, val icon: ImageVector) {
    SEARCH("Search", Icons.Outlined.Search),
    HOME("Home", Icons.Outlined.Home),
    MY_LIST("My List", Icons.Outlined.Bookmarks),
    SETTINGS("Settings", Icons.Outlined.Settings),
}

/** A title page opened from anywhere. */
data class TitleRef(val type: String, val id: String, val name: String? = null, val poster: String? = null, /** The episode to start at. */ val videoId: String? = null)

/** How pages open titles and each other. */
class TvNav {
    var tab by mutableStateOf(TvTab.HOME)
    val stack = mutableStateListOf<TitleRef>()
    /** Where focus was when each page in [stack] opened, to go back to. */
    val returnTo = mutableListOf<androidx.compose.ui.focus.FocusRequester?>()
    fun open(t: TitleRef) { returnTo.add(FocusMemory.last); stack.add(t) }
    fun close() { if (stack.isNotEmpty()) { stack.removeAt(stack.lastIndex); pendingReturn = returnTo.removeLastOrNull() } }
    var pendingReturn: androidx.compose.ui.focus.FocusRequester? = null
    /** Home takes focus once, when the app opens; after that focus stays where you put it. */
    var startFocusDone = false
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvRoot(onExit: () -> Unit, nav: TvNav = remember { TvNav() }) {
    val railFocus = remember { TvTab.entries.associateWith { FocusRequester() } }
    var railOpen by remember { mutableStateOf(false) }
    val pageFocus = remember { FocusRequester() }
    // A title page closed: back to the card (or button) you opened it from.
    LaunchedEffect(nav.stack.size) {
        val back = nav.pendingReturn ?: return@LaunchedEffect
        nav.pendingReturn = null
        kotlinx.coroutines.delay(50)
        if (runCatching { back.requestFocus() }.isFailure && nav.stack.isEmpty()) runCatching { pageFocus.requestFocus() }
    }
    Box(Modifier.fillMaxSize().background(Bg)) {
        // The page, with room on the left for the collapsed menu.
        Box(Modifier.fillMaxSize().padding(start = RAIL_COLLAPSED).focusRequester(pageFocus).focusGroup()) {
            when (nav.tab) {
                TvTab.HOME -> TvHome(nav)
                TvTab.SEARCH -> TvSearch(nav)
                TvTab.MY_LIST -> TvMyList(nav)
                TvTab.SETTINGS -> TvSettings()
            }
        }
        // Back: on a page, to the menu (and Home); in the menu on Home, out of the app.
        BackHandler(nav.stack.isEmpty()) {
            when {
                nav.tab != TvTab.HOME -> { nav.tab = TvTab.HOME; runCatching { railFocus.getValue(TvTab.HOME).requestFocus() } }
                !railOpen -> runCatching { railFocus.getValue(TvTab.HOME).requestFocus() }
                else -> onExit()
            }
        }

        // The side menu: icons only, opening with names over a dark shade while you're in it.
        Box(
            Modifier.fillMaxHeight()
                .width(if (railOpen) RAIL_OPEN else RAIL_COLLAPSED)
                .background(if (railOpen) Brush.horizontalGradient(0f to Color(0xF20B0C10), 0.8f to Color(0xE60B0C10), 1f to Color.Transparent) else Brush.horizontalGradient(listOf(Color(0xCC0B0C10), Color.Transparent)))
                .animateContentSize()
                .onFocusChanged { railOpen = it.hasFocus }
                // Coming in from a page lands on the page you're on, not the nearest icon.
                .focusProperties { enter = { railFocus.getValue(nav.tab) } }
                .focusGroup(),
        ) {
            Column(Modifier.fillMaxHeight().padding(vertical = 36.dp, horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Who's watching: their badge; pressing it picks someone else.
                val me = Core.profiles.current
                Row(
                    Modifier.padding(bottom = 24.dp).clip(RoundedCornerShape(50))
                        .tvClickable(shape = RoundedCornerShape(50), scaleTo = 1f) { app.kinostash.android.ui.ProfileGate.show = true }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    app.kinostash.android.ui.ProfileAvatar(me, 34.dp)
                    AnimatedVisibility(railOpen, enter = fadeIn(), exit = fadeOut()) {
                        Row { Spacer(Modifier.width(12.dp)); Text(if (Core.profiles.several) me.name else "Profiles", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                    }
                }
                TvTab.entries.forEach { t ->
                    RailItem(t, selected = nav.tab == t, open = railOpen, modifier = Modifier.focusRequester(railFocus.getValue(t))) { nav.tab = t }
                }
            }
        }

        // A title page covers everything, menu included; Back returns to where you were.
        nav.stack.lastOrNull()?.let { ref ->
            BackHandler { nav.close() }
            androidx.compose.runtime.key(nav.stack.size, ref) { TvDetail(ref, nav) }
        }
        TvUpdatePrompt()
        // Opened with something to go on with: its page, and it plays.
        app.kinostash.android.ui.IncomingHost(onTitle = { t -> nav.open(TitleRef(t.item.type, t.item.id)) }, onWords = {})
        // Who's watching, when the app opens on a TV shared by several people (or from the menu).
        LaunchedEffect(Unit) { app.kinostash.android.ui.ProfileGate.decideOnce() }
        if (app.kinostash.android.ui.ProfileGate.show) TvWhoIsWatching { app.kinostash.android.ui.ProfileGate.show = false }
    }
}

private val RAIL_COLLAPSED = 76.dp
private val RAIL_OPEN = 260.dp

@Composable
private fun RailItem(t: TvTab, selected: Boolean, open: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    // Moving through the menu switches pages as you go, like Crunchyroll's.
    LaunchedEffect(focused) { if (focused && !selected) onSelect() }
    Row(
        modifier.clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else Color.Transparent)
            .clickable(interactionSource = source, indication = null, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = when { focused -> Color(0xFF111111); selected -> Accent; else -> Muted }
        Icon(t.icon, t.label, tint = tint, modifier = Modifier.size(24.dp))
        AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
            Row { Spacer(Modifier.width(14.dp)); Text(t.label, color = tint, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
        }
    }
}

/** A new version is out: offer it (the TV's own installer asks to confirm). */
@Composable
private fun TvUpdatePrompt() {
    val update by Core.updates.state.collectAsState()
    var dismissed by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val rel = when (val u = update) {
        is UpdateState.Available -> u.release
        is UpdateState.ReadyToInstall -> u.release
        else -> null
    } ?: return
    if (rel.version == dismissed) return
    val ready = update as? UpdateState.ReadyToInstall
    AlertDialog(
        onDismissRequest = { dismissed = rel.version },
        title = { Text("Kinostash ${rel.version} is out") },
        text = { Text(app.kinostash.android.ui.ReleaseNotes.clean(rel.notes).ifBlank { "A new version is ready." }.take(600), color = Muted) },
        confirmButton = {
            TextButton(onClick = {
                dismissed = rel.version
                scope.launch { if (ready != null) Core.updates.installPrepared(ready) else Core.updates.downloadAndInstall(rel) }
            }) { Text("Update") }
        },
        dismissButton = { TextButton(onClick = { dismissed = rel.version }) { Text("Later") } },
    )
}

package app.kinostash.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.flow.collectLatest
import app.kinostash.android.Core
import app.kinostash.android.downloads.AutoClean
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.BackDispatcher
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.UpdatePrompt
import kotlinx.coroutines.launch
import kotlin.system.exitProcess
import androidx.compose.ui.input.key.isCtrlPressed

/** Version of this build (set by the packaging task; "dev" when run from Gradle). */
val APP_VERSION: String = System.getProperty("kinostash.version") ?: DesktopPlatform::class.java.`package`?.implementationVersion ?: "0.0.0-dev"

/** What the uninstaller starts Kinostash with. */
private const val UNINSTALLING = "--uninstalling"

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    // The uninstaller asks for this just before the files go (see scripts/finish-msi.ps1), and waits for it.
    if (args.firstOrNull() == UNINSTALLING) {
        Thread { Thread.sleep(15_000); Runtime.getRuntime().halt(0) }.apply { isDaemon = true }.start()
        WindowsLinks.forget()
        runCatching { app.kinostash.desktop.DesktopUpdates.appExe()?.let { JumpList.show(emptyList(), it) } }
        cacheFolder().deleteRecursively()
        exitProcess(0)
    }
    // After an update has been installed, without a window (see DesktopUpdates.script).
    if (args.firstOrNull() == ClassArchive.MAKE) { runCatching { ClassArchive.make() }; exitProcess(0) }
    if (args.firstOrNull() == ClassArchive.NOTHING) exitProcess(0)
    val platform = DesktopPlatform(APP_VERSION)
    fun step(name: String) = app.kinostash.android.data.StartTimes.step(name, platform.sinceStart())
    step("main")
    // One Kinostash at a time: if it's running already, that one opens what this one was started with.
    val asked = Opening.words(args)
    if (!Opening.first(platform.filesDir, asked)) exitProcess(0)
    // What the window needs gets ready while the rest loads.
    kotlin.concurrent.thread(name = "window-first", isDaemon = true) {
        runCatching { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration; java.awt.Toolkit.getDefaultToolkit().screenSize }
        runCatching { org.jetbrains.skia.FontMgr.default.familiesCount }
    }
    step("alone")
    Core.init(platform)
    app.kinostash.desktop.ui.InThePauses.use()
    // (However it ends.)
    Runtime.getRuntime().addShutdownHook(Thread { ClassArchive.stop(); Core.saveNow() })
    // Anything that would crash a background thread goes into the problem log (Settings → About).
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        if (e !== CrashGuard.reason) runCatching { app.kinostash.android.data.ProblemLog.record("Crash", "Unexpected error (thread ${t.name})", e) }
        previous?.uncaughtException(t, e) ?: e.printStackTrace()
    }
    Core.server = DesktopServer()
    Core.updates = DesktopUpdates()
    Core.player = app.kinostash.android.ui.HereOrOnTv(DesktopPlayer)
    OfflineDownloads.init()
    Core.groups.start()
    AutoClean.run()
    Core.appScope.launch { runCatching { Core.addons.installFirst() } }
    // Updates: checked at start and every 6 hours, downloaded quietly, installed silently on close.
    Core.appScope.launch {
        while (true) {
            runCatching { (Core.updates as DesktopUpdates).autoUpdate() }
            kotlinx.coroutines.delay(6 * 3600_000L)
        }
    }
    // New episodes of your shows, and what you've been waiting for, while it's open behind other windows.
    Core.appScope.launch {
        kotlinx.coroutines.delay(2 * 60_000L)
        while (true) {
            runCatching { app.kinostash.android.data.News.look().forEach(platform::tell) }
            kotlinx.coroutines.delay(6 * 3600_000L)
        }
    }
    OfflineDownloads.kick() // continue unfinished downloads
    app.kinostash.android.downloads.SmartDownloads.start()
    app.kinostash.android.data.GoingOn.start()
    Core.appScope.launch { ClassArchive.whenThereIsTime() }
    // "Open with Kinostash", a link in the browser, or the command line.
    Opening.start(asked)
    Core.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { WindowsLinks.register() }

    step("ready")
    try {
        application(exitProcessOnExit = false) { CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides CrashGuard) { Windows(platform) } }
    } catch (e: Throwable) { CrashGuard.stop(e) }
    if (CrashGuard.reason != null) return // (it asks whether to start again, and ends this)
    // The window is gone, and the rest needs none. Where you left the film still goes to Stremio, for your other
    // devices, if that's quick (else it goes with the next start).
    val server = Thread { runCatching { (Core.server as DesktopServer).run { stop(); films.trim() } } }.apply { start() }
    runCatching { Core.stremioSync.sendNow() }
    // What you were watching just now is on the taskbar for next time.
    runCatching { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(3_000) { app.kinostash.android.data.GoingOn.now() } } }
    server.join()
    runCatching { (Core.updates as DesktopUpdates).installOnExit() } // ends this when it installs
    // What's on a TV from here can't go on without it.
    kotlinx.coroutines.runBlocking { app.kinostash.android.cast.HomeTvs.end() }
    exitProcess(0)
}

@Composable
private fun ApplicationScope.Windows(platform: DesktopPlatform) {
    // Where you left it last time (if that's still on a screen); else 1280×820, never bigger
    // than the screen's usable area (small laptop screens).
    val saved = remember { SavedWindow.load()?.takeIf { it.fitsOn(SavedWindow.screens()) } }
    val state = rememberWindowState(
        placement = if (saved?.maximized == true) androidx.compose.ui.window.WindowPlacement.Maximized else androidx.compose.ui.window.WindowPlacement.Floating,
        position = saved?.let { androidx.compose.ui.window.WindowPosition(it.x.dp, it.y.dp) } ?: androidx.compose.ui.window.WindowPosition.PlatformDefault,
        size = remember {
            saved?.let { DpSize(it.w.dp, it.h.dp) } ?: run {
                val ge = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                val usable = runCatching { ge.maximumWindowBounds }.getOrNull()
                if (usable == null) DpSize(1280.dp, 820.dp)
                else DpSize(minOf(1280, (usable.width * 0.94).toInt()).dp, minOf(820, (usable.height * 0.94).toInt()).dp)
            }
        },
    )
    // Remember the floating size/position (not the maximized one) and whether it was maximized.
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { Triple(state.placement, state.position, state.size) }
            .collectLatest { (placement, pos, size) ->
                kotlinx.coroutines.delay(500) // after dragging/resizing settles: the prefs file is written on each save
                val max = placement == androidx.compose.ui.window.WindowPlacement.Maximized
                val prev = SavedWindow.load()
                val next = if (max || placement == androidx.compose.ui.window.WindowPlacement.Fullscreen || !pos.isSpecified) prev?.copy(maximized = max)
                    else SavedWindow(pos.x.value.toInt(), pos.y.value.toInt(), size.width.value.toInt(), size.height.value.toInt(), false)
                if (next != null && next != prev) SavedWindow.save(next)
            }
    }
    val downloads by DesktopDownloader.summary.collectAsState()
    Window(
        onCloseRequest = {
            Opening.closing()
            DesktopNotices.seen()
            DesktopPlayer.closeAll()
            exitApplication()
        },
        state = state,
        title = listOfNotNull("Kinostash", downloads).joinToString(" — "),
        icon = AppIcon,
        onKeyEvent = { e ->
            when {
                e.type != KeyEventType.KeyDown -> false
                e.key == Key.Escape -> BackDispatcher.back()
                // Ctrl+F / Ctrl+K: search; Ctrl+1…8: the sidebar's sections, then Settings.
                e.isCtrlPressed && (e.key == Key.F || e.key == Key.K) -> { app.kinostash.desktop.ui.DesktopShortcuts.focusSearch(); true }
                // Ctrl+V (a text box has its own): open the title of a copied link.
                e.isCtrlPressed && e.key == Key.V && DesktopPlayer.session.value == null -> app.kinostash.desktop.ui.DesktopShortcuts.openCopied()
                // F1 / Ctrl+/: the list of these shortcuts (the player has its own, on H).
                e.key == Key.F1 || (e.isCtrlPressed && e.key == Key.Slash) -> {
                    val h = app.kinostash.desktop.ui.DesktopShortcuts.helpOpen; h.value = !h.value; true
                }
                e.isCtrlPressed && e.key in NUMBER_KEYS -> { app.kinostash.desktop.ui.DesktopShortcuts.goTo(NUMBER_KEYS.indexOf(e.key)); true }
                // F5 / Ctrl+R: reload Home's rows, banner and episode dates (like a browser).
                e.key == Key.F5 || (e.isCtrlPressed && e.key == Key.R) -> {
                    app.kinostash.android.ui.HomeRows.refresh()
                    Core.appScope.launch { runCatching { Core.upcoming.refresh(force = true) } }
                    Core.stremioSync.request()
                    platform.toast("Refreshing…")
                    true
                }
                else -> false
            }
        },
    ) {
        window.minimumSize = java.awt.Dimension(720, 520)
        DesktopPlayer.mainWindow = window
        // Back to Kinostash: catch up with Stremio (at most once a minute).
        androidx.compose.runtime.DisposableEffect(window) {
            val focus = object : java.awt.event.WindowAdapter() {
                override fun windowGainedFocus(e: java.awt.event.WindowEvent?) { Core.stremioSync.request(); DesktopNotices.seen() }
            }
            window.addWindowFocusListener(focus)
            onDispose { window.removeWindowFocusListener(focus) }
        }
        KinostashTheme {
            val snackbar = remember { SnackbarHostState() }
            LaunchedEffect(Unit) { platform.messages.collect { snackbar.showSnackbar(it) } }
            Box(Modifier.fillMaxSize()) {
                app.kinostash.android.data.FirstSight("window")
                app.kinostash.desktop.ui.DesktopRoot()
                Opening.Host { app.kinostash.desktop.ui.DesktopShortcuts.nav?.search(it) }
                DesktopPlayer.Overlay() // the player opens inside this window
                UpdatePrompt(later = DesktopPlayer.session.value != null)
                app.kinostash.desktop.ui.ShortcutHelpDialog()
                app.kinostash.android.ui.TvRemoteHost()
                app.kinostash.android.ui.WhoIsWatchingGate()
                app.kinostash.android.ui.UndoHost(Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp))
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
            }
        }
    }
    DesktopPlayer.FullscreenWindow()
}

private val NUMBER_KEYS = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight)

/** The app's logo, for the title bar and taskbar (the installer and shortcuts use icons/kinostash.ico). */
val AppIcon: androidx.compose.ui.graphics.painter.Painter by lazy {
    androidx.compose.ui.graphics.painter.BitmapPainter(
        Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")!!.use { androidx.compose.ui.res.loadImageBitmap(it) },
    )
}

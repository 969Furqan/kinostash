package app.kinostash.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.kinostash.android.Core
import app.kinostash.android.downloads.AutoClean
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.BackDispatcher
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.UpdatePrompt
import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.isCtrlPressed

/** Version of this build (set by the packaging task; "dev" when run from Gradle). */
val APP_VERSION: String = System.getProperty("kinostash.version") ?: DesktopPlatform::class.java.`package`?.implementationVersion ?: "0.0.0-dev"

fun main(args: Array<String>) {
    val platform = DesktopPlatform(APP_VERSION)
    Core.init(platform)
    Core.server = DesktopServer()
    Core.updates = DesktopUpdates()
    Core.player = DesktopPlayer
    OfflineDownloads.init()
    Core.groups.start()
    AutoClean.run()
    Core.appScope.launch { runCatching { Core.addons.ensureDefaults() } }
    // Updates: checked at start and every 6 hours, downloaded quietly, installed silently on close.
    Core.appScope.launch {
        while (true) {
            runCatching { (Core.updates as DesktopUpdates).autoUpdate() }
            kotlinx.coroutines.delay(6 * 3600_000L)
        }
    }
    OfflineDownloads.kick() // continue unfinished downloads
    // "Open with Kinostash" / command line: play a local video file.
    args.firstOrNull()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { url ->
        Core.player.play(app.kinostash.android.player.PlayRequest(app.kinostash.android.data.StreamItem("Link", url, "", null, null, url, emptyList(), null), url.substringAfterLast('/'), "movie", "url:$url", "url:$url", url.substringAfterLast('/'), null, null))
    }
    args.firstOrNull()?.let { java.io.File(it) }?.takeIf { it.isFile }?.let { f ->
        Core.player.play(app.kinostash.android.player.PlayRequest(null, f.nameWithoutExtension, "movie", "file:${f.absolutePath}", "file:${f.absolutePath}", f.nameWithoutExtension, null, null, filePath = f.absolutePath))
    }

    application {
        // 1280×820, but never bigger than the screen's usable area (small laptop screens).
        val state = rememberWindowState(size = remember {
            val ge = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
            val usable = runCatching { ge.maximumWindowBounds }.getOrNull()
            if (usable == null) DpSize(1280.dp, 820.dp)
            else DpSize(minOf(1280, (usable.width * 0.94).toInt()).dp, minOf(820, (usable.height * 0.94).toInt()).dp)
        })
        val downloads by DesktopDownloader.summary.collectAsState()
        Window(
            onCloseRequest = {
                DesktopPlayer.closeAll(); (Core.server as DesktopServer).stop()
                (Core.updates as DesktopUpdates).installOnExit() // exits the process when it installs
                exitApplication()
            },
            state = state,
            title = listOfNotNull("Kinostash", downloads).joinToString(" — "),
            onKeyEvent = { e ->
                when {
                    e.type != KeyEventType.KeyDown -> false
                    e.key == Key.Escape -> BackDispatcher.back()
                    // Ctrl+F / Ctrl+K: search; Ctrl+1…8: the sidebar's sections, then Settings.
                    e.isCtrlPressed && (e.key == Key.F || e.key == Key.K) -> { app.kinostash.desktop.ui.DesktopShortcuts.focusSearch(); true }
                    e.isCtrlPressed && e.key in NUMBER_KEYS -> { app.kinostash.desktop.ui.DesktopShortcuts.goTo(NUMBER_KEYS.indexOf(e.key)); true }
                    // F5 / Ctrl+R: reload Home's rows, banner and episode dates (like a browser).
                    e.key == Key.F5 || (e.isCtrlPressed && e.key == Key.R) -> {
                        app.kinostash.android.ui.HomeRows.refresh()
                        Core.appScope.launch { runCatching { Core.upcoming.refresh(force = true) } }
                        platform.toast("Refreshing…")
                        true
                    }
                    else -> false
                }
            },
        ) {
            window.minimumSize = java.awt.Dimension(720, 520)
            DesktopPlayer.mainWindow = window
            KinostashTheme {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { platform.messages.collect { snackbar.showSnackbar(it) } }
                Box(Modifier.fillMaxSize()) {
                    app.kinostash.desktop.ui.DesktopRoot()
                    DesktopPlayer.Overlay() // the player opens inside this window
                    UpdatePrompt()
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
                }
            }
        }
        DesktopPlayer.FullscreenWindow()
    }
}

private val NUMBER_KEYS = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight)

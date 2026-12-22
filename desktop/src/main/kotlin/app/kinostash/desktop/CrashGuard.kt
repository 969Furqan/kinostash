package app.kinostash.desktop

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import app.kinostash.android.Core
import app.kinostash.android.data.ProblemLog
import java.awt.Window
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

/**
 * An error while a window is drawn, or in answer to a click: that window can't go on. (By itself, a bare
 * "Error" box with a line for programmers came up and the window closed, while a film played on unseen with
 * only the Task Manager to stop it.) The film stops, its place is kept, and Kinostash offers to start again.
 */
@OptIn(ExperimentalComposeUiApi::class)
object CrashGuard : WindowExceptionHandlerFactory {
    /** What this run was started with: a film's file, or nothing. */
    @Volatile var startedWith: List<String> = emptyList()

    private val closing = AtomicBoolean(false)
    /** The error that ends this run (it's noted here, and needn't be a second time on its way out). */
    @Volatile var reason: Throwable? = null
        private set

    override fun exceptionHandler(window: Window) = WindowExceptionHandler { e -> stop(e); throw e }

    /** The windows can't go on because of [error]. Comes back at once: the question waits for the screen's own thread. */
    fun stop(error: Throwable) {
        if (!closing.compareAndSet(false, true)) return // more of the same, as the rest falls over
        reason = error
        ProblemLog.record("Crash", "The window closed unexpectedly", error)
        SwingUtilities.invokeLater {
            val again = runCatching { reopen(startedWith, DesktopPlayer.session.value?.req?.filePath) }.getOrDefault(emptyList())
            runCatching { DesktopPlayer.closeAll() }
            Window.getWindows().forEach { w -> runCatching { w.isVisible = false } }
            val yes = runCatching { ask() }.getOrDefault(false)
            Thread { end(if (yes) again else null) }.start()
        }
    }

    /** What to start again with: the file it was opened with, if that was still on. */
    internal fun reopen(startedWith: List<String>, playing: String?): List<String> =
        startedWith.take(1).filter { playing != null && File(it).absolutePath == playing }

    private fun ask(): Boolean {
        val again = "Start again"
        val pane = JOptionPane(
            "Something went wrong, and Kinostash can't go on like this.\nWhat you were watching is kept: carry on from Continue watching.",
            JOptionPane.WARNING_MESSAGE, JOptionPane.DEFAULT_OPTION, null, arrayOf(again, "Close"), again,
        )
        pane.createDialog(null, "Kinostash").apply { isAlwaysOnTop = true; isVisible = true; dispose() }
        return pane.value == again
    }

    /** [again]: start anew, with these arguments. A newer version that's ready goes in first: it may well be the cure. */
    private fun end(again: List<String>?) {
        runCatching { (Core.server as? DesktopServer)?.stop() }
        runCatching { (Core.updates as? DesktopUpdates)?.installOnExit(relaunch = again != null) }
        if (again != null) runCatching { ProcessBuilder(listOf(DesktopUpdates.appExe()!!) + again).start() }
        exitProcess(1)
    }
}

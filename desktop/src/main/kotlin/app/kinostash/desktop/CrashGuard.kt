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
    /** The question, while it's up; and what to start again with, if Kinostash was started by hand meanwhile. */
    private var question: JOptionPane? = null
    private var instead: List<String>? = null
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
            val yes = runCatching {
                ask("Something went wrong, and Kinostash can't go on like this.\nWhat you were watching is kept: carry on from Continue watching.", "Start again", "Close") { question = it }
            }.getOrDefault(false)
            question = null
            Thread { end(instead ?: if (yes) again else null) }.start()
        }
    }

    /** What to start again with: the file it was opened with, if that was still on. */
    internal fun reopen(startedWith: List<String>, playing: String?): List<String> =
        startedWith.take(1).filter { playing != null && File(it).absolutePath == playing }

    /** A question without a window of the app's own. [up]: it's there now. */
    internal fun ask(text: String, yes: String, no: String, up: (JOptionPane) -> Unit = {}): Boolean {
        val pane = JOptionPane(text, JOptionPane.WARNING_MESSAGE, JOptionPane.DEFAULT_OPTION, null, arrayOf(yes, no), yes)
        val dialog = pane.createDialog(null, "Kinostash")
        up(pane)
        dialog.apply { isAlwaysOnTop = true; isVisible = true; dispose() }
        return pane.value == yes
    }

    /** Kinostash was started by hand ([with] a film or a link) while the question is up: that's the answer. On the screen's thread; false when there's no question. */
    fun startAgain(with: List<String>): Boolean {
        val q = question ?: return false
        instead = with
        q.value = "" // (closes it)
        return true
    }

    /** [again]: start anew, with these arguments. A newer version that's ready goes in first: it may well be the cure. */
    private fun end(again: List<String>?) {
        Opening.closing()
        runCatching { (Core.server as? DesktopServer)?.stop() }
        runCatching { (Core.updates as? DesktopUpdates)?.installOnExit(relaunch = again != null) }
        if (again != null) start(again)
        exitProcess(1)
    }

    /** A new Kinostash, which opens [with]. False if that can't be done from here (it's not the installed one). */
    fun start(with: List<String>): Boolean = runCatching { ProcessBuilder(listOf(DesktopUpdates.appExe()!!) + with).start() }.isSuccess
}

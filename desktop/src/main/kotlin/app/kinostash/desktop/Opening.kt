package app.kinostash.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.kinostash.android.Core
import app.kinostash.android.data.FileTitle
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.TitleLinks
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.ui.ProfileGate
import app.kinostash.android.ui.appState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.awt.Frame
import java.awt.Window
import java.io.File
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * What Kinostash is asked to open from outside: a film's file, a magnet or Stremio link clicked in the browser,
 * a video's address. It may be asked before its window is there, and again and again while it runs ([OneCopy]).
 */
object Opening {
    /** What the list on the taskbar starts Kinostash with ([JumpList]): this, and [app.kinostash.android.data.GoOn.link]. */
    const val GO_ON = "goon:"

    /** What's still to be opened. */
    var next by appState { mutableStateOf<String?>(null) }
        private set

    private var copy: OneCopy? = null
    /** The app is there (asked before that, this only notes what to open). */
    @Volatile private var started = false

    /** False: Kinostash is running already, and opens [args] itself. Nothing to do here. */
    fun first(dir: File, args: List<String>): Boolean {
        val c = OneCopy(dir).also { copy = it }
        c.onOpen = ::again
        return c.start(args, stuck = {
            CrashGuard.ask("Kinostash is already open, but it doesn't answer.", "Close it and start again", "Cancel")
        })
    }

    /** Kinostash is about to go (to come back, maybe): one started from here on waits for that. */
    fun closing() { copy?.closing() }

    /** The app starts with these. A film is opened right away, and loads while the window comes up. */
    fun start(args: List<String>) {
        started = true
        ProfileGate.decideOnce()
        val what = args.firstOrNull { it.isNotBlank() } ?: return
        CrashGuard.startedWith = listOf(what)
        val film = film(what)
        if (film != null && !ProfileGate.show) Core.player.play(film) else next = next ?: what
    }

    /** Started once more while it runs: come to the front, and open what it was started with. Waits for the screen's thread; false if that's stuck. */
    private fun again(args: List<String>): Boolean {
        val done = CompletableFuture<Boolean>()
        SwingUtilities.invokeLater {
            // (Too late: the other one has been told so, and asks again.)
            if (done.isDone) return@invokeLater
            // (After an error it's on its way out, unless it's still asking whether to start again.)
            if (CrashGuard.reason != null) { done.complete(CrashGuard.startAgain(args)); return@invokeLater }
            if (started) runCatching { comeForward() }
            args.firstOrNull { it.isNotBlank() }?.let { CrashGuard.startedWith = listOf(it); next = it }
            done.complete(true)
        }
        return runCatching { done.get(4, TimeUnit.SECONDS) }.getOrElse { !done.complete(false) }
    }

    /** Opens what's to be opened, once it's known who's watching. [search]: for links. */
    @Composable
    fun Host(search: (String) -> Unit) {
        val what = next
        LaunchedEffect(what) {
            what ?: return@LaunchedEffect
            snapshotFlow { ProfileGate.show }.first { !it }
            next = null
            val film = film(what)
            val goOn = what.takeIf { it.startsWith(GO_ON) }?.let { app.kinostash.android.data.GoOn.read(it.removePrefix(GO_ON)) }
            // (The film that's on stays where it is, in Continue watching.)
            if (film != null) Core.player.play(film)
            else if (goOn != null) goOn.let { (type, id, video) ->
                DesktopPlayer.closeAll()
                Core.appScope.launch(kotlinx.coroutines.Dispatchers.Main) { app.kinostash.android.ui.TitleActions.goOn(type, id, video)?.let { Core.platform.toast(it, long = true) } }
            }
            else if (!what.startsWith(GO_ON)) { DesktopPlayer.closeAll(); search(what) }
        }
    }

    /** What to play for [what], if that's a file on this computer or a video's address. */
    internal fun film(what: String): PlayRequest? {
        if (what.startsWith("http://", true) || what.startsWith("https://", true)) return address(what)
        val f = if (what.startsWith("file:")) runCatching { File(URI(what)) }.getOrNull() ?: return null else File(what)
        if (!runCatching { f.isFile }.getOrDefault(false)) return null
        val id = "file:${f.absolutePath}"
        val name = FileTitle.label(f.name)
        return PlayRequest(null, name, "movie", id, id, name, null, null, filePath = f.absolutePath)
    }

    /** Anything on the web that's not a title's page (or an addon) is taken for a video. */
    private fun address(url: String): PlayRequest? {
        val clue = TitleLinks.read(url)
        if (clue != null && clue.copy == null && (clue.id != null || clue.named != null || clue.addon != null || clue.page != url)) return null
        val name = url.substringBefore('?').trimEnd('/').substringAfterLast('/').let { if (FileTitle.isVideo(it)) FileTitle.label(it) else it }
        return PlayRequest(StreamItem("Link", url, "", null, null, url, emptyList(), null), name, "movie", "url:$url", "url:$url", name, null, null)
    }

    internal fun comeForward() {
        val w = DesktopPlayer.mainWindow as? Frame ?: return
        w.extendedState = w.extendedState and Frame.ICONIFIED.inv()
        // Full screen is a window of its own, over that one.
        (listOf(w) + Window.getWindows().filter { it !== w && it.isShowing && it is Frame }).forEach {
            it.toFront(); it.requestFocus()
            // Where Windows doesn't let it (its button in the taskbar blinks then), this puts it on top all the same.
            if (!it.isActive && !it.isAlwaysOnTop) { it.isAlwaysOnTop = true; it.isAlwaysOnTop = false }
        }
    }

    /**
     * The words this program was started with. Java gets them in the computer's own alphabet: any other letter in a
     * film's name arrives as "?", and there's no such file. Windows still knows them as they were.
     */
    fun words(args: Array<String>): List<String> = asWritten(args).map { w ->
        // The Kinostash that's running has a folder of its own to look in.
        File(w).let { if (!it.isAbsolute && it.isFile) it.absolutePath else w }
    }

    private fun asWritten(args: Array<String>): List<String> {
        if (!System.getProperty("os.name").lowercase().contains("win") || args.isEmpty()) return args.toList()
        val all = runCatching {
            val line = com.sun.jna.Native.load("kernel32", Started::class.java).GetCommandLineW().getWideString(0)
            com.sun.jna.platform.win32.Shell32Util.CommandLineToArgv(line).toList()
        }.getOrDefault(emptyList())
        return if (all.size == args.size + 1) all.drop(1) else args.toList()
    }
    @Suppress("FunctionName")
    private interface Started : com.sun.jna.win32.StdCallLibrary { fun GetCommandLineW(): com.sun.jna.Pointer }
}

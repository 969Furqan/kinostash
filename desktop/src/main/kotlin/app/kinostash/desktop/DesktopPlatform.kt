package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.Place
import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.Prefs
import kotlinx.coroutines.flow.MutableSharedFlow
import java.awt.Desktop
import java.io.File
import java.net.NetworkInterface
import java.net.URI
import java.util.Properties

/**
 * Pictures, subtitles and downloaded updates. Not in "Kinostash" next to it, which is where the app itself is
 * installed: every update empties that folder first, and would take its own installer with it.
 */
internal fun cacheFolder(local: String = System.getenv("LOCALAPPDATA") ?: "${System.getProperty("user.home")}/AppData/Local") = File(local, "KinostashCache")

/** What another app may be asked to open. */
private val LINKS = listOf("http", "https", "magnet", "stremio", "mailto", "rtsp", "rtmp")

/** [Platform] on Windows. */
class DesktopPlatform(override val appVersion: String) : Platform {
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val home = File(System.getProperty("user.home"))

    override val filesDir: File = (
        File(System.getenv("APPDATA") ?: "$home/AppData/Roaming", "Kinostash")
        ).apply { mkdirs() }

    override val cacheDir: File = cacheFolder().apply {
        // (Where it was until 1.10.)
        val before = File(parentFile, "Kinostash/cache")
        if (!exists() && before.isDirectory) before.renameTo(this)
        mkdirs()
    }

    private val prefsCache = mutableMapOf<String, Prefs>()
    override fun prefs(name: String): Prefs = synchronized(prefsCache) { prefsCache.getOrPut(name) { FilePrefs(File(filesDir, "prefs/$name.properties")) } }

    /** (Not when it runs from Gradle: there's no program the taskbar could start.) */
    override val goingOnWords: Pair<String, String>? get() = if (!isWindows || DesktopUpdates.appExe() == null) null else
        "Go on from the taskbar" to "Right-click Kinostash in the taskbar: the last things you watched are there, a click away from playing."
    override suspend fun goingOn(list: List<app.kinostash.android.data.GoOn>) {
        if (isWindows) DesktopUpdates.appExe()?.let { JumpList.show(JumpList.lines(list), it) }
    }

    /** Messages for the window's snackbar. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override fun toast(message: String, long: Boolean) { messages.tryEmit(message) }
    override fun tell(n: app.kinostash.android.data.Notice) = DesktopNotices.tell(n)
    override fun report(text: String, n: app.kinostash.android.data.Notice) { toast(text, long = true); tell(n) } // (that only shows if you're somewhere else)
    override val looksWhileClosed get() = false

    /** Last link opened and when, so a double click opens it only once. */
    @Volatile private var lastOpen = "" to 0L

    override fun openUrl(url: String) {
        // (Not just anything: a copy's address comes from its addon, and Windows would start a program just the same.)
        if (LINKS.none { url.startsWith("$it:", ignoreCase = true) }) return toast("This can't be opened in another app")
        val now = System.currentTimeMillis()
        if (lastOpen.first == url && now - lastOpen.second < 1500) return
        lastOpen = url to now
        if (url.startsWith("http")) toast("Opening in your browser…")
        // Starting the browser can take seconds; doing it here would freeze the window (and
        // the pressed button) until it opens.
        background("open-url") {
            runCatching { Desktop.getDesktop().browse(URI(url)) }.onFailure { start(url) }
        }
    }

    /** A film (or an installer) on this computer, in the app that opens it. */
    fun openFile(file: File) = background("open-file") {
        runCatching { Desktop.getDesktop().open(file) }.onFailure { start(file.absolutePath) }
    }

    /** As a double click does it. (Never by way of the command prompt: the "&" in a link begins a new command there.) */
    private fun start(what: String) {
        if (isWindows) runCatching { com.sun.jna.platform.win32.Shell32.INSTANCE.ShellExecute(null, "open", what, null, null, 1) }
    }

    /** Shows [dir] in Explorer without holding up the window. */
    override fun openFolder(dir: File) = background("open-folder") {
        runCatching { Desktop.getDesktop().open(dir.apply { mkdirs() }) }.onFailure {
            runCatching { ProcessBuilder("explorer", dir.absolutePath).start() }
        }
    }

    private fun background(name: String, block: () -> Unit) {
        Thread(block, name).apply { isDaemon = true }.start()
    }

    override fun hasNetwork() = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().any { it.isUp && !it.isLoopback && !it.isVirtual && it.inetAddresses.hasMoreElements() }
    }.getOrDefault(true)

    override fun isOnline(): Boolean {
        if (!hasNetwork()) return false
        // A network adapter being up doesn't mean the internet works (Wi-Fi without internet, a
        // captive portal…): a quick connection test, at most every 15 s, in the background.
        val now = System.currentTimeMillis()
        if (now - lastProbe > 15_000 && probing.compareAndSet(false, true)) {
            lastProbe = now
            Thread {
                reachable = runCatching {
                    java.net.Socket().use { it.connect(java.net.InetSocketAddress("v3-cinemeta.strem.io", 443), 3_000) }
                    true
                }.getOrDefault(false)
                probing.set(false)
            }.apply { isDaemon = true }.start()
        }
        return reachable
    }
    @Volatile private var reachable = true
    @Volatile private var lastProbe = 0L
    private val probing = java.util.concurrent.atomic.AtomicBoolean(false)

    // (For downloads any connection will do here: many have set their Wi-Fi to "metered" only to keep Windows from updating.)
    override fun isUnmetered() = true

    @Volatile private var metered = false
    @Volatile private var meteredAt = 0L
    private val askingCost = java.util.concurrent.atomic.AtomicBoolean(false)
    /** As Windows said a moment ago; it's asked again in the background. */
    override fun isMetered(): Boolean {
        if (isWindows && System.currentTimeMillis() - meteredAt > 5_000 && askingCost.compareAndSet(false, true)) Thread({
            try { metered = NetworkCost.counts(NetworkCost.ask()) } catch (_: Throwable) {} finally { meteredAt = System.currentTimeMillis(); askingCost.set(false) }
        }, "network-cost").apply { isDaemon = true }.start()
        return metered && hasNetwork()
    }
    init { isMetered() }

    override fun onTv(casting: app.kinostash.android.cast.Casting?) = KeepAwake.setServing(casting != null)

    // What decodes the small pictures over the seek bar comes with the app (see decoders/build.sh).
    init {
        val dll = System.getProperty("compose.application.resources.dir")?.let { File(it, "decoders.dll") }
        if (dll?.isFile == true && System.getProperty("kinostash.decoders") == null) System.setProperty("kinostash.decoders", dll.path)
    }

    // Laptop battery (Win32_Battery.BatteryStatus: 1 = on battery; 2+ = plugged in / charging / full),
    // read in the background at most every 30 s so nothing waits on PowerShell; null = no battery.
    @Volatile private var battery: Int? = null
    @Volatile private var batteryKnown = false
    @Volatile private var batteryAt = 0L
    @Volatile private var batteryReading = false

    private fun refreshBattery() {
        if (!isWindows || batteryReading || System.currentTimeMillis() - batteryAt < 30_000) return
        batteryReading = true
        Thread({
            try {
                val p = ProcessBuilder(
                    "powershell", "-NoProfile", "-NonInteractive", "-Command",
                    "(Get-CimInstance Win32_Battery | Select-Object -First 1).BatteryStatus",
                ).redirectErrorStream(true).start()
                val v = if (p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) p.inputStream.bufferedReader().readText().trim().toIntOrNull()
                    else { p.destroy(); battery }
                battery = v; batteryKnown = true
            } catch (_: Exception) {
            } finally { batteryAt = System.currentTimeMillis(); batteryReading = false }
        }, "battery").apply { isDaemon = true }.start()
    }

    init { refreshBattery() }

    override fun hasBattery(): Boolean { refreshBattery(); return battery != null }
    override fun isCharging(): Boolean { refreshBattery(); return !batteryKnown || battery != 1 }

    private val usualDir = File(home, "Videos/Kinostash")
    private val chosenDir: File? get() = prefs("desktop").getString("downloads_dir", null)?.let(::File)

    override val downloadsDir: File get() = (chosenDir?.takeIf(::isThere) ?: usualDir).apply { mkdirs() }
    override fun awayDownloadsDir(): File? = chosenDir?.takeIf { !isThere(it) }
    override fun keepDownloadsIn(dir: File) { prefs("desktop").edit().putString("downloads_dir", dir.absolutePath).apply() }
    override fun downloadPlaces(): List<Place> = listOf(usualDir, downloadsDir).distinct().map(::placeAt)

    override fun placeAt(dir: File): Place {
        val at = generateSequence(dir.absoluteFile) { it.parentFile }.firstOrNull { it.exists() }
        val format = runCatching { java.nio.file.Files.getFileStore(at!!.toPath()).type().lowercase() }.getOrDefault("")
        return Place(dir, dir.path, card = "fat" in format, mostPerFile = if (format == "fat32" || format == "fat") Place.FAT32_MOST else Long.MAX_VALUE)
    }

    /** (The drive is there: whether the folder still is, is another matter.) */
    override fun isThere(dir: File): Boolean = runCatching { dir.absoluteFile.toPath().root?.let { java.nio.file.Files.exists(it) } ?: true }.getOrDefault(true)

    override val picksFolders get() = true
    override fun pickFolder(title: String, start: File, onPicked: (File) -> Unit) = javax.swing.SwingUtilities.invokeLater {
        val ch = javax.swing.JFileChooser(start).apply { fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY; dialogTitle = title }
        if (ch.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) onPicked(ch.selectedFile)
    }

    override fun startDownloads() = DesktopDownloader.ensureRunning()

    override fun exportFile(fileName: String, mime: String, text: String, onDone: (Boolean) -> Unit) {
        // The native Windows "Save as" dialog, off the UI thread's way.
        javax.swing.SwingUtilities.invokeLater {
            val ext = "." + fileName.substringAfterLast('.', "json")
            val what = when (ext) { ".ics" -> "calendar file"; ".csv" -> "list"; else -> "backup" }
            val d = java.awt.FileDialog(null as java.awt.Frame?, "Save Kinostash $what", java.awt.FileDialog.SAVE).apply {
                file = fileName; directory = System.getProperty("user.home") + File.separator + "Documents"; isVisible = true
            }
            val name = d.file
            val out = name?.let { File(d.directory, if (it.endsWith(ext)) it else "$it$ext") }
            val ok = out != null && runCatching { out.writeText(text) }.isSuccess
            // A calendar file opens in the calendar app (Outlook, Windows Calendar…), which offers to add the events.
            if (ok && ext == ".ics") runCatching { java.awt.Desktop.getDesktop().open(out) }
            onDone(ok)
        }
    }

    override fun importFile(mime: String, onPicked: (String?) -> Unit) {
        javax.swing.SwingUtilities.invokeLater {
            // A backup (.json), or a list to import (CSV or text).
            val backup = mime.contains("json")
            val d = java.awt.FileDialog(null as java.awt.Frame?, if (backup) "Open Kinostash backup" else "Open a list to import", java.awt.FileDialog.LOAD).apply {
                directory = System.getProperty("user.home") + File.separator + if (backup) "Documents" else "Downloads"
                setFilenameFilter { _, n -> if (backup) n.endsWith(".json") else n.endsWith(".csv") || n.endsWith(".txt") || n.endsWith(".tsv") }
                isVisible = true
            }
            onPicked(d.file?.let { runCatching { File(d.directory, it).readText() }.getOrNull() })
        }
    }

    override fun sinceStart() = ProcessHandle.current().info().startInstant().map { System.currentTimeMillis() - it.toEpochMilli() }.orElse(0)
    override fun started(steps: String) { System.getenv("KINOSTASH_TIMES")?.let { runCatching { File(it).appendText(steps + "\n") } } }

    override fun restartApp() {
        // Start a fresh copy of this same program (the installed Kinostash.exe), then leave. It waits until this one
        // is gone, and opens what this one still had to.
        if (DesktopUpdates.appExe() != null) {
            Opening.closing()
            if (CrashGuard.start(listOfNotNull(Opening.next))) kotlin.system.exitProcess(0)
        }
        toast("Close and reopen Kinostash to finish", long = true)
    }

    override fun shareText(title: String, text: String) {
        // No share sheet on desktop: copy to the clipboard and save a copy next to the app data.
        runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null) }
        val f = File(filesDir, title.replace(Regex("[^A-Za-z0-9]+"), "-").lowercase() + ".txt").apply { writeText(text) }
        toast("Copied to clipboard (also saved to ${f.path})", long = true)
    }
}

/** Settings stored as a .properties file, written on every apply(). */
private class FilePrefs(private val file: File) : Prefs {
    private val props = Properties().apply { runCatching { file.inputStream().use { load(it) } } }

    @Synchronized private fun save() {
        file.parentFile.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().use { props.store(it, null) }
        app.kinostash.android.platform.replaceFile(tmp, file)
    }

    override fun getString(key: String, def: String?): String? = props.getProperty(key) ?: def
    override fun getInt(key: String, def: Int) = props.getProperty(key)?.toIntOrNull() ?: def
    override fun getLong(key: String, def: Long) = props.getProperty(key)?.toLongOrNull() ?: def
    override fun getBoolean(key: String, def: Boolean) = props.getProperty(key)?.toBooleanStrictOrNull() ?: def
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? =
        props.getProperty(key)?.split('\u0001')?.filter { it.isNotEmpty() }?.toSet() ?: def
    override fun contains(key: String) = props.containsKey(key)
    override fun all(): Map<String, Any?> = synchronized(this) { props.stringPropertyNames().associateWith { props.getProperty(it) } }
    override fun edit(): Prefs.Editor = object : Prefs.Editor {
        val ops = mutableListOf<(Properties) -> Unit>()
        override fun putString(key: String, value: String?) = apply { ops += { p -> if (value == null) p.remove(key) else p.setProperty(key, value) } }
        override fun putInt(key: String, value: Int) = apply { ops += { it.setProperty(key, value.toString()) } }
        override fun putLong(key: String, value: Long) = apply { ops += { it.setProperty(key, value.toString()) } }
        override fun putBoolean(key: String, value: Boolean) = apply { ops += { it.setProperty(key, value.toString()) } }
        override fun remove(key: String) = apply { ops += { it.remove(key) } }
        override fun clear() = apply { ops += { it.clear() } }
        override fun putStringSet(key: String, value: Set<String>) = apply { ops += { it.setProperty(key, value.joinToString("\u0001")) } }
        override fun apply() { synchronized(this@FilePrefs) { ops.forEach { it(props) }; save() } }
        override fun commit(): Boolean { apply(); return true }
    }
}

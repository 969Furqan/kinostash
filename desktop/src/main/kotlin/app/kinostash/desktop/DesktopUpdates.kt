package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.update.AppRelease
import app.kinostash.android.update.AppUpdates
import app.kinostash.android.update.UPDATE_REPO
import app.kinostash.android.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Updates for the desktop app from the same GitHub Releases as Android: the Windows installer
 * (.msi), checked against the release's SHA256SUMS.txt.
 */
class DesktopUpdates : AppUpdates {
    private val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
    private val noRedirect = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val prefs = Core.platform.prefs("updater")
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state
    private val _lastCheck = MutableStateFlow(prefs.getLong("last_check", 0))
    override val lastCheck: StateFlow<Long> = _lastCheck

    // --- The downloaded installer is kept until it's installed or a newer version replaces it ---

    private val dir get() = File(Core.platform.cacheDir, "updates")

    private fun saveCached(rel: AppRelease) = prefs.edit().putString(
        "cached_release",
        JSONObject().put("version", rel.version).put("notes", rel.notes).put("url", rel.apkUrl).put("name", rel.apkName)
            .put("sha256", rel.sha256 ?: "").put("page", rel.pageUrl).toString(),
    ).apply()

    private fun cachedRelease(): AppRelease? = runCatching {
        val j = JSONObject(prefs.getString("cached_release", null) ?: return null)
        AppRelease(j.getString("version"), j.optString("notes"), j.getString("url"), j.getString("name"), j.optString("sha256").ifBlank { null }, 0, j.optString("page"))
    }.getOrNull()

    /** The verified installer for [rel] if it's already on disk. */
    private fun cachedFile(rel: AppRelease): File? {
        val f = File(dir, rel.apkName)
        val sha = rel.sha256 ?: return null
        return f.takeIf { it.isFile && it.length() > 0 && sha256(it) == sha }
    }

    init {
        // Start with the update downloaded last time, or clean up once it has been installed.
        val rel = cachedRelease()
        if (rel != null && AppUpdates.isNewer(rel.version, Core.platform.appVersion)) {
            // Only a verified download is ever renamed to its final name, so finding it is enough here
            // (no need to hash 80 MB while the window opens).
            // The install script leaves this behind when the installer failed every time.
            val failed = File(dir, FAILED).takeIf { it.isFile }?.let { f -> f.readText().trim().also { f.delete() } }
            File(dir, rel.apkName).takeIf { it.isFile && it.length() > 0 }?.let {
                _state.value = UpdateState.ReadyToInstall(rel, it, failed?.let { code -> installError(code) })
            }
        } else {
            dir.deleteRecursively()
            prefs.edit().remove("cached_release").apply()
        }
    }

    private fun text(url: String) = http.newCall(Request.Builder().url(url).header("User-Agent", "Kinostash").build()).execute().use {
        if (!it.isSuccessful) throw IOException("HTTP ${it.code}"); it.body!!.string()
    }

    private suspend fun latest(): AppRelease? = withContext(Dispatchers.IO) {
        val repo = "https://github.com/$UPDATE_REPO"
        val loc = noRedirect.newCall(Request.Builder().url("$repo/releases/latest").header("User-Agent", "Kinostash").build()).execute()
            .use { it.header("Location") } ?: return@withContext null
        val tag = loc.substringAfterLast("/tag/", "").ifBlank { return@withContext null }
        val version = tag.removePrefix("v")
        val sums = runCatching { text("$repo/releases/download/$tag/SHA256SUMS.txt") }.getOrDefault("")
            .lines().map { it.trim().split(Regex("\\s+")) }.filter { it.size >= 2 }.associate { it.last().trimStart('*') to it.first().lowercase() }
        val suffix = "-windows-x64.msi"
        val name = sums.keys.firstOrNull { it.startsWith("kinostash-$version") && it.endsWith(suffix) } ?: return@withContext null
        val notes = runCatching {
            text("https://raw.githubusercontent.com/$UPDATE_REPO/main/CHANGELOG.md").substringAfter("## $version", "").substringBefore("\n## ").trim()
        }.getOrDefault("")
        AppRelease(version, notes, "$repo/releases/download/$tag/$name", name, sums[name], 0, "$repo/releases/tag/$tag")
    }

    override suspend fun check(quiet: Boolean): AppRelease? {
        if (!quiet) _state.value = UpdateState.Checking
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last_check", now).apply(); _lastCheck.value = now
        return runCatching { latest() }.fold(
            { rel ->
                if (rel != null && AppUpdates.isNewer(rel.version, Core.platform.appVersion)) {
                    // Already downloaded: ready to install, no second download.
                    _state.value = (_state.value as? UpdateState.ReadyToInstall)?.takeIf { it.release.version == rel.version && it.file.isFile }
                        ?: withContext(Dispatchers.IO) { cachedFile(rel) }?.let { UpdateState.ReadyToInstall(rel, it) }
                        ?: UpdateState.Available(rel)
                    rel
                }
                else { if (!quiet) _state.value = UpdateState.UpToDate; null }
            },
            { if (!quiet) _state.value = UpdateState.Failed("Couldn't check for updates: ${it.message}"); null },
        )
    }

    override suspend fun downloadAndInstall(rel: AppRelease) {
        try {
            _state.value = UpdateState.Downloading(rel, 0f)
            val file = withContext(Dispatchers.IO) { download(rel) }
            installPrepared(UpdateState.ReadyToInstall(rel, file))
        } catch (t: Throwable) {
            _state.value = UpdateState.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    /**
     * The verified installer for [rel]: the copy on disk if there is one, otherwise downloaded now.
     * A download cut short (e.g. the app was closed) continues where it stopped.
     */
    private fun download(rel: AppRelease): File {
        cachedFile(rel)?.let { return it }
        dir.mkdirs()
        val out = File(dir, rel.apkName)
        val part = File(dir, rel.apkName + ".part")
        // Anything else here is an older update or a broken copy: it can go.
        dir.listFiles()?.filter { it.name != part.name }?.forEach { it.deleteRecursively() }
        val have = if (part.isFile) part.length() else 0L
        val req = Request.Builder().url(rel.apkUrl).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        http.newCall(req).execute().use { r ->
            // 416: the partial file is already complete.
            if (r.code != 416) {
                if (!r.isSuccessful) throw IOException("Download failed (HTTP ${r.code})")
                val resume = have > 0 && r.code == 206
                val body = r.body!!
                val total = body.contentLength().let { if (it > 0 && resume) it + have else it }
                var done = if (resume) have else 0L
                java.io.FileOutputStream(part, resume).use { o ->
                    val input = body.byteStream(); val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) _state.value = UpdateState.Downloading(rel, done.toFloat() / total)
                    }
                }
            }
        }
        if (rel.sha256 == null || sha256(part) != rel.sha256) { part.delete(); throw IOException("Checksum mismatch; the download is corrupted") }
        if (!part.renameTo(out)) throw IOException("Couldn't save the update")
        saveCached(rel)
        return out
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val buf = ByteArray(1 shl 16); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) = install(ready, relaunch = true)

    internal companion object {
        const val FAILED = "install-failed.txt"

        /** Kinostash.exe, if that's what is running (from Gradle it's Java). */
        fun appExe(): String? = ProcessHandle.current().info().command().orElse(null)
            ?.takeIf { it.endsWith(".exe", true) && !it.endsWith("java.exe", true) && !it.endsWith("javaw.exe", true) }

        /** What a Windows Installer exit code means, in words. */
        fun installError(code: String) = "The last attempt to update didn't finish" + when (code) {
            "1618" -> " because another installation was running. Try again in a minute."
            "1602" -> " because it was cancelled."
            "1603", "1605" -> " (Windows couldn't replace some files). Close other Kinostash windows and try again."
            else -> " (error $code). Try again, or download the installer from the release page."
        }

        /**
         * Windows batch script: wait for [pid] to exit, install (up to 3 tries), then start the new version if asked to.
         * No path is written in it: a batch file is read in the computer's old alphabet, and somebody called "Zoë"
         * would have a folder that isn't there. It gets them as [paths].
         */
        fun script(pid: Long) = listOf(
            "@echo off",
            "set n=0",
            // Wait (up to a minute) until Kinostash has really exited and let go of its files.
            ":wait",
            "tasklist /FI \"PID eq $pid\" /NH | find \" $pid \" >nul",
            "if errorlevel 1 goto install",
            "set /a n+=1",
            "if %n% geq 60 goto install",
            "ping -n 2 127.0.0.1 >nul",
            "goto wait",
            ":install",
            "set tries=0",
            ":again",
            "msiexec /i \"%KS_MSI%\" /qn /norestart %KS_WHERE% /l*v \"%KS_LOG%\"",
            "set code=%errorlevel%",
            "if \"%code%\"==\"0\" goto done",
            "if \"%code%\"==\"3010\" goto done",
            "set /a tries+=1",
            "if %tries% geq 3 goto failed",
            "ping -n 5 127.0.0.1 >nul",
            "goto again",
            ":failed",
            ">\"%KS_FAILED%\" echo %code%", // (this way round: a digit right before ">" would mean something else)
            ":done",
            "if defined KS_START start \"\" \"%KS_START%\"",
            // Nobody waits for it now: it gets its first start ready (see ClassArchive).
            "if not defined KS_START if defined KS_EXE start \"\" \"%KS_EXE%\" ${ClassArchive.MAKE}",
        ).joinToString("\r\n", postfix = "\r\n")

        /** Where everything is, for the [script]. [exe]: the installed Kinostash.exe: the new version goes where that is. */
        fun paths(msi: File, exe: String?, relaunch: Boolean): Map<String, String> = buildMap {
            put("KS_MSI", msi.absolutePath)
            put("KS_LOG", File(msi.absoluteFile.parentFile, "install.log").path)
            put("KS_FAILED", File(msi.absoluteFile.parentFile, FAILED).path)
            val folder = exe?.substringBeforeLast('\\', "").orEmpty()
            if (folder.length > 3) put("KS_WHERE", "INSTALLDIR=\"$folder\"")
            if (exe != null) put(if (relaunch) "KS_START" else "KS_EXE", exe)
        }

        /** (A Kinostash that an update started again still has what that update was told.) */
        internal fun ProcessBuilder.tell(paths: Map<String, String>) = apply { environment().run { keys.removeAll { it.startsWith("KS_") }; putAll(paths) } }
    }

    /**
     * Windows: install silently (no wizard) and, if [relaunch], start the new version afterwards.
     * The per-user installer needs no admin rights.
     */
    fun install(ready: UpdateState.ReadyToInstall, relaunch: Boolean) {
        _state.value = UpdateState.Installing(ready.release, ready.file)
        if (isWindows) {
            val d = ready.file.parentFile
            File(d, FAILED).delete()
            File(d, "install.cmd").writeText(script(ProcessHandle.current().pid()))
            val paths = paths(ready.file, appExe(), relaunch)
            Opening.closing()
            // Let go of the player and the streaming server first, as closing the window does.
            runCatching { DesktopPlayer.closeAll() }
            runCatching { (Core.server as? DesktopServer)?.stop() }
            // Run it with no window at all: Java starts console programs without one (CREATE_NO_WINDOW),
            // and the script's own steps (tasklist, ping, msiexec) share that hidden console. Nothing
            // is tied to this process, so it carries on after Kinostash exits. Never "start /min",
            // which shows a command window in the taskbar while the update installs.
            val started = runCatching {
                ProcessBuilder("cmd.exe", "/d", "/c", ".\\install.cmd")
                    .directory(d).tell(paths)
                    .redirectInput(ProcessBuilder.Redirect.from(File("NUL")))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            }.isSuccess
            // Fallback: Windows Script Host, also hidden (window style 0), where it's still installed.
            if (!started) runCatching {
                val vbs = File(d, "install.vbs")
                vbs.writeText("CreateObject(\"WScript.Shell\").Run \"cmd /d /c .\\install.cmd\", 0, False\r\n")
                ProcessBuilder("wscript.exe", vbs.absolutePath).directory(d).tell(paths).start()
            }
            exitProcess(0)
        } else {
            (Core.device as DesktopPlatform).openFile(ready.file)
            Core.platform.toast("Opening the update in your software installer…", long = true)
        }
    }

    /** Download a new version in the background so it's ready to install. */
    suspend fun prepare(rel: AppRelease): UpdateState.ReadyToInstall? = runCatching {
        (_state.value as? UpdateState.ReadyToInstall)?.takeIf { it.release.version == rel.version && it.file.isFile }?.let { return it }
        _state.value = UpdateState.Downloading(rel, 0f)
        val file = withContext(Dispatchers.IO) { download(rel) }
        UpdateState.ReadyToInstall(rel, file).also { _state.value = it }
    }.onFailure { _state.value = UpdateState.Available(rel) }.getOrNull()

    /** Automatic updates: check, download quietly, then install when you close Kinostash (or right away via the prompt). */
    suspend fun autoUpdate() {
        val st = Core.settings
        if (!st.autoCheckUpdates) return
        val rel = check(quiet = true) ?: return
        val alreadyReady = (state.value as? UpdateState.ReadyToInstall)?.release?.version == rel.version
        if (st.autoDownloadUpdates || isWindows) prepare(rel)?.let {
            if (!alreadyReady) Core.platform.toast("Kinostash ${rel.version} is ready. It installs when you close the app" + if (DesktopPlayer.session.value == null) ", or restart now from the update prompt." else ".", long = true)
        }
    }

    /** Called when the app closes: finish a ready update silently (Windows), and start the new version if [relaunch]. */
    fun installOnExit(relaunch: Boolean = false) {
        val ready = state.value as? UpdateState.ReadyToInstall ?: return
        if (isWindows) install(ready, relaunch)
    }

    override suspend fun reinstall(installing: UpdateState.Installing) = installPrepared(UpdateState.ReadyToInstall(installing.release, installing.file))

    override fun reschedule() {}
}

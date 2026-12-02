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
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Updates for the desktop app from the same GitHub Releases as Android: the Windows installer
 * (.msi) or the Linux package (.deb), checked against the release's SHA256SUMS.txt.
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
        val suffix = if (isWindows) "-windows-x64.msi" else "-linux-amd64.deb"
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
                if (rel != null && AppUpdates.isNewer(rel.version, Core.platform.appVersion)) { _state.value = UpdateState.Available(rel); rel }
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

    private fun download(rel: AppRelease): File {
        val out = File(Core.platform.cacheDir, "updates/${rel.apkName}").apply { parentFile.deleteRecursively(); parentFile.mkdirs() }
        http.newCall(Request.Builder().url(rel.apkUrl).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Download failed (HTTP ${r.code})")
            val body = r.body!!
            val total = body.contentLength()
            var done = 0L
            out.outputStream().use { o ->
                val input = body.byteStream(); val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    o.write(buf, 0, n); done += n
                    if (total > 0) _state.value = UpdateState.Downloading(rel, done.toFloat() / total)
                }
            }
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(out.readBytes()).joinToString("") { "%02x".format(it) }
        if (rel.sha256 == null || sha != rel.sha256) { out.delete(); throw IOException("Checksum mismatch; the download is corrupted") }
        return out
    }

    override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) = install(ready, relaunch = true)

    /**
     * Windows: install silently (no wizard) and, if [relaunch], start the new version afterwards.
     * The per-user installer needs no admin rights. Linux: hand the .deb to the software installer.
     */
    fun install(ready: UpdateState.ReadyToInstall, relaunch: Boolean) {
        _state.value = UpdateState.Installing(ready.release, ready.file)
        if (isWindows) {
            val exe = ProcessHandle.current().info().command().orElse(null)?.takeIf { it.endsWith(".exe", true) && !it.endsWith("java.exe", true) && !it.endsWith("javaw.exe", true) }
            val log = File(ready.file.parentFile, "install.log")
            val script = File(ready.file.parentFile, "install.cmd")
            script.writeText(
                listOfNotNull(
                    "@echo off",
                    "ping -n 3 127.0.0.1 >nul", // let this app finish closing first
                    "msiexec /i \"${ready.file.absolutePath}\" /qn /norestart /l*v \"${log.absolutePath}\"",
                    if (relaunch && exe != null) "start \"\" \"$exe\"" else null,
                ).joinToString("\r\n"),
            )
            ProcessBuilder("cmd", "/c", "start", "\"\"", "/min", "cmd", "/c", script.absolutePath).start()
            exitProcess(0)
        } else {
            Core.platform.openUrl(ready.file.toURI().toString())
            Core.platform.toast("Opening the update in your software installer…", long = true)
        }
    }

    /** Download a new version in the background so it's ready to install. */
    suspend fun prepare(rel: AppRelease): UpdateState.ReadyToInstall? = runCatching {
        _state.value = UpdateState.Downloading(rel, 0f)
        val file = withContext(Dispatchers.IO) { download(rel) }
        UpdateState.ReadyToInstall(rel, file).also { _state.value = it }
    }.onFailure { _state.value = UpdateState.Available(rel) }.getOrNull()

    /** Automatic updates: check, download quietly, then install when you close Kinostash (or right away via the prompt). */
    suspend fun autoUpdate() {
        val st = Core.settings
        if (!st.autoCheckUpdates) return
        val rel = check(quiet = true) ?: return
        if (st.autoDownloadUpdates || isWindows) prepare(rel)?.let {
            Core.platform.toast("Kinostash ${rel.version} is ready. It installs when you close the app, or restart now from the update prompt.", long = true)
        }
    }

    /** Called when the app closes: finish a ready update silently (Windows). */
    fun installOnExit() {
        val ready = state.value as? UpdateState.ReadyToInstall ?: return
        if (isWindows) install(ready, relaunch = false)
    }

    override suspend fun reinstall(installing: UpdateState.Installing) = installPrepared(UpdateState.ReadyToInstall(installing.release, installing.file))

    override fun reschedule() {}
}

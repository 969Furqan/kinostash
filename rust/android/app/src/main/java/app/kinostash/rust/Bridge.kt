package app.kinostash.rust

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

/**
 * What the Rust app needs from Java, called through JNI (see rust/app/src/android.rs). Every
 * method takes the activity as its Context first.
 */
object Bridge {
    private val main = Handler(Looper.getMainLooper())

    /** The surface video is drawn into (see MainActivity), while it exists. */
    @Volatile @JvmStatic var videoSurface: android.view.Surface? = null

    @JvmStatic fun videoSurface(ctx: Context): android.view.Surface? = videoSurface

    @JvmStatic fun filesDir(ctx: Context): String = ctx.filesDir.absolutePath
    @JvmStatic fun cacheDir(ctx: Context): String = ctx.cacheDir.absolutePath
    @JvmStatic fun nativeLibraryDir(ctx: Context): String = ctx.applicationInfo.nativeLibraryDir
    @JvmStatic fun appVersion(ctx: Context): String = BuildConfig.VERSION_NAME
    @JvmStatic fun deviceName(ctx: Context): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    @JvmStatic fun downloadsDir(ctx: Context): String =
        (ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "Movies")).absolutePath

    @JvmStatic fun toast(ctx: Context, message: String, long: Boolean) {
        main.post { Toast.makeText(ctx, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
    }

    @JvmStatic fun openUrl(ctx: Context, url: String) {
        runCatching {
            val uri = if (url.startsWith("/")) Uri.fromFile(File(url)) else Uri.parse(url)
            ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    @JvmStatic fun shareText(ctx: Context, title: String, text: String) {
        runCatching {
            ctx.startActivity(
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun caps(ctx: Context) =
        ctx.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }

    @JvmStatic fun isOnline(ctx: Context) = caps(ctx)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    @JvmStatic fun isUnmetered(ctx: Context) = caps(ctx)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

    @JvmStatic fun keepScreenOn(ctx: Context, on: Boolean) {
        val a = ctx as? Activity ?: return
        a.runOnUiThread {
            if (on) a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /**
     * Playing: landscape (either way round, following the sensor) and full screen, with the system
     * bars back on a swipe. Off: the orientation follows the phone again and the bars come back.
     */
    @JvmStatic fun playerMode(ctx: Context, on: Boolean) {
        val a = ctx as? Activity ?: return
        a.runOnUiThread {
            a.requestedOrientation =
                if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val c = androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView)
            if (on) {
                c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else {
                c.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
            if (!on) setWindowBrightness(a, -1f)
        }
    }

    /** The screen's brightness for this window, 0..1; below 0 = the system's. */
    @JvmStatic fun setBrightness(ctx: Context, value: Float) {
        val a = ctx as? Activity ?: return
        a.runOnUiThread { setWindowBrightness(a, value) }
    }

    @JvmStatic fun brightness(ctx: Context): Float {
        val a = ctx as? Activity ?: return -1f
        val v = a.window.attributes.screenBrightness
        if (v >= 0f) return v
        return runCatching {
            android.provider.Settings.System.getInt(a.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f)
    }

    private fun setWindowBrightness(a: Activity, value: Float) {
        val lp = a.window.attributes
        lp.screenBrightness = if (value < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else value.coerceIn(0.01f, 1f)
        a.window.attributes = lp
    }

    /** A link the app was opened with (stremio://…), once; "" when there's none. */
    @JvmStatic fun takeLink(ctx: Context): String {
        val a = ctx as? Activity ?: return ""
        val data = a.intent?.data?.toString() ?: return ""
        a.intent = Intent(a.intent).setData(null)
        return data
    }

    @JvmStatic fun abis(ctx: Context): String = Build.SUPPORTED_ABIS.joinToString(",")

    /** Hand a stream or a downloaded file to another player app (VLC, MX Player, mpv, …). */
    @JvmStatic fun openInPlayer(
        ctx: Context, url: String, title: String, positionMs: Long, pkg: String,
        chooser: Boolean, usesServer: Boolean, playerName: String,
    ): Boolean {
        val uri = if (url.startsWith("/")) FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(url)) else Uri.parse(url)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("title", title) // VLC, MX, Just Player
            .putExtra("position", positionMs.toInt()) // MX Player (ms, int)
            .putExtra("from_start", positionMs <= 0) // VLC
        if (pkg.isNotEmpty()) intent.setPackage(pkg)
        if (usesServer) ServeService.start(ctx, title) // keep the streaming server alive meanwhile
        return try {
            ctx.startActivity(if (chooser) Intent.createChooser(intent, "Play with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent)
            true
        } catch (_: ActivityNotFoundException) {
            toast(ctx, "$playerName isn't installed", true)
            false
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** "" when [path] is this app, signed with the same key as the installed version; else why not. */
    @JvmStatic fun verifyApk(ctx: Context, path: String): String = runCatching {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(path, flags) ?: return "Not a valid APK"
        if (archive.packageName != ctx.packageName) return "The update is for a different app"
        val installed = pm.getPackageInfo(ctx.packageName, flags)
        fun certs(info: android.content.pm.PackageInfo) =
            info.signingInfo?.apkContentsSigners?.map { sha256(it.toByteArray()) }?.toSet().orEmpty()
        val mine = certs(installed)
        val theirs = certs(archive)
        if (mine.isEmpty() || theirs.isEmpty() || mine != theirs) "The update is not signed with the Kinostash key" else ""
    }.getOrElse { it.message ?: "Couldn't check the update" }

    /** Start the system installer for [path]; "" when started, else why not. */
    @JvmStatic fun installApk(ctx: Context, path: String): String = runCatching {
        val file = File(path)
        val installer = ctx.packageManager.packageInstaller
        // Drop sessions left over from an earlier attempt whose dialog was dismissed.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite("kinostash.apk", 0, file.length()).use { out -> input.copyTo(out); session.fsync(out) }
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java)
            val pi = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pi.intentSender)
        }
        ""
    }.getOrElse { it.message ?: "Couldn't start the installer" }

    @JvmStatic fun moveToBack(ctx: Context) {
        (ctx as? Activity)?.runOnUiThread { ctx.moveTaskToBack(true) }
    }

    @JvmStatic fun startDownloadService(ctx: Context) {
        runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) }
    }

    @JvmStatic fun downloadProgress(ctx: Context, text: String, percent: Int) {
        DownloadService.update(ctx, text, percent)
    }

    @JvmStatic fun stopDownloadService(ctx: Context) {
        ctx.stopService(Intent(ctx, DownloadService::class.java))
    }
}

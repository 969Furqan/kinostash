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
import androidx.core.content.ContextCompat
import java.io.File

/**
 * What the Rust app needs from Java, called through JNI (see rust/app/src/android.rs). Every
 * method takes the activity as its Context first.
 */
object Bridge {
    private val main = Handler(Looper.getMainLooper())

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

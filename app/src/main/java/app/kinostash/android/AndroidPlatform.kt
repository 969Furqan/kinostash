package app.kinostash.android

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.Prefs
import java.io.File

/** [Platform] on Android: the same files and SharedPreferences the app has always used. */
class AndroidPlatform(private val ctx: Context) : Platform {
    override val filesDir: File get() = ctx.filesDir
    override val cacheDir: File get() = ctx.cacheDir
    override val appVersion: String get() = BuildConfig.VERSION_NAME
    override val deviceInfo: String
        get() = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"

    override fun prefs(name: String): Prefs = SharedPrefs(ctx.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun toast(message: String, long: Boolean) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
    }

    @Volatile private var lastOpen = "" to 0L

    override fun openUrl(url: String) {
        val now = System.currentTimeMillis()
        if (lastOpen.first == url && now - lastOpen.second < 1500) return
        lastOpen = url to now
        // Posted so the tap finishes (and its ripple fades) before the browser starts.
        Handler(Looper.getMainLooper()).post {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { toast("No browser found to open this link") }
        }
    }

    override fun shareText(title: String, text: String) {
        runCatching {
            ctx.startActivity(
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun caps() = ctx.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }
    override fun isOnline() = caps()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    override fun isUnmetered() = caps()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

    override val downloadsDir: File
        get() = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "Movies")

    override fun startDownloads() {
        androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, app.kinostash.android.downloads.DownloadService::class.java))
    }
}

private class SharedPrefs(private val p: SharedPreferences) : Prefs {
    override fun getString(key: String, def: String?) = p.getString(key, def)
    override fun getInt(key: String, def: Int) = p.getInt(key, def)
    override fun getLong(key: String, def: Long) = p.getLong(key, def)
    override fun getBoolean(key: String, def: Boolean) = p.getBoolean(key, def)
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? = p.getStringSet(key, def)
    override fun contains(key: String) = p.contains(key)
    override fun edit(): Prefs.Editor = object : Prefs.Editor {
        val e = p.edit()
        override fun putString(key: String, value: String?) = apply { e.putString(key, value) }
        override fun putInt(key: String, value: Int) = apply { e.putInt(key, value) }
        override fun putLong(key: String, value: Long) = apply { e.putLong(key, value) }
        override fun putBoolean(key: String, value: Boolean) = apply { e.putBoolean(key, value) }
        override fun remove(key: String) = apply { e.remove(key) }
        override fun clear() = apply { e.clear() }
        override fun putStringSet(key: String, value: Set<String>) = apply { e.putStringSet(key, value) }
        override fun apply() = e.apply()
        override fun commit() = e.commit()
    }
}

package app.kinostash.android

import coil3.request.allowHardware
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.widget.Toast
import app.kinostash.android.downloads.DownloadWorker
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.PhoneDownloader
import app.kinostash.android.downloads.Place
import app.kinostash.android.downloads.SmartDownloadsWorker
import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.Prefs
import app.kinostash.android.ui.MainActivity
import java.io.File

/** [Platform] on Android: the same files and SharedPreferences the app has always used. */
open class AndroidPlatform(private val ctx: Context) : Platform {
    init {
        app.kinostash.android.data.DeviceFormats.run { decoders = { app.kinostash.android.player.Decoders.shows(ctx, it) }; own = app.kinostash.android.player.own.OwnPicture::can; prefs = this@AndroidPlatform.prefs("formats") }
    }

    override val filesDir: File get() = ctx.filesDir
    override val cacheDir: File get() = ctx.cacheDir
    override val appVersion: String get() = BuildConfig.VERSION_NAME
    override val deviceInfo: String
        get() = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"

    override fun prefs(name: String): Prefs = SharedPrefs(ctx.getSharedPreferences(name, Context.MODE_PRIVATE))

    override val goingOnWords: Pair<String, String>? get() = "Go on from the app's icon" to "Hold Kinostash's icon on your home screen: the last things you watched are there, a tap away from playing."
    override suspend fun goingOn(list: List<app.kinostash.android.data.GoOn>) = PhoneShortcuts.update(ctx, list)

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
            val open = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            // (Kinostash opens magnets itself: the other apps that do are meant here.)
            val to = if (url.startsWith("magnet:")) Intent.createChooser(open, null).notHere() else open
            runCatching { ctx.startActivity(to.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { toast("No browser found to open this link") }
        }
    }

    override fun openElsewhere(page: String, tv: String?) {
        val onTv = tv?.takeIf { ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) } ?: return openUrl(page)
        // (An addon says which app: only what any web page could open, too.)
        val open = runCatching { Intent.parseUri(tv, Intent.URI_INTENT_SCHEME).apply { addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null; addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) } }.getOrNull() ?: return openUrl(page)
        Handler(Looper.getMainLooper()).post { runCatching { ctx.startActivity(open) }.onFailure { openUrl(page) } }
    }

    /** This list of apps, without Kinostash. */
    private fun Intent.notHere() = putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(ctx, app.kinostash.android.ui.LinkActivity::class.java)))

    override fun shareText(title: String, text: String) {
        runCatching {
            // (Kinostash takes shared links itself: not its own.)
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title).notHere().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun exportFile(fileName: String, mime: String, text: String, onDone: (Boolean) -> Unit) {
        FilePickActivity.start(ctx, create = true, mime = mime, fileName = fileName) { uri ->
            onDone(uri != null && runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess)
        }
    }

    override fun importFile(mime: String, onPicked: (String?) -> Unit) {
        FilePickActivity.start(ctx, create = false, mime = mime, fileName = null) { uri ->
            onPicked(uri?.let { u -> runCatching { ctx.contentResolver.openInputStream(u)!!.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() })
        }
    }

    override fun restartApp() = RestartActivity.restart(ctx)

    companion object {
        /** The app's own screen (not the player), while there's one. */
        @Volatile var screen: java.lang.ref.WeakReference<android.app.Activity>? = null
    }

    override fun sinceStart() = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
    override fun started(steps: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { screen?.get()?.reportFullyDrawn() }
        if (android.util.Log.isLoggable("KinostashStart", android.util.Log.DEBUG)) android.util.Log.d("KinostashStart", steps)
    }

    override fun tell(n: app.kinostash.android.data.Notice) = PhoneNotices.show(ctx, n)
    override fun report(text: String, n: app.kinostash.android.data.Notice) = if (inFront()) toast(text, long = true) else tell(n)
    override fun mayNotify() = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    override fun askToNotify(why: String) { MainActivity.front?.askToNotify(why) }
    override fun allowNotifications() { MainActivity.front?.allowNotifications() }

    override fun hasBattery() = true
    override fun canShowPlain() = true
    override fun isCharging(): Boolean = runCatching {
        ctx.getSystemService(android.os.BatteryManager::class.java).isCharging
    }.getOrDefault(true)

    override fun readableImage(b: coil3.request.ImageRequest.Builder) = b.allowHardware(false)

    private fun caps() = ctx.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }
    override fun isOnline() = caps()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    override fun hasNetwork() = caps() != null
    override fun isUnmetered() = hasNetwork() && !isMetered()
    override fun isMetered(): Boolean {
        val c = caps() ?: return false
        if (c.free) return false
        // A VPN can say it's metered whatever it goes through (many leave it at that): what's below it counts.
        return !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !onFreeWifi()
    }
    private val NetworkCapabilities.free get() = hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
        android.os.Build.VERSION.SDK_INT >= 30 && hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)
    private fun onFreeWifi(): Boolean = ctx.getSystemService(ConnectivityManager::class.java).let { cm ->
        @Suppress("DEPRECATION") // (the others only tell what's below a VPN to its own app)
        cm.allNetworks.mapNotNull(cm::getNetworkCapabilities).any {
            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.free && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }
    override val meteredName get() = if (caps()?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) "mobile data" else "a metered connection"

    private val phoneDir: File get() = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "Movies")
    /** (In a store of its own: the downloads' settings go along with a backup, to other phones.) */
    private val chosenDir: File? get() = prefs("places").getString("folder", null)?.let(::File)

    override val downloadsDir: File get() = chosenDir?.takeIf(::isThere) ?: phoneDir
    override fun awayDownloadsDir(): File? = chosenDir?.takeIf { !isThere(it) }
    override fun keepDownloadsIn(dir: File) { prefs("places").edit().putString("folder", dir.path.takeIf { dir != phoneDir }).apply() }

    override fun downloadPlaces(): List<Place> {
        val volumes = ctx.getSystemService(StorageManager::class.java)
        val cards = ctx.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).filter { it != null && it != phoneDir && isThere(it) }
        return listOf(Place(phoneDir, "Phone")) + cards.map { dir ->
            val card = volumes.getStorageVolume(dir)
            Place(dir, card?.getDescription(ctx)?.takeIf { it.isNotBlank() } ?: "Memory card", card = true, mostPerFile = if (isFat32(card?.uuid)) Place.FAT32_MOST else Long.MAX_VALUE)
        }
    }

    /** How the card is formatted is in the list of what's mounted, under what Android itself puts over it. */
    private fun isFat32(id: String?): Boolean = id != null && runCatching {
        File("/proc/self/mounts").useLines { all -> all.map { it.split(' ') }.any { it.size > 3 && it[1].endsWith("/$id") && (it[2] == "vfat" || it[2] == "msdos" || "fs=vfat" in it[3]) } }
    }.getOrDefault(false)

    override fun isThere(dir: File): Boolean = dir.startsWith(phoneDir) || Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED
    override fun awayWords(dir: File) = "on the memory card, which isn't in the phone"
    override val awayTag get() = "Card is out"

    /** A card put in or taken out: its downloads are there again, or aren't. */
    fun watchCards() {
        val look = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { kotlin.concurrent.thread(name = "cards") { runCatching { OfflineDownloads.lookForPlaces() } } }
        }
        val what = android.content.IntentFilter().apply {
            listOf(Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL).forEach(::addAction)
            addDataScheme("file")
        }
        runCatching { androidx.core.content.ContextCompat.registerReceiver(ctx, look, what, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) }
    }

    /** (The service ends by itself with what's on.) */
    override fun onTv(casting: app.kinostash.android.cast.Casting?) { if (casting != null) app.kinostash.android.cast.CastService.start(ctx) }

    override fun startDownloads() {
        if (PhoneDownloader.startService(ctx)) return
        // Not open: in the background, then (unless that's going already: it takes up what's new by itself).
        if (!PhoneDownloader.running) DownloadWorker.schedule(ctx)
    }

    override val runsWhenClosed get() = true
    override fun lookForEpisodesAt(at: Long?) = SmartDownloadsWorker.schedule(ctx, at)

    // An activity of ours is on screen (the download service alone doesn't count).
    override fun inFront(): Boolean = runCatching {
        val me = android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }
        me.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            me.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }.getOrDefault(true)
}

/**
 * SharedPreferences, read forgivingly: a value restored from a Windows backup arrives as text
 * ("true", "42"), so each getter accepts the stored type or text that parses to it.
 */
private class SharedPrefs(private val p: SharedPreferences) : Prefs {
    private fun raw(key: String): Any? = p.all[key]
    override fun getString(key: String, def: String?) = when (val v = raw(key)) { null -> def; is String -> v; is Set<*> -> v.joinToString("\u0001"); else -> v.toString() }
    override fun getInt(key: String, def: Int) = when (val v = raw(key)) { is Int -> v; is Long -> v.toInt(); is String -> v.toIntOrNull() ?: def; is Float -> v.toInt(); else -> def }
    override fun getLong(key: String, def: Long) = when (val v = raw(key)) { is Long -> v; is Int -> v.toLong(); is String -> v.toLongOrNull() ?: def; else -> def }
    override fun getBoolean(key: String, def: Boolean) = when (val v = raw(key)) { is Boolean -> v; is String -> v.toBooleanStrictOrNull() ?: def; else -> def }
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? = when (val v = raw(key)) {
        is Set<*> -> v as Set<String>
        is String -> v.split('\u0001').filter { it.isNotEmpty() }.toSet()
        else -> def
    }
    override fun contains(key: String) = p.contains(key)
    override fun all(): Map<String, Any?> = p.all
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

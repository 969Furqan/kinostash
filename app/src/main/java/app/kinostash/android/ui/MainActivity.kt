package app.kinostash.android.ui

import app.kinostash.android.Core
import app.kinostash.android.PhoneNotices
import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.kinostash.android.App
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val openDownloads = mutableIntStateOf(0)
    private val openLibrary = mutableIntStateOf(0)
    private val openSettings = mutableIntStateOf(0)
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        PhoneNotices.answered(this, granted)
        // Android doesn't ask any more once it was refused twice (it just says no): then its own page is the only way.
        if (!granted && allowing && !couldAsk && !mayAskAgain() && SystemClock.elapsedRealtime() - askedAt < 2_000) openNotificationSettings()
        allowing = false
    }
    private var askedAt = 0L
    private var couldAsk = false
    private var allowing = false
    private fun mayAskAgain() = Build.VERSION.SDK_INT >= 33 && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)

    /** Once for each reason ([why]), and not before there is one: right after the app was installed nobody knows what for. */
    fun askToNotify(why: String) {
        if (Build.VERSION.SDK_INT < 33 || Core.platform.mayNotify()) return
        val prefs = Core.device.prefs("notifications")
        val asked = prefs.getStringSet("asked", null).orEmpty()
        if (why in asked) return
        prefs.edit().putStringSet("asked", asked + why).apply()
        runOnUiThread { ask() }
    }

    fun allowNotifications() = runOnUiThread { if (Build.VERSION.SDK_INT < 33) openNotificationSettings() else { allowing = true; ask() } }

    @androidx.annotation.RequiresApi(33)
    private fun ask() {
        askedAt = SystemClock.elapsedRealtime(); couldAsk = mayAskAgain(); PhoneNotices.asking()
        runCatching { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    private fun openNotificationSettings() {
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (openedTwice()) return finish()
        app.kinostash.android.AndroidPlatform.screen = java.lang.ref.WeakReference(this)
        enableEdgeToEdge()
        lifecycleScope.launch { Core.addons.installFirst() }
        lifecycleScope.launch { app.kinostash.android.update.AppUpdater.checkIfDue(this@MainActivity, Core.settings) }
        OfflineDownloads.kick() // continue unfinished downloads
        // Once: not again when the screen turns, nor when the app is opened from the recent apps later.
        if (savedInstanceState == null) {
            Incoming.restore()
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handle(intent)
        }
        val lastCrash = app.kinostash.android.CrashReporter.takeLastCrash()
        setContent {
            KinostashTheme {
                Root(openDownloads.intValue, openLibrary.intValue, openSettings.intValue)
                UpdatePrompt()
                MobileDataQuestion()
                CrashDialog(lastCrash)
                TvRemoteHost()
                WhoIsWatchingGate()
            }
        }
    }

    override fun onPause() {
        if (front === this) front = null
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        front = this
        // Back in front: carry on downloads Android stopped, and catch up with Stremio.
        app.kinostash.android.downloads.PhoneDownloader.appOpened()
        OfflineDownloads.kick()
        Core.stremioSync.request()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.getBooleanExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, false)) openDownloads.intValue++
        if (intent.getBooleanExtra(EXTRA_OPEN_LIBRARY, false)) openLibrary.intValue++
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) openSettings.intValue++
        if (intent.getBooleanExtra(EXTRA_TV_REMOTE, false)) TvRemote.home = true
        intent.getStringExtra(EXTRA_OPEN_TITLE)?.let { Incoming.openTitle(it.substringBefore('|'), it.substringAfter('|')) }
        intent.getStringExtra(EXTRA_WATCH)?.split('|', limit = 3)?.takeIf { it.size == 3 }?.let { (type, id, video) ->
            PhoneNotices.clear(this, id) // (a button on a notification leaves it there)
            Incoming.openTitle(type, id, watch = video)
        }
        intent.getStringExtra(EXTRA_GO_ON)?.let(app.kinostash.android.data.GoOn::read)?.let { (type, id, video) ->
            androidx.core.content.pm.ShortcutManagerCompat.reportShortcutUsed(this, "title:$id")
            Incoming.openTitle(type, id, watch = video, goOn = true)
        }
    }

    companion object {
        const val EXTRA_OPEN_LIBRARY = "app.kinostash.android.OPEN_LIBRARY"
        const val EXTRA_OPEN_SETTINGS = "app.kinostash.android.OPEN_SETTINGS"
        /** The remote for what's on a TV from here. */
        const val EXTRA_TV_REMOTE = "app.kinostash.android.TV_REMOTE"
        /** A title's page: "series|tt0903747". */
        const val EXTRA_OPEN_TITLE = "app.kinostash.android.OPEN_TITLE"
        /** The same, and this of it starts right away: "series|tt0903747|tt0903747:1:3". */
        const val EXTRA_WATCH = "app.kinostash.android.WATCH"
        /** Go on with a title: the same, with what was up in it when this was made ([app.kinostash.android.data.GoOn.link]). */
        const val EXTRA_GO_ON = "app.kinostash.android.GO_ON"
        /** The app's page while it's on screen. */
        @Volatile var front: MainActivity? = null
            private set
        internal const val EXTRA_FROM_US = "app.kinostash.android.FROM_US"

        /** To this page, closing what's open on top of it, like a film. */
        fun intent(ctx: Context): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(ctx, MainActivity::class.java).putExtra(EXTRA_FROM_US, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** What tapping a notification does: open the app at [extra], one of the names above. */
        fun pending(ctx: Context, extra: String, value: String? = null): PendingIntent = PendingIntent.getActivity(
            // (The number tells them apart: Android takes two that only differ in their extras for one and the same.)
            ctx, (extra + value.orEmpty()).hashCode(),
            intent(ctx).apply { if (value != null) putExtra(extra, value) else putExtra(extra, true) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * The app's page was opened a second time on top of what's already open in it (Android does that when the
 * app was first opened in another way than by its icon, e.g. with the installer's "Open"): it closes again,
 * and you're back where you were, a film included.
 */
fun Activity.openedTwice(): Boolean = !isTaskRoot && !intent.getBooleanExtra(MainActivity.EXTRA_FROM_US, false) &&
    @Suppress("DEPRECATION") runCatching { getSystemService(ActivityManager::class.java).appTasks.any { it.taskInfo.id == taskId } }.getOrDefault(false)

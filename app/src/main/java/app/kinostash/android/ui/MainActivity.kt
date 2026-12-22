package app.kinostash.android.ui

import app.kinostash.android.Core
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        lifecycleScope.launch { Core.addons.ensureDefaults() }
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
                CrashDialog(lastCrash)
                TvRemoteHost()
                WhoIsWatchingGate()
            }
        }
    }

    override fun onResume() {
        super.onResume()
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
        when (intent.action) {
            // Shared from another app: a link or a message, and often the page's name with it.
            Intent.ACTION_SEND -> Incoming.open(
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty(),
                intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString() ?: intent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString(),
            )
            // Words selected in another app.
            Intent.ACTION_PROCESS_TEXT -> Incoming.open(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty())
            // stremio:// links: a title, or an addon to add.
            Intent.ACTION_VIEW -> intent.dataString?.let { Incoming.open(it) }
        }
    }

    companion object {
        const val EXTRA_OPEN_LIBRARY = "app.kinostash.android.OPEN_LIBRARY"
        const val EXTRA_OPEN_SETTINGS = "app.kinostash.android.OPEN_SETTINGS"
    }
}

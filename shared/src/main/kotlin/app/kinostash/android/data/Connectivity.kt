package app.kinostash.android.data

import app.kinostash.android.Core
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Whether the internet works right now, watched while the app runs. When it comes back after
 * being away, everything that needs it catches up by itself: Home reloads, episode dates refresh,
 * Stremio syncs and waiting downloads continue.
 */
object Connectivity {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online

    /** The app opened without internet (to start on Downloads instead of an empty Home). */
    var startedOffline = false
        private set

    private var started = false

    fun start() {
        if (started) return
        started = true
        val first = runCatching { Core.platform.isOnline() }.getOrDefault(true)
        _online.value = first
        startedOffline = !first
        Core.appScope.launch {
            var offlineChecks = 0
            var unmetered = runCatching { Core.platform.isUnmetered() }.getOrDefault(true)
            while (isActive) {
                delay(if (_online.value) 10_000 else 3_000)
                val now = runCatching { Core.platform.isOnline() }.getOrDefault(true)
                // Offline only after two checks in a row, so a blip doesn't flash the banner.
                offlineChecks = if (now) 0 else offlineChecks + 1
                when {
                    now && !_online.value -> { _online.value = true; catchUp() }
                    !now && _online.value && offlineChecks >= 2 -> _online.value = false
                }
                // From mobile data to Wi-Fi: downloads that waited for it go on.
                val free = runCatching { Core.platform.isUnmetered() }.getOrDefault(true)
                if (free && !unmetered) runCatching { app.kinostash.android.downloads.OfflineDownloads.kick() }
                unmetered = free
            }
        }
    }

    private fun catchUp() {
        // Opened for the first time without internet: the first addons can come now.
        if (Core.addons.awaitsFirst) Core.appScope.launch { runCatching { Core.addons.installFirst() } }
        runCatching { app.kinostash.android.ui.HomeRows.refresh() }
        Core.appScope.launch { runCatching { Core.upcoming.refresh() } }
        runCatching { Core.stremioSync.request() }
        runCatching { app.kinostash.android.downloads.OfflineDownloads.kick() }
    }
}

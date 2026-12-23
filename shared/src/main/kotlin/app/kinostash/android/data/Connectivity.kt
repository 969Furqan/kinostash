package app.kinostash.android.data

import app.kinostash.android.Core
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Whether the internet works right now, watched while the app runs. When it comes back after
 * being away, everything that needs it catches up by itself: Home reloads, episode dates refresh,
 * Stremio syncs and waiting downloads continue.
 */
object Connectivity {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online
    private val _metered = MutableStateFlow(false)
    /** The connection is paid for by the gigabyte (mobile data). A few seconds behind, for what's on screen. */
    val metered: StateFlow<Boolean> = _metered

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
            _metered.value = app.kinostash.android.player.MobileData.on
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
                _metered.value = app.kinostash.android.player.MobileData.on
            }
        }
    }

    /**
     * Asks the internet itself, now: at once when it's there, a few seconds at most when it isn't.
     * ([online] can be half a minute behind, and a network being up doesn't mean it leads anywhere.)
     * [url]: what it's for. Something on your own network only needs that, not the internet.
     */
    suspend fun reachable(url: String? = null): Boolean = ask(url)

    /** (Replaced in tests.) */
    internal var ask: suspend (url: String?) -> Boolean = { url ->
        if (url != null && onOwnNetwork(url)) onThisDevice(url) || runCatching { Core.platform.hasNetwork() }.getOrDefault(true) else anyAnswers()
    }

    /** Any answer will do, from any place the app talks to anyway (one can be down, or blocked where you are). */
    private suspend fun anyAnswers(): Boolean =
        anyAnswers((PLACES + Core.addons.addons.value.map { it.transportUrl }.filter { it.startsWith("http") && !onOwnNetwork(it) }.take(4)).distinct(), quick)

    internal suspend fun anyAnswers(places: List<String>, client: OkHttpClient, waitMs: Long = 5_000): Boolean {
        val answer = CompletableDeferred<Boolean>()
        val left = AtomicInteger(places.size)
        val calls = places.map { url ->
            client.newCall(Request.Builder().url(url).head().build()).apply {
                enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { if (left.decrementAndGet() == 0) answer.complete(false) }
                    override fun onResponse(call: Call, response: Response) { response.close(); answer.complete(true) }
                })
            }
        }
        // (Looking up a name can hang far longer than a call may take, and can't be cut short.)
        return try { withTimeoutOrNull(waitMs) { answer.await() } == true } finally { calls.forEach { it.cancel() } }
    }

    private fun onThisDevice(url: String) = url.toHttpUrlOrNull()?.host.let { it == "localhost" || it == "::1" || it.orEmpty().startsWith("127.") }

    /** An address on your own network (a server at home, this device): it's there without the internet, too. */
    fun onOwnNetwork(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return when {
            ':' in host -> host == "::1" || Regex("^(fe[89ab]|f[cd])").containsMatchIn(host)
            Regex("^[0-9.]+$").matches(host) -> Regex("^(127|10|192[.]168|169[.]254|172[.](1[6-9]|2[0-9]|3[01]))[.]").containsMatchIn(host)
            else -> '.' !in host || OWN_NAMES.any { host.endsWith(it) }
        }
    }

    private val OWN_NAMES = listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa")

    private val PLACES = listOf("https://v3-cinemeta.strem.io/manifest.json", "https://github.com/")
    private val quick by lazy { OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).followRedirects(false).build() }

    private fun catchUp() {
        // Opened for the first time without internet: the first addons can come now.
        if (Core.addons.awaitsFirst) Core.appScope.launch { runCatching { Core.addons.installFirst() } }
        runCatching { app.kinostash.android.ui.HomeRows.refresh() }
        runCatching { Core.groups.reconnect() }
        Core.appScope.launch { runCatching { Core.upcoming.refresh() } }
        runCatching { Core.stremioSync.request() }
        runCatching { app.kinostash.android.downloads.OfflineDownloads.kick() }
    }
}

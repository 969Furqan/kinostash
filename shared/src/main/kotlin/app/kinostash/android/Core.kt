package app.kinostash.android

import app.kinostash.android.data.AddonRepository
import app.kinostash.android.data.AppSettings
import app.kinostash.android.data.Library
import app.kinostash.android.data.SearchHistory
import app.kinostash.android.data.StremioAccount
import app.kinostash.android.data.Upcoming
import app.kinostash.android.data.WatchHistory
import app.kinostash.android.data.WatchSync
import app.kinostash.android.platform.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The app's shared state (same on Android and desktop). Set up once at start with [init]. */
object Core {
    /** For app-wide background work (sync etc.). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The platform as the person using the app sees it (their own files and personal settings; see Profiles). */
    lateinit var platform: Platform
        private set
    /** The device's own platform, the same whoever is using the app. */
    lateinit var device: Platform
        private set
    /** The people who use this device. */
    lateinit var profiles: app.kinostash.android.data.Profiles
        private set
    lateinit var addons: AddonRepository
        private set
    lateinit var account: StremioAccount
        private set
    lateinit var history: WatchHistory
        private set
    lateinit var library: Library
        private set
    lateinit var ratings: app.kinostash.android.data.Ratings
        private set
    lateinit var stremioSync: app.kinostash.android.data.StremioSync
        private set
    lateinit var upcoming: Upcoming
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var searches: SearchHistory
        private set
    lateinit var lastStreams: app.kinostash.android.data.LastStreams
        private set
    lateinit var links: app.kinostash.android.data.OwnLinks
    lateinit var waiting: app.kinostash.android.data.WaitingList
        private set
    lateinit var groups: app.kinostash.android.groups.Groups
        private set
    /** Set by each app: */
    lateinit var player: app.kinostash.android.player.PlayerLauncher
    lateinit var server: app.kinostash.android.server.StreamingServer

    /** Have the streaming server ready (and [stream]'s peers coming) before Play needs them. Never throws. */
    fun warmUp(stream: app.kinostash.android.data.StreamItem? = null) {
        if (!::server.isInitialized) return
        runCatching { if (stream == null) server.prewarm() else server.prewarm(stream.infoHash, stream.trackers, size = stream.sizeBytes) }
    }
    /**
     * Streams for a title have loaded: start the copy "Play" would pick, so its peers are found
     * before Play is pressed. Only on Wi-Fi/Ethernet (or when it's [sure] to be played) and when no download
     * is running; dropped after a couple of minutes if it isn't played.
     */
    fun warmBest(type: String, metaId: String, streams: List<app.kinostash.android.data.StreamItem>, sure: Boolean = false) {
        if (!::server.isInitialized) return
        runCatching {
            val best = app.kinostash.android.data.StreamPicker.pick(streams, app.kinostash.android.player.TrackMemory.quality(metaId), release = app.kinostash.android.player.TrackMemory.release(metaId), sound = app.kinostash.android.player.Sound.wish(type, metaId, streams), room = app.kinostash.android.player.MobileData.room(type, metaId)) ?: return
            val hash = best.infoHash ?: return // direct links start instantly anyway
            if (!sure && (!platform.isUnmetered() || platform.isMetered())) return
            if (app.kinostash.android.downloads.OfflineDownloads.store.items.value.any { it.status.isActive }) return
            server.prewarm(hash, best.trackers, speculative = true, size = best.sizeBytes)
        }
    }
    lateinit var updates: app.kinostash.android.update.AppUpdates

    /** Writes the watch history: that of a long list takes a slow device a second. */
    private val writing by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "watch-history").apply { isDaemon = true } } }

    /** What's still being written is on the disk once this returns: the app is about to end, or somebody else reads it. */
    fun saveNow(whole: Boolean = false) { runCatching { history.flush(whole) } }

    fun init(devicePlatform: Platform) {
        device = devicePlatform
        fun step(name: String) = app.kinostash.android.data.StartTimes.step(name)
        step("init")
        profiles = app.kinostash.android.data.Profiles(devicePlatform)
        // From here on, [platform] is the profile's view of the device.
        platform = profiles.platformFor()
        app.kinostash.android.ui.Images.install(platform.cacheDir)
        app.kinostash.android.player.Reserve.tidy()
        app.kinostash.android.data.AddonClient.installCache(platform.cacheDir)
        links = app.kinostash.android.data.OwnLinks(platform)
        waiting = app.kinostash.android.data.WaitingList(platform)
        addons = AddonRepository(platform, links)
        step("addons")
        app.kinostash.android.data.AnimeIds.init(platform)
        account = StremioAccount(platform)
        history = WatchHistory(platform, writer = { writing.execute(it) }).also { it.ahead() }
        step("history")
        library = Library(platform)
        step("library")
        ratings = app.kinostash.android.data.Ratings(platform)
        upcoming = Upcoming(platform, addons, library)
        settings = AppSettings(platform)
        searches = SearchHistory(platform)
        lastStreams = app.kinostash.android.data.LastStreams(platform)
        // (Its own page's episodes: the ones kept from a moment ago do, unless the account knows of one that isn't there.)
        val episodes: suspend (String, String, Boolean) -> List<app.kinostash.android.data.Video>? = { type, id, fresh -> (if (fresh) addons.metaNow(type, id) else addons.meta(type, id))?.videos }
        val watchSync = WatchSync(platform, history, account, episodes)
        history.onFinished = { e ->
            app.kinostash.android.downloads.SmartDownloads.onFinished(e)
            if (e.type != "movie") runCatching { groups.onEpisodeFinished(e.metaId, e.videoId) }
        }
        groups = app.kinostash.android.groups.Groups(platform)
        // Stremio account: what's done here is kept until it's there, and what's done on your other devices comes from there.
        stremioSync = app.kinostash.android.data.StremioSync(platform, account, library, watchSync, history, appScope)
        history.onChange = stremioSync::watched
        library.onChange = stremioSync::libraryChanged
        // Another account (or none): sync state from the previous one must not carry over.
        account.onAccountChanged = stremioSync::reset
        stremioSync.start()
        // Linked TVs (or, on a TV, linked phones): keep their private rooms open for Play on TV.
        runCatching { app.kinostash.android.data.TvLink.listen() }
        app.kinostash.android.data.Connectivity.start()
        step("core")
    }
}

package app.kinostash.android.data

import app.kinostash.android.platform.Platform

/** How often the app looks for a new Kinostash version. */
enum class UpdateFrequency(val label: String, val intervalMs: Long) {
    LAUNCH("Every time the app opens", 0L),
    DAILY("Once a day", 24L * 60 * 60 * 1000),
    WEEKLY("Once a week", 7L * 24 * 60 * 60 * 1000),
}

/** Which player opens streams and downloads. */
enum class PlayerChoice(val label: String, val packageName: String?) {
    BUILT_IN("Kinostash player", null),
    ASK("Ask every time", null),
    VLC("VLC", "org.videolan.vlc"),
    MX("MX Player", "com.mxtech.videoplayer.ad"),
    MX_PRO("MX Player Pro", "com.mxtech.videoplayer.pro"),
    MPV("mpv", "is.xyz.mpv"),
    JUST("Just Player", "com.brouken.player"),
}

/**
 * How hard the streaming server pulls from the torrent swarm. These are Stremio's own torrent
 * profiles (the server's built-in default tops out around 3.5 MB/s, too slow for 4K and remuxes).
 */
enum class TorrentProfile(val label: String, val hint: String, val values: Map<String, Number>) {
    SOFT("Gentle", "Leaves bandwidth for everything else", mapOf(
        "btMaxConnections" to 35, "btHandshakeTimeout" to 20_000, "btRequestTimeout" to 4_000,
        "btDownloadSpeedSoftLimit" to 1_677_721, "btDownloadSpeedHardLimit" to 2_621_440, "btMinPeersForStable" to 5,
    )),
    DEFAULT("Balanced", "Stremio's default: enough for most 1080p", mapOf(
        "btMaxConnections" to 55, "btHandshakeTimeout" to 20_000, "btRequestTimeout" to 4_000,
        "btDownloadSpeedSoftLimit" to 2_621_440, "btDownloadSpeedHardLimit" to 3_670_016, "btMinPeersForStable" to 5,
    )),
    FAST("Fast", "Recommended: quick starts, smooth 4K", mapOf(
        "btMaxConnections" to 200, "btHandshakeTimeout" to 20_000, "btRequestTimeout" to 4_000,
        "btDownloadSpeedSoftLimit" to 4_194_304, "btDownloadSpeedHardLimit" to 39_321_600, "btMinPeersForStable" to 10,
    )),
    ULTRA("Ultra fast", "Most peers and speed; heavy on the network", mapOf(
        "btMaxConnections" to 400, "btHandshakeTimeout" to 25_000, "btRequestTimeout" to 6_000,
        "btDownloadSpeedSoftLimit" to 4_194_304, "btDownloadSpeedHardLimit" to 78_643_200, "btMinPeersForStable" to 10,
    )),
}

class AppSettings(platform: Platform) {
    private val prefs = platform.prefs("settings")

    init {
        // Kinostash's own player is the one to use: anyone still set to an external app from an
        // older version moves back to it, once. Choosing an external player afterwards sticks.
        if (!prefs.getBoolean("player_migrated", false)) {
            prefs.edit().remove("player").putBoolean("player_migrated", true).apply()
        }
    }

    private fun int(key: String, def: Int) = prefs.getInt(key, def)
    private fun setInt(key: String, v: Int) = prefs.edit().putInt(key, v).apply()
    private fun bool(key: String, def: Boolean) = prefs.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()

    // --- General -----------------------------------------------------------------------------

    /** Tab shown when the app opens: "home", "library" or "downloads". */
    var startPage: String
        get() = prefs.getString("start_page", "home") ?: "home"
        set(v) { prefs.edit().putString("start_page", v).apply() }

    /** What you could go on watching, also outside the app (see [GoingOn]). */
    var goingOnOutside: Boolean get() = bool("going_on_outside", true); set(v) = setBool("going_on_outside", v)

    var quality: QualityPref
        get() = runCatching { QualityPref.valueOf(prefs.getString("quality", null)!!) }.getOrDefault(QualityPref.BEST)
        // (Said here last, so it counts for what you're watching, too.)
        set(v) { prefs.edit().putString("quality", v.name).apply(); app.kinostash.android.player.TrackMemory.qualitySaid() }

    /** How much watching may take on mobile data; null until it's chosen (it's asked the first time it matters). */
    var mobileData: DataUse?
        get() = prefs.getString("mobile_data", null)?.let { n -> DataUse.entries.firstOrNull { it.name == n } }
        set(v) { prefs.edit().putString("mobile_data", v?.name).apply() }

    var torrentProfile: TorrentProfile
        get() = runCatching { TorrentProfile.valueOf(prefs.getString("torrent_profile", null)!!) }.getOrDefault(TorrentProfile.FAST)
        set(v) { prefs.edit().putString("torrent_profile", v.name).apply() }

    /** Leave camera recordings, telesyncs and screeners out of stream lists. */
    var hideJunkStreams: Boolean get() = bool("hide_junk_streams", true); set(v) = setBool("hide_junk_streams", v)

    // --- Player ------------------------------------------------------------------------------

    var player: PlayerChoice
        get() = runCatching { PlayerChoice.valueOf(prefs.getString("player", null)!!) }.getOrDefault(PlayerChoice.BUILT_IN)
        set(v) { prefs.edit().putString("player", v.name).apply() }

    /** Double-tap seek: first double-tap jumps [seekStepSec]; each further tap adds the same, up to [seekMaxSec]. */
    var seekStepSec: Int get() = int("seek_step", 10); set(v) = setInt("seek_step", v)
    var seekMaxSec: Int get() = int("seek_max", 60); set(v) = setInt("seek_max", v)
    /** Skip anime openings by themselves (with an Undo), instead of offering a Skip intro button. */
    var autoSkipIntro: Boolean get() = bool("auto_skip_intro", false); set(v) = setBool("auto_skip_intro", v)
    /** Swap a copy that fails, won't start, gets stuck or keeps buffering for the next best one (see PlaybackRecovery). */
    var autoSwitchSource: Boolean get() = bool("auto_switch_source", true); set(v) = setBool("auto_switch_source", v)
    var swipeBrightness: Boolean get() = bool("swipe_brightness", true); set(v) = setBool("swipe_brightness", v)
    var swipeVolume: Boolean get() = bool("swipe_volume", true); set(v) = setBool("swipe_volume", v)
    /** Auto-delete watched downloads. */
    var autoDeleteDelay: app.kinostash.android.downloads.AutoDeleteDelay
        get() = runCatching { app.kinostash.android.downloads.AutoDeleteDelay.valueOf(prefs.getString("auto_delete", null)!!) }
            .getOrDefault(app.kinostash.android.downloads.AutoDeleteDelay.OFF)
        set(v) = prefs.edit().putString("auto_delete", v.name).apply()
    var autoDeleteMovies: Boolean get() = bool("auto_delete_movies", true); set(v) = setBool("auto_delete_movies", v)
    var autoDeleteOnlyWhenLow: Boolean get() = bool("auto_delete_low", false); set(v) = setBool("auto_delete_low", v)
    /** Relay server for groups and watch parties (Cloudflare Worker or self-hosted, see relay/). */
    var relayUrl: String
        get() = prefs.getString("relay_url", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_RELAY
        set(v) = prefs.edit().putString("relay_url", v.trim()).apply()
    /** Swipe left/right anywhere to scrub backwards/forwards. */
    var swipeSeek: Boolean get() = bool("swipe_seek", true); set(v) = setBool("swipe_seek", v)
    /** Episode list filter and sort (names of EpisodeFilter / EpisodeSort). */
    /** Downloads run only while the device (phone, laptop) is plugged in (saves battery on long queues). */
    var downloadWhileCharging: Boolean get() = bool("dl_charging_only", false); set(v) = setBool("dl_charging_only", v)
    /** Largest file one-tap downloads may pick, in GB (0 = no limit). Picking a stream yourself ignores it. */
    var downloadMaxGb: Int get() = int("dl_max_gb", 0); set(v) = setInt("dl_max_gb", v)
    val downloadMaxBytes: Long? get() = downloadMaxGb.takeIf { it > 0 }?.let { it.toLong() shl 30 }
    /** Download hours (DownloadWindow): only between [downloadFrom] and [downloadUntil] o'clock. */
    var downloadWindowOn: Boolean get() = bool("dl_window", false); set(v) = setBool("dl_window", v)
    var downloadFrom: Int get() = int("dl_from", 1); set(v) = setInt("dl_from", v)
    var downloadUntil: Int get() = int("dl_until", 7); set(v) = setInt("dl_until", v)
    /** You've opened an episode's options once: the how-to hint above the episodes isn't needed any more. */
    var episodeHintSeen: Boolean get() = bool("ep_hint_seen", false); set(v) = setBool("ep_hint_seen", v)
    var episodeFilter: String get() = prefs.getString("ep_filter", "ALL") ?: "ALL"; set(v) = prefs.edit().putString("ep_filter", v).apply()
    /** Home rows: the user's order (row keys), and rows switched off / switched on (overriding the defaults). */
    var homeRowOrder: List<String>
        get() = prefs.getString("home_row_order", "").orEmpty().split("\n").filter { it.isNotBlank() }
        set(v) { prefs.edit().putString("home_row_order", v.joinToString("\n")).apply() }
    var homeRowsOff: Set<String>
        get() = prefs.getString("home_rows_off", "").orEmpty().split("\n").filter { it.isNotBlank() }.toSet()
        set(v) { prefs.edit().putString("home_rows_off", v.joinToString("\n")).apply() }
    var homeRowsOn: Set<String>
        get() = prefs.getString("home_rows_on", "").orEmpty().split("\n").filter { it.isNotBlank() }.toSet()
        set(v) { prefs.edit().putString("home_rows_on", v.joinToString("\n")).apply() }
    /** Genres shown as rows on Home for a type ("movie", "series"); null until the user changes them. */
    fun homeGenres(type: String): List<String>? =
        prefs.getString("home_genres_$type", null)?.split("\n")?.filter { it.isNotBlank() }
    fun setHomeGenres(type: String, genres: List<String>) { prefs.edit().putString("home_genres_$type", genres.joinToString("\n")).apply() }
    fun resetHomeRows() {
        prefs.edit().putString("home_row_order", "").putString("home_rows_off", "").putString("home_rows_on", "").apply()
        prefs.edit().remove("home_genres_movie").remove("home_genres_series").apply()
    }
    /** Home tab last picked: "" (all), "movie" or "series". */
    var homeTab: String get() = prefs.getString("home_tab", "") ?: ""; set(v) = prefs.edit().putString("home_tab", v).apply()
    var episodeSort: String get() = prefs.getString("ep_sort", "NUMBER_ASC") ?: "NUMBER_ASC"; set(v) = prefs.edit().putString("ep_sort", v).apply()
    /** Resume where you left off without asking. */
    var autoResume: Boolean get() = bool("auto_resume", true); set(v) = setBool("auto_resume", v)

    // --- Subtitles ---------------------------------------------------------------------------

    /** The language films and shows should be in ("en", "de"…); "" = the original, whatever that is. */
    var soundLanguage: String get() = prefs.getString("sound_language", "") ?: ""; set(v) = prefs.edit().putString("sound_language", v).apply()
    /** ISO language code ("en", "es", …) or "" for off by default. */
    var subtitleLanguage: String
        get() = prefs.getString("sub_lang", "en") ?: "en"
        set(v) { prefs.edit().putString("sub_lang", v).apply() }
    var subtitleSizePercent: Int get() = int("sub_size", 100); set(v) = setInt("sub_size", v)
    var subtitleTextColor: Int get() = int("sub_color", 0xFFFFFFFF.toInt()); set(v) = setInt("sub_color", v)
    var subtitleBackgroundColor: Int get() = int("sub_bg", 0x00000000); set(v) = setInt("sub_bg", v)
    var subtitleOutline: Boolean get() = bool("sub_outline", true); set(v) = setBool("sub_outline", v)
    /** Distance from the bottom of the screen, in percent of its height. */
    var subtitlePositionPercent: Int get() = int("sub_pos", 8); set(v) = setInt("sub_pos", v)
    /** Horizontal offset, % of the screen width (− left, + right). */
    var subtitleOffsetXPercent: Int get() = int("sub_x", 0); set(v) = setInt("sub_x", v)
    /** Horizontal text scale: below 100 squeezes, above 100 stretches. */
    var subtitleWidthPercent: Int get() = int("sub_w", 100); set(v) = setInt("sub_w", v)

    /** Subtitles that come with a look of their own (an anime's: fonts, colours, signs in their places) keep it. */
    var subtitleOwnLook: Boolean get() = bool("sub_own_look", true); set(v) = setBool("sub_own_look", v)

    fun resetSubtitleStyle() {
        subtitleSizePercent = 100; subtitleTextColor = 0xFFFFFFFF.toInt(); subtitleBackgroundColor = 0
        subtitleOutline = true; subtitlePositionPercent = 8; subtitleOffsetXPercent = 0; subtitleWidthPercent = 100
    }
    /** Default subtitle delay in milliseconds (positive = later, negative = earlier). */
    var subtitleDelayMs: Int get() = int("sub_delay", 0); set(v) = setInt("sub_delay", v)
    /** The Windows player's own volume (100 = as loud as the file, up to 200). */
    var playerVolume: Int get() = int("player_volume", 100).coerceIn(1, 200); set(v) = setInt("player_volume", v)

    var episodeNotifications: Boolean
        get() = prefs.getBoolean("episode_notifications", true)
        set(v) { prefs.edit().putBoolean("episode_notifications", v).apply() }

    // --- App updates -----------------------------------------------------------------------

    /** Look for new versions automatically (on launch and in the background). */
    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean("auto_check_updates", true)
        set(v) { prefs.edit().putBoolean("auto_check_updates", v).apply() }

    var updateFrequency: UpdateFrequency
        get() = runCatching { UpdateFrequency.valueOf(prefs.getString("update_frequency", null)!!) }.getOrDefault(UpdateFrequency.DAILY)
        set(v) { prefs.edit().putString("update_frequency", v.name).apply() }

    /** Show a system notification when an update is found in the background. */
    var notifyUpdates: Boolean
        get() = prefs.getBoolean("notify_updates", true)
        set(v) { prefs.edit().putBoolean("notify_updates", v).apply() }

    /** Download (and verify) updates in the background when on Wi-Fi, so installing is one tap. */
    var autoDownloadUpdates: Boolean
        get() = prefs.getBoolean("auto_download_updates", false)
        set(v) { prefs.edit().putBoolean("auto_download_updates", v).apply() }
}

/** The project's own relay (empty until it's deployed; users can also enter their own). */
const val DEFAULT_RELAY = "https://kinostash-relay.969-furqan.workers.dev"

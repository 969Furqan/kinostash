package app.kinostash.android.ui

import app.kinostash.android.data.SearchTop

/** What's on each settings page, so the settings search can point to the right one. */
object SettingsIndex {
    data class Entry(val label: String, val page: SettingsPage, val keywords: String = "")

    val ENTRIES: List<Entry> = listOf(
        Entry("Appearance: accent colour", SettingsPage.GENERAL, "theme color colour accent look style"),
        Entry("Appearance: text size", SettingsPage.GENERAL, "font bigger larger readable accessibility zoom"),
        Entry("Appearance: themes", SettingsPage.GENERAL, "theme themes preset look style colour color ocean cosy neon dusk grove cinema"),
        Entry("Appearance: reduce motion", SettingsPage.GENERAL, "motion animation animations slide zoom fade calm accessibility dizzy"),
        Entry("Import a list (IMDb, Trakt)", SettingsPage.LIBRARY, "import imdb trakt letterboxd csv watchlist list move transfer bring"),
        Entry("Largest file to download", SettingsPage.DOWNLOADS, "size limit maximum max gb big large file storage space remux smaller"),
        Entry("Downloads: only during set hours", SettingsPage.DOWNLOADS, "hours schedule night off-peak offpeak time window unmetered data cap overnight"),
        Entry("Appearance: bolder text", SettingsPage.GENERAL, "bold bolder heavier weight thick font text readable accessibility"),
        Entry("Appearance: high contrast", SettingsPage.GENERAL, "contrast brighter readable accessibility visibility sunlight"),
        Entry("Appearance: background", SettingsPage.GENERAL, "theme dark black oled amoled midnight blue look"),
        Entry("Open the app on", SettingsPage.GENERAL, "start page startup launch"),
        Entry("Go on from outside the app", SettingsPage.GENERAL, "continue watching icon long press hold shortcut taskbar right click jump list recent privacy hide"),
        Entry("Preferred quality", SettingsPage.GENERAL, "resolution " + app.kinostash.android.data.VideoQuality.SEARCH_WORDS),
        Entry("On mobile data: smaller copies", SettingsPage.GENERAL, "data saver usage limit cellular metered hotspot tethering gigabytes gb hour roaming bundle"),
        Entry("Sound: original or dubbed", SettingsPage.GENERAL, "audio language dub dubbed dubs voice original english track spoken"),
        Entry("Clear recent searches", SettingsPage.GENERAL, "search history privacy delete"),
        Entry("Clear cached pictures", SettingsPage.GENERAL, "cache images posters storage space"),
        Entry("Forget per-show player choices", SettingsPage.GENERAL, "audio language subtitles speed remembered reset track memory"),
        Entry("Which rows show on Home", SettingsPage.HOME, "catalogs rows order reorder hide"),
        Entry("Play with", SettingsPage.PLAYER, "external player vlc mx"),
        Entry("Switch copies automatically", SettingsPage.PLAYER, "fallback another stream source copy fails stuck buffering stall slow lighter"),
        Entry("Double-tap to seek", SettingsPage.PLAYER, "skip seconds forward back"),
        Entry("Brightness and volume gestures", SettingsPage.PLAYER, "swipe gestures brightness volume"),
        Entry("Swipe sideways to seek", SettingsPage.PLAYER, "gesture scrub"),
        Entry("Continue where I left off", SettingsPage.PLAYER, "resume position"),
        Entry("Subtitle language", SettingsPage.SUBTITLES, "default language captions"),
        Entry("Subtitle style", SettingsPage.SUBTITLES, "size colour color background outline position anime ass fonts signs karaoke plain"),
        Entry("Subtitle timing", SettingsPage.SUBTITLES, "delay sync offset"),
        Entry("Download on Wi-Fi only", SettingsPage.DOWNLOADS, "mobile data cellular network"),
        Entry("Where downloads are saved", SettingsPage.DOWNLOADS, "storage space folder location place path directory memory sd card external drive disk usb move phone full"),
        Entry("Smart downloads", SettingsPage.DOWNLOADS, "next new episodes automatically download ahead offline weekly show"),
        Entry("Backup and restore", SettingsPage.LIBRARY, "backup restore export import transfer move new phone save library history settings"),
        Entry("Problem reports", SettingsPage.ABOUT, "bug crash error log report send feedback problem"),
        Entry("Skip intro", SettingsPage.PLAYER, "skip opening op ending credits outro anime aniskip auto"),
        Entry("Download speed", SettingsPage.DOWNLOADS, "limit cap throttle bandwidth slow down"),
        Entry("Downloads at once", SettingsPage.DOWNLOADS, "concurrent parallel simultaneous queue how many same time"),
        Entry("Auto-delete watched downloads", SettingsPage.DOWNLOADS, "clean up free space remove"),
        Entry("New-episode notifications", SettingsPage.LIBRARY, "alerts notify episodes allow permission blocked"),
        Entry("Check for updates", SettingsPage.UPDATES, "version update automatically"),
        Entry("Stremio account", SettingsPage.ACCOUNT, "sign in login import library sync"),
        Entry("Addons", SettingsPage.ADDONS, "install remove torrentio catalogs sources"),
        Entry("Profiles", SettingsPage.ACCOUNT, "profile profiles people person family who's watching switch user users kids add"),
        Entry("Your TV: sign in and Play on TV", SettingsPage.ACCOUNT, "tv television android tv chromecast google tv sign in code link pair cast play on tv remote control samsung lg sony panasonic philips smart tv dlna without app"),
        Entry("Debrid service", SettingsPage.ADDONS, "real-debrid realdebrid rd alldebrid premiumize torbox api key instant cached premium"),
        Entry("Hide cam copies and extras", SettingsPage.ADDONS, "cam ts trailers samples junk"),
        Entry("Torrent speed", SettingsPage.SERVER, "streaming server peers connections cache"),
        Entry("Server status and log", SettingsPage.SERVER, "streaming server debug"),
        Entry("Version and licences", SettingsPage.ABOUT, "about developer open source support patreon donate"),
    )

    /** Entries matching every word of [query] (as word starts) in the label, keywords or page title. */
    fun search(query: String): List<Entry> {
        val q = SearchTop.norm(query).split(' ').filter { it.isNotEmpty() }
        if (q.isEmpty()) return emptyList()
        return ENTRIES.filter { e ->
            val words = SearchTop.norm("${e.label} ${e.keywords} ${e.page.title}").split(' ')
            q.all { qw -> words.any { it.startsWith(qw) } }
        }
    }
}

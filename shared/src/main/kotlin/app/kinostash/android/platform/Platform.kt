package app.kinostash.android.platform

import java.io.File

/** Key-value settings storage (SharedPreferences on Android, a properties file on desktop). */
interface Prefs {
    fun getString(key: String, def: String?): String?
    fun getInt(key: String, def: Int): Int
    fun getLong(key: String, def: Long): Long
    fun getBoolean(key: String, def: Boolean): Boolean
    fun getStringSet(key: String, def: Set<String>?): Set<String>?
    fun contains(key: String): Boolean
    fun edit(): Editor
    /** Every stored value, for backups. Android keeps types; desktop stores text. */
    fun all(): Map<String, Any?> = emptyMap()

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putStringSet(key: String, value: Set<String>): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        /** Write now (blocking). */
        fun commit(): Boolean
    }
}

/** What shared code needs from the operating system. Implemented once per app (Android, desktop). */
interface Platform {
    /** Private app data (library, history, settings…). */
    val filesDir: File
    /** Where the person using the app keeps their own data (history, library…): see Profiles. The device's [filesDir] by default. */
    val profileDir: File get() = filesDir
    /** Disposable cache (subtitles, images…). */
    val cacheDir: File
    val appVersion: String
    /** The system, for problem reports: OS version and, on phones, the model. */
    val deviceInfo: String get() = app.kinostash.android.data.ProblemLog.systemLine()
    fun prefs(name: String): Prefs
    /**
     * Where the system shows what you could go on watching outside the app, in words for Settings: a title and what it does.
     * Null: nowhere.
     */
    val goingOnWords: Pair<String, String>? get() = null
    /** What there is to go on with has changed ([app.kinostash.android.data.GoingOn]): the latest first, or nothing. Not on the main thread. */
    suspend fun goingOn(list: List<app.kinostash.android.data.GoOn>) {}
    /** Milliseconds since the app was started. */
    fun sinceStart(): Long = 0
    /** Home has posters for the first time since then; [steps] says how long it took (see [app.kinostash.android.data.StartTimes]). */
    fun started(steps: String) {}
    /** A short message to the user. */
    fun toast(message: String, long: Boolean = false)
    /** Something plays on a TV at home, led from here: it needs this app until it's over (null). */
    fun onTv(casting: app.kinostash.android.cast.Casting?) {}
    fun openUrl(url: String)
    /** A page or another app where something can be watched. [tv]: its address on a TV, if that's another. */
    fun openElsewhere(page: String, tv: String?) = openUrl(page)
    /** Share or save some text (e.g. a log). */
    fun shareText(title: String, text: String)
    /** Let the person save [text] as a file (a save dialog / the system file picker). [onDone] gets true once saved. */
    fun exportFile(fileName: String, mime: String, text: String, onDone: (Boolean) -> Unit) { shareText(fileName, text); onDone(true) }
    /** Let the person pick a file; [onPicked] gets its text, or null if they cancelled. */
    fun importFile(mime: String, onPicked: (String?) -> Unit) { onPicked(null) }
    /** Image requests whose pixels the app reads itself (Android must not use hardware bitmaps for these). */
    fun readableImage(b: coil3.request.ImageRequest.Builder): coil3.request.ImageRequest.Builder = b
    /** Close and reopen the app (after a restore), so everything reloads from disk. */
    fun restartApp() { toast("Close and reopen Kinostash to finish", long = true) }
    /** Runs on a battery (a phone, a laptop), so "only while charging" makes sense. */
    fun hasBattery(): Boolean = false
    /** Subtitles' own look can be turned off here (the Windows player always shows it). */
    fun canShowPlain(): Boolean = false
    /** Plugged in (always true where there's no battery to save). */
    fun isCharging(): Boolean = true
    fun isOnline(): Boolean
    /** On some network, even one without the internet (at home, say). */
    fun hasNetwork(): Boolean = isOnline()
    /** Wi-Fi/Ethernet (not metered mobile data). */
    fun isUnmetered(): Boolean
    /** Connected, and it's paid for by the gigabyte: mobile data, a phone's hotspot. */
    fun isMetered(): Boolean = false
    /** What that's called: "On …". */
    val meteredName: String get() = "a metered connection"
    /** Where new downloads go. (While the card or drive that was chosen isn't there: the usual place.) */
    val downloadsDir: File
    /** Where they can be kept right now, the usual place first. (Looks at the disks: not while drawing.) */
    fun downloadPlaces(): List<app.kinostash.android.downloads.Place> = listOf(app.kinostash.android.downloads.Place(downloadsDir, "This device"))
    /** What [dir] is, when it isn't one of those (any more). */
    fun placeAt(dir: File): app.kinostash.android.downloads.Place = app.kinostash.android.downloads.Place(dir, dir.path)
    /** New downloads go to [dir] from now on. */
    fun keepDownloadsIn(dir: File) {}
    /** The one that was chosen, when its card or drive isn't there at the moment. */
    fun awayDownloadsDir(): File? = null
    /** The card or drive [dir] is on is there. */
    fun isThere(dir: File): Boolean = true
    /** Where something is that's in [dir] while [isThere] says no: "on …". */
    fun awayWords(dir: File): String = "on a drive that isn't connected (${dir.path})"
    /** The same in a word or two. */
    val awayTag: String get() = "Not connected"
    /** Any folder will do for downloads, and the system has a window to pick one (Windows). */
    val picksFolders: Boolean get() = false
    fun pickFolder(title: String, start: File, onPicked: (File) -> Unit) {}
    fun openFolder(dir: File) {}
    /** Make sure the downloader is running (on Android: a foreground service, or a background job while the app is closed). */
    fun startDownloads()
    /** Can fetch things while the app isn't open (Android). */
    val runsWhenClosed: Boolean get() = false
    /** Where [runsWhenClosed]: have SmartDownloads look for new episodes around then, even if the app is closed (null: no need to). */
    fun lookForEpisodesAt(at: Long?) {}
    /** The app is on screen, so a short message about something it did by itself is welcome. */
    fun inFront(): Boolean = true
    /** Tells about [n] by a notification of the system. */
    fun tell(n: app.kinostash.android.data.Notice) { toast("${n.title}: ${n.text}") }
    /** Says how something turned out that you've asked for: [text] in the app, or [n] if you aren't there any more. */
    fun report(text: String, n: app.kinostash.android.data.Notice) = toast(text, long = true)
    /** News is looked for while the app is closed, too. */
    val looksWhileClosed: Boolean get() = true
    /** The system lets the app show notifications. */
    fun mayNotify(): Boolean = true
    /** You've just asked for something it will tell you about: a good moment for the system to ask whether it may ([why]: once for each reason). */
    fun askToNotify(why: String) {}
    /** Have the system ask now, or open its page for it when it doesn't ask any more. */
    fun allowNotifications() {}
}

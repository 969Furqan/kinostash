package app.kinostash.desktop

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser

/**
 * The play/pause, next, previous and stop keys of keyboards and headsets, also with another window in
 * front. Windows hands them to one app at a time, so they're only held as long as a film needs them
 * ([hold]) and go back to whatever plays your music after that.
 */
object MediaKeys {
    enum class Key(internal val code: Int) { PLAY_PAUSE(0xB3), NEXT(0xB0), PREVIOUS(0xB1), STOP(0xB2) }

    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    @Volatile internal var wanted = false
        private set
    private var listening: Thread? = null

    /** Take the keys, or give them back. Called again and again while a player is open. */
    @Synchronized
    fun hold(on: Boolean) {
        wanted = on
        if (on && isWindows && listening?.isAlive != true) listening = Thread({ runCatching { listen() } }, "media-keys").apply { isDaemon = true; start() }
    }

    /** Windows tells the thread that asked for a key when it's pressed: this one, until they're not wanted any more. */
    private fun listen() {
        val windows = User32.INSTANCE
        // (One that another app holds already can't be had: the others still work.)
        val held = Key.entries.filter { windows.RegisterHotKey(null, it.ordinal + 1, WinUser.MOD_NOREPEAT, it.code) }
        try {
            val msg = WinUser.MSG()
            while (wanted) {
                while (windows.PeekMessage(msg, null, 0, 0, 1)) {
                    if (msg.message == WinUser.WM_HOTKEY) Key.entries.getOrNull(msg.wParam.toInt() - 1)?.let { DesktopPlayer.session.value?.pressed(it) }
                }
                Thread.sleep(50)
            }
        } finally { held.forEach { windows.UnregisterHotKey(null, it.ordinal + 1) } }
    }
}

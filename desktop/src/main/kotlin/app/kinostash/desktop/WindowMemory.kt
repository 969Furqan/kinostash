package app.kinostash.desktop

import java.awt.Rectangle

/** The main window's size, position and maximized state, kept between runs. */
data class SavedWindow(val x: Int, val y: Int, val w: Int, val h: Int, val maximized: Boolean) {
    /** Usable when at least a good part of its title bar is on one of [screens] (a monitor may have gone). */
    fun fitsOn(screens: List<Rectangle>): Boolean =
        w >= 400 && h >= 300 && screens.any { s -> Rectangle(x, y, w, 40).intersection(s).let { !it.isEmpty && it.width >= minOf(200, w / 3) } }

    companion object {
        private val prefs get() = app.kinostash.android.Core.platform.prefs("desktop")

        fun load(): SavedWindow? = runCatching {
            val p = prefs
            val raw = p.getString("window", null) ?: return null
            val v = raw.split(',')
            SavedWindow(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3].toInt(), v.getOrNull(4) == "max")
        }.getOrNull()

        fun save(w: SavedWindow) {
            prefs.edit().putString("window", listOf(w.x, w.y, w.w, w.h, if (w.maximized) "max" else "").joinToString(",")).apply()
        }

        fun screens(): List<Rectangle> = runCatching {
            java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds }
        }.getOrDefault(emptyList())
    }
}

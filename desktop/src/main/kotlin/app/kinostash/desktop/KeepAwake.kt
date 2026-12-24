package app.kinostash.desktop

import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Executors

/**
 * Keeps the display on (and the PC from sleeping) while a video plays, and the PC from sleeping
 * (screen may turn off) while downloads run.
 * Windows: SetThreadExecutionState, from one dedicated thread (the request belongs to the thread
 * that makes it).
 */
object KeepAwake {
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "keep-awake").apply { isDaemon = true } }
    @Volatile private var on = false
    @Volatile private var downloading = false
    @Volatile private var serving = false
    @Volatile private var applied = -1

    @Suppress("FunctionName")
    private interface Kernel32 : StdCallLibrary {
        fun SetThreadExecutionState(flags: Int): Int
    }
    private val kernel32: Kernel32? by lazy { if (isWindows) runCatching { Native.load("kernel32", Kernel32::class.java) }.getOrNull() else null }

    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_SYSTEM_REQUIRED = 0x00000001
    private const val ES_DISPLAY_REQUIRED = 0x00000002

    /** A video is playing: keep the screen on. */
    fun set(awake: Boolean) {
        if (awake == on) return
        on = awake
        apply()
    }

    /** Downloads are transferring: keep the PC awake, the screen may still turn off. */
    fun setDownloading(active: Boolean) {
        if (active == downloading) return
        downloading = active
        apply()
    }

    /** A TV gets its film from here: the PC stays awake, its screen needn't. */
    fun setServing(active: Boolean) {
        if (active == serving) return
        serving = active
        apply()
    }

    private fun apply() {
        val flags = when {
            on -> ES_CONTINUOUS or ES_SYSTEM_REQUIRED or ES_DISPLAY_REQUIRED
            downloading || serving -> ES_CONTINUOUS or ES_SYSTEM_REQUIRED
            else -> ES_CONTINUOUS
        }
        if (flags == applied) return
        applied = flags
        thread.execute {
            if (isWindows) runCatching { kernel32?.SetThreadExecutionState(flags) }
        }
    }
}
